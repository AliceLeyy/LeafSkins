package dev.leafskins;

import static dev.leafskins.Failure.Kind.*;
import static dev.leafskins.TestData.*;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

class PipelineTest {
    static class Store implements SkinRepository {
        final Map<String, Cached> cache = new ConcurrentHashMap<>();

        @Override
        public Cached lookup(String k) {
            return cache.get(k);
        }

        @Override
        public void cache(String k, Cached data) {
            cache.put(k, data);
        }

        @Override
        public void invalidate(String k) {
            cache.remove(k);
        }

        @Override
        public Texture named(String name) {
            return skin(name);
        }

        @Override
        public List<String> names() {
            return List.of();
        }

        @Override
        public List<String> define(String name, Texture texture) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Preference read(UUID player) {
            return null;
        }

        @Override
        public void save(UUID player, Preference pref) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void close() {}
    }

    final AtomicLong time = new AtomicLong(100);
    final Store db = new Store();
    final MetricsService metrics = new MetricsService();
    final RequestCoordinator jobs = new RequestCoordinator(128, metrics);
    final Source src = Source.account("Alex");
    final Texture sample = skin("Alex");
    final AtomicInteger calls = new AtomicInteger();
    ConfigurationService.Config c;

    @BeforeEach
    void setup(@TempDir Path temp) throws Exception {
        c = new ConfigurationService(temp).load(null);
    }

    @AfterEach
    void stop() {
        jobs.close();
        jobs.drain();
    }

    SkinResolver resolver(SkinProvider p) {
        return new SkinResolver(
                c.infra(),
                db,
                (key, d) -> {
                    calls.incrementAndGet();
                    return p.fetch(key, d);
                },
                jobs,
                metrics,
                time::get);
    }

    Texture request(SkinResolver r) {
        return r.resolve(src, false, Deadline.after(10000));
    }

    @Test
    void expiryPersistenceAndInvalidation() {
        var r = resolver((key, d) -> sample);
        assertEquals(sample, request(r));
        assertEquals(sample, request(r));
        var restarted = resolver((key, d) -> sample);
        assertEquals(sample, request(restarted));
        assertEquals(1, metrics.disk.sum());
        assertEquals(1, calls.get());
        time.addAndGet((c.infra().ttl() + c.infra().stale()) * 1000L);
        assertEquals(sample, request(restarted));
        assertEquals(2, calls.get());
        restarted.invalidate(src);
        assertEquals(sample, request(restarted));
        assertEquals(3, calls.get());
    }

    @Test
    void negativeCacheAndPollution() {
        var r =
                resolver(
                        (key, d) -> {
                            if (!src.equals(key)) throw new Failure(MISSING);
                            return sample;
                        });
        request(r);
        var missing = Source.account("Absent");
        for (int i = 0; i < 2; i++)
            fails(MISSING, () -> r.resolve(missing, false, Deadline.after(1000)));
        assertEquals(2, calls.get());
        time.addAndGet(c.infra().negative() * 1000L);
        fails(MISSING, () -> r.resolve(missing, false, Deadline.after(1000)));
        assertEquals(3, calls.get());
        for (int i = 0; i < 800; i++) {
            var name = Source.account("random" + i);
            fails(MISSING, () -> r.resolve(name, false, Deadline.after(1000)));
        }
        db.cache.clear();
        assertEquals(sample, request(r));
        assertEquals(803, calls.get());
    }

