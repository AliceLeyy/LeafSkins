package dev.leafskins;

import static dev.leafskins.Failure.Kind.*;

import java.util.concurrent.*;
import java.util.function.LongSupplier;

final class SkinResolver {
    private final SkinRepository repository;
    private final SkinCache cache;
    private final SkinProvider provider;
    private final LongSupplier now;
    private final RequestCoordinator jobs;
    private final MetricsService metrics;
    private final int timeout;
    private final ConcurrentMap<String, CompletableFuture<Texture>> flights =
            new ConcurrentHashMap<>();

    SkinResolver(
            ConfigurationService.Infrastructure cfg,
            SkinRepository repository,
            SkinProvider provider,
            RequestCoordinator jobs,
            MetricsService metrics,
            LongSupplier now) {
        this.repository = repository;
        this.cache = new SkinCache(cfg, repository, metrics);
        this.provider = provider;
        this.jobs = jobs;
        this.metrics = metrics;
        this.now = now;
        timeout = cfg.deadline();
    }

    int active() {
        return flights.size();
    }

    void invalidate(Source source) {
        var guard = new CompletableFuture<Texture>();
        guard.completeExceptionally(new Failure(BUSY));
        if (flights.putIfAbsent(source.key(), guard) != null) throw new Failure(BUSY);
        try {
            cache.invalidate(source.key());
        } finally {
            flights.remove(source.key(), guard);
        }
    }

    // Only called by admitted I/O workers. Followers never cancel the shared result.
    Texture resolve(Source src, boolean force, Deadline deadline) {
        deadline.left();
        if (src.named()) return repository.named(src.value());
        String key = src.key();
        if (!force) {
            var hit = cache.memory(key, now.getAsLong());
            if (hit != null) {
                if (hit.fresh() <= now.getAsLong()) refresh(src);
                return hit.texture();
            }
        }
        var mine = new CompletableFuture<Texture>();
        var prior = flights.putIfAbsent(key, mine);
        if (prior != null) {
            metrics.combined.increment();
            return await(prior, deadline);
        }
        boolean stale = false;
        try {
            if (!force) {
                var hit = cache.memory(key, now.getAsLong());
                if (hit == null) hit = cache.disk(key, now.getAsLong());
                if (hit != null) {
                    stale = hit.fresh() <= now.getAsLong();
                    mine.complete(hit.texture());
                    return hit.texture();
                }
            }
            return upstream(src, mine, deadline);
        } catch (RuntimeException e) {
            mine.completeExceptionally(e);
            throw e;
        } finally {
            flights.remove(key, mine);
            if (stale) refresh(src);
        }
    }

    static Texture await(CompletableFuture<Texture> prior, Deadline deadline) {
        try {
            return prior.get(deadline.left(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Failure(TIMEOUT);
        } catch (TimeoutException e) {
            throw new Failure(TIMEOUT);
        } catch (ExecutionException e) {
            throw e.getCause() instanceof Failure f ? f : new Failure(INTERNAL);
        }
    }

    private void refresh(Source source) {
        var mine = new CompletableFuture<Texture>();
        String key = source.key();
        if (!cache.retryAllowed(key, now.getAsLong()) || flights.putIfAbsent(key, mine) != null)
            return;
        if (!jobs.submit(
                () -> {
                    try {
                        upstream(source, mine, Deadline.after(timeout));
                    } catch (RuntimeException e) {
                        cache.defer(key, now.getAsLong());
                        mine.completeExceptionally(e);
                        metrics.failures.increment();
                    } finally {
                        flights.remove(key, mine);
                    }
                })) {
            mine.completeExceptionally(new Failure(BUSY));
            flights.remove(key, mine);
        }
    }

    private Texture upstream(Source src, CompletableFuture<Texture> mine, Deadline deadline) {
        try {
            deadline.left();
            var texture = provider.fetch(src, deadline);
            deadline.left();
            cache.remember(src.key(), texture, now.getAsLong());
            mine.complete(texture);
            return texture;
        } catch (Failure e) {
            if (e.kind == MISSING) cache.absent(src.key(), now.getAsLong());
            throw e;
        }
    }
}
