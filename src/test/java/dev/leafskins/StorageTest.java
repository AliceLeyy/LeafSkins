package dev.leafskins;

import static dev.leafskins.Failure.Kind.*;
import static dev.leafskins.TestData.*;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;

class StorageTest {
    @TempDir Path base;
    ConfigurationService.Config config;
    final MetricsService metrics = new MetricsService();
    final Texture texture = skin("Alex");
    final UUID player = UUID.randomUUID();
    final SkinRepository.Preference pref =
            new SkinRepository.Preference(Source.account("Alex"), texture);

    @BeforeEach
    void configure() throws Exception {
        config = new ConfigurationService(base).load(null);
    }

    JdbcRepository open() {
        return new JdbcRepository(base, config.infra(), validator, metrics);
    }

    Connection connect() throws SQLException {
        return DriverManager.getConnection("jdbc:sqlite:" + base.resolve("skins.db"));
    }

    @Test
    void migrationAndDeduplicatedPersistence() throws Exception {
        long now = System.currentTimeMillis();
        try (var db = open()) {
            db.save(player, pref);
            db.save(UUID.randomUUID(), pref);
            db.define("alex", texture);
            db.cache("user:alex", new SkinRepository.Cached(texture, now + 10000, now + 20000));
            assertEquals(texture, db.lookup("user:alex").texture());
            assertEquals(List.of("alex"), db.names());
            assertEquals(texture, db.named("alex"));
        }
        try (var c = connect();
                var p = c.createStatement()) {
            assertEquals(1, p.executeQuery("SELECT count(*) FROM ls_texture").getInt(1));
            assertEquals(1, p.executeQuery("SELECT version_no FROM ls_schema").getInt(1));
            assertEquals("wal", p.executeQuery("PRAGMA journal_mode").getString(1));
        }
        try (var db = open()) {
            assertEquals(pref, db.read(player));
            db.invalidate("user:alex");
            assertNull(db.lookup("user:alex"));
            db.define("alex", null);
            fails(MISSING, () -> db.named("alex"));
            assertEquals(pref, db.read(player));
            db.save(player, null);
            assertNull(db.read(player));
        }
    }

    @Test
    void refusesNewerSchemaWithoutDeletingData() throws Exception {
        try (var db = open()) {
            db.save(player, pref);
        }
        try (var c = connect();
                var p = c.createStatement()) {
            p.executeUpdate("UPDATE ls_schema SET version_no=900");
        }
        fails(STORAGE, this::open);
        try (var c = connect();
                var p = c.createStatement()) {
            assertEquals(1, p.executeQuery("SELECT count(*) FROM ls_player").getInt(1));
            assertEquals(900, p.executeQuery("SELECT version_no FROM ls_schema").getInt(1));
        }
    }

    @Test
    void sqlParametersAndUntrustedStoredSignature() throws Exception {
        try (var db = open()) {
            db.define("test", texture);
            fails(MISSING, () -> db.named("test' OR 1=1 --"));
            db.invalidate("'; DROP TABLE ls_named;--");
            assertEquals(texture, db.named("test"));
        }
        try (var c = connect();
                var p = c.createStatement()) {
            p.executeUpdate("UPDATE ls_texture SET sig='invalid'");
        }
        try (var db = open()) {
            fails(TEXTURE, () -> db.named("test"));
        }
    }

    @Test
    void commitOrderingAndRecoveryAfterRollback() throws Exception {
        try (var db = open()) {
            var q = new RequestCoordinator(8, metrics);
            var result = new CompletableFuture<SkinRepository.Preference>();
            var newer = new SkinRepository.Preference(Source.named("saved"), skin("Other"));
            try {
                assertTrue(q.serial(() -> db.save(player, pref)));
                assertTrue(q.serial(() -> db.save(player, null)));
                assertTrue(q.serial(() -> db.save(player, newer)));
                assertTrue(q.serial(() -> result.complete(db.read(player))));
                assertEquals(newer, result.get(5, TimeUnit.SECONDS));
            } finally {
                q.close();
                q.drain();
            }
            try (var c = connect();
                    var p = c.createStatement()) {
                p.executeUpdate(
                        "CREATE TRIGGER fail_save BEFORE UPDATE ON ls_player BEGIN SELECT"
                            + " RAISE(ABORT,'fail'); END");
            }
            fails(STORAGE, () -> db.save(player, pref));
            assertEquals(newer, db.read(player));
        }
    }

    @Test
    void diskCapacityAndStableCacheKey() throws Exception {
        var f = base.resolve("config.yml");
        java.nio.file.Files.writeString(
                f,
                java.nio.file.Files.readString(f)
                        .replace("disk-entries: 20000", "disk-entries: 100"));
        config = new ConfigurationService(base).load(null);
        try (var db = open()) {
            long now = System.currentTimeMillis();
            for (int i = 0; i < 103; i++)
                db.cache(
                        "user:name" + i,
                        new SkinRepository.Cached(texture, now + 10000, now + 20000));
            try (var c = connect();
                    var p = c.createStatement()) {
                assertEquals(100, p.executeQuery("SELECT count(*) FROM ls_cache").getInt(1));
            }
            assertEquals(Source.account("alex"), Source.account("ALEX"));
            assertEquals(
                    Source.account("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"),
                    Source.account("a".repeat(32)));
        }
    }

    @Test
    void failedCatalogReadRollsBackEdit() throws Exception {
        try (var db = open();
                var c = connect();
                var p = c.createStatement()) {
            assertEquals(List.of("first"), db.define("first", texture));
            p.executeUpdate("UPDATE ls_named SET skin_name='invalid!' WHERE skin_name='first'");
            fails(INVALID, () -> db.define("second", texture));
            fails(MISSING, () -> db.named("second"));
            assertEquals(1, p.executeQuery("SELECT count(*) FROM ls_named").getInt(1));
        }
    }
}