    @Test
    void coalescesHundredAndLimitsWaiters() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var r =
                resolver(
                        (key, d) -> {
                            entered.countDown();
                            await(release);
                            return sample;
                        });
        var results = new ArrayList<CompletableFuture<Texture>>();
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                for (int i = 0; i < 100; i++) {
                    var key = Source.account(i % 2 == 0 ? "Alex" : "aLEX");
                    results.add(
                            CompletableFuture.supplyAsync(
                                    () -> r.resolve(key, false, Deadline.after(10000)), threads));
                }
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
                while (metrics.combined.sum() < 99 && System.nanoTime() < until) Thread.yield();
                assertEquals(99, metrics.combined.sum());
                assertEquals(1, r.active());
                fails(BUSY, () -> r.invalidate(src));
                fails(TIMEOUT, () -> r.resolve(src, false, Deadline.after(5)));
            } finally {
                release.countDown();
            }
            for (var result : results) assertEquals(sample, result.get(5, TimeUnit.SECONDS));
        }
        assertEquals(1, calls.get());
        assertEquals(0, r.active());
    }

    @Test
    void staleRevalidationCoalescedAndTransientFailureDoesNotOverwrite() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var r =
                resolver(
                        (s, d) -> {
                            if (calls.get() > 1) {
                                entered.countDown();
                                await(release);
                                throw new Failure(UNAVAILABLE);
                            }
                            return sample;
                        });
        request(r);
        time.addAndGet(c.infra().ttl() * 1000L);
        try {
            assertEquals(sample, request(r));
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            for (int i = 0; i < 100; i++) assertEquals(sample, request(r));
            assertEquals(2, calls.get());
        } finally {
            release.countDown();
        }
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (r.active() > 0 && System.nanoTime() < end) Thread.yield();
        assertEquals(0, r.active());
        assertEquals(sample, request(r));
        assertEquals(2, calls.get());
        assertEquals(sample, db.lookup(src.key()).texture());
        fails(UNAVAILABLE, () -> r.resolve(src, true, Deadline.after(1000)));
        assertEquals(sample, db.lookup(src.key()).texture());
    }

    @Test
    void rateBudgetAndRetryAfter() {
        var limiter = new RateLimiter(new ConfigurationService.Limits(1, 60), time::get);
        assertTrue(limiter.call(() -> true));
        fails(LIMITED, () -> limiter.call(() -> true));
        time.addAndGet(1000);
        fails(
                LIMITED,
                () ->
                        limiter.call(
                                () -> {
                                    throw new Failure(LIMITED, 3000);
                                }));
        time.addAndGet(2999);
        fails(LIMITED, () -> limiter.call(() -> true));
        time.incrementAndGet();
        assertTrue(limiter.call(() -> true));
        assertEquals(2000, NetworkProvider.retryAfter("2", 0));
        assertEquals(1000, NetworkProvider.retryAfter("Thu, 1 Jan 1970 00:00:01 GMT", 0));
        assertEquals(AUTH, NetworkProvider.classify(401, 0).kind);
        assertEquals(MISSING, NetworkProvider.classify(404, 0).kind);
        assertEquals(UNAVAILABLE, NetworkProvider.classify(503, 0).kind);
    }

    @Test
    void breakerReopensThenRecovers() {
        var l = new RateLimiter(new ConfigurationService.Limits(8, 600), time::get);
        for (int i = 0; i < 4; i++)
            fails(
                    TIMEOUT,
                    () ->
                            l.call(
                                    () -> {
                                        throw new Failure(TIMEOUT);
                                    }));
        assertTrue(l.status().startsWith("open"));
        fails(UNAVAILABLE, () -> l.call(() -> true));
        time.addAndGet(30000);
        assertTrue(l.status().startsWith("half-open"));
        fails(
                TIMEOUT,
                () ->
                        l.call(
                                () -> {
                                    throw new Failure(TIMEOUT);
                                }));
        assertTrue(l.status().startsWith("open"));
        time.addAndGet(30000);
        assertTrue(l.call(() -> true));
        assertTrue(l.status().startsWith("closed"));
    }

    @Test
    void saturationOrderingAndShutdown() throws Exception {
        var q = new RequestCoordinator(1, metrics);
        var entered = new CountDownLatch(2);
        var workerStopped = new CountDownLatch(1);
        var gate = new CountDownLatch(1);
        List<Integer> sequence = new CopyOnWriteArrayList<>();
        try {
            assertTrue(
                    q.submit(
                            () -> {
                                entered.countDown();
                                try {
                                    new CountDownLatch(1).await();
                                } catch (InterruptedException e) {
                                    workerStopped.countDown();
                                }
                            }));
            assertTrue(
                    q.serial(
                            () -> {
                                entered.countDown();
                                await(gate);
                                sequence.add(1);
                            }));
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            assertTrue(q.serial(() -> sequence.add(2)));
            assertFalse(q.serial(() -> sequence.add(3)));
            assertFalse(q.submit(() -> fail()));
            q.close();
            assertFalse(q.submit(() -> fail()));
            assertTrue(workerStopped.await(3, TimeUnit.SECONDS));
        } finally {
            gate.countDown();
            q.close();
            q.drain();
        }
        assertEquals(List.of(1, 2), sequence);
        assertEquals(3, metrics.rejected.sum());
    }

    @Test
    void latestRequestDisconnectReconnectAndReload() {
        var id = UUID.randomUUID();
        var old = new PlayerSkinSession(id, "a", null, null);
        var set = old.next();
        var reset = old.next();
        assertFalse(old.current(set));
        assertTrue(old.current(reset));
        old.next();
        assertFalse(old.current(reset));
        var pending = old.next();
        old.disconnect();
        assertFalse(old.current(pending));
        var current = new PlayerSkinSession(id, "a", null, null);
        assertFalse(current.current(set));
        assertTrue(current.current(current.next()));
    }

    @Test
    void refreshDelegatesVisibilityAndDefersWhenUnsafe() {
        assertEquals(ClientRefreshService.Plan.SKIP, ClientRefreshService.plan(true, false));
        assertEquals(ClientRefreshService.Plan.DEFER, ClientRefreshService.plan(false, true));
        assertEquals(
                ClientRefreshService.Plan.LEAF_VISIBLE_VIEWERS,
                ClientRefreshService.plan(false, false));
    }

    @Test
    void preferenceAndOriginalNeverChangeIdentity() {
        var id = UUID.randomUUID();
        var session = new PlayerSkinSession(id, "offline", sample.value(), sample.signature());
        var service = new SkinService(validator, resolver((key, d) -> sample));
        var choice = service.restore(c, session, null, false, false, false, Deadline.after(1000));
        assertEquals(sample, choice.texture());
        assertEquals(id, session.player);
        Texture other = skin("other");
        choice =
                service.restore(
                        c,
                        session,
                        new SkinRepository.Preference(Source.account("other"), other),
                        false,
                        false,
                        false,
                        Deadline.after(1000));
        assertEquals(other, choice.texture());
        assertEquals(0, calls.get());
    }

    private static void await(CountDownLatch gate) {
        try {
            assertTrue(gate.await(8, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void originalFallbackAndRefresh(@TempDir Path temp) throws Exception {
        var files = new ConfigurationService(temp);
        var c0 = files.load(null);
        Files.writeString(
                temp.resolve("skins.yml"),
                "defaults: ['@Blue']\nrandom-default: false\nblacklist: []\nprotected: []\n");
        var rules = files.load(c0);
        var session = new PlayerSkinSession(UUID.randomUUID(), "noSkin", null, null);
        var service =
                new SkinService(
                        validator,
                        resolver(
                                (key, d) -> {
                                    throw new Failure(MISSING);
                                }));
        var choice =
                service.restore(rules, session, null, false, false, false, Deadline.after(2000));
        assertEquals("blue", choice.texture().name());
        assertNull(choice.source());
        var signed =
                new PlayerSkinSession(
                        UUID.randomUUID(), "alex", sample.value(), sample.signature());
        var pref = new SkinRepository.Preference(Source.named("saved"), sample);
        var refreshed =
                service.restore(rules, signed, pref, false, true, false, Deadline.after(2000));
        assertEquals("saved", refreshed.texture().name());
    }

    @Test
    void expiredDeadlineRejectsWorkAndNoTemporaryNegativeCache() {
        var r =
                resolver(
                        (key, d) -> {
                            if (calls.get() == 1) throw new Failure(UNAVAILABLE);
                            return sample;
                        });
        fails(TIMEOUT, () -> r.resolve(src, false, Deadline.after(0)));
        assertEquals(0, calls.get());
        fails(UNAVAILABLE, () -> request(r));
        assertEquals(sample, request(r));
        assertEquals(2, calls.get());
    }
}
