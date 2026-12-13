package dev.leafskins;

import static dev.leafskins.Failure.Kind.*;

import com.zaxxer.hikari.*;

import java.nio.file.Path;
import java.sql.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

final class JdbcRepository implements SkinRepository {
    private final HikariDataSource pool;
    private final TextureValidator validator;
    private final MetricsService metrics;
    private final boolean sqlite;
    private final int max;
    private final AtomicLong writes = new AtomicLong();

    JdbcRepository(
            Path path,
            ConfigurationService.Infrastructure cfg,
            TextureValidator validator,
            MetricsService metrics) {
        this.validator = validator;
        this.metrics = metrics;
        max = cfg.persistent();
        var db = cfg.db();
        sqlite = db.type().equals("sqlite");
        var h = new HikariConfig();
        h.setPoolName("LeafSkins");
        h.setMaximumPoolSize(sqlite ? 1 : db.pool());
        h.setMinimumIdle(1);
        h.setConnectionTimeout(2500);
        h.setValidationTimeout(1000);
        h.setInitializationFailTimeout(2000);
        if (sqlite) {
            h.setDriverClassName("org.sqlite.JDBC");
            h.setJdbcUrl("jdbc:sqlite:" + path.resolve("skins.db").toAbsolutePath());
            h.addDataSourceProperty("busy_timeout", "1500");
            h.addDataSourceProperty("journal_mode", "WAL");
            h.addDataSourceProperty("foreign_keys", "true");
        } else {
            h.setDriverClassName("org.mariadb.jdbc.Driver");
            String secret = System.getenv(db.passwordEnv());
            if (secret == null || secret.isBlank()) throw new Failure(STORAGE);
            h.setJdbcUrl(
                    "jdbc:mariadb://"
                            + db.host()
                            + ":"
                            + db.port()
                            + "/"
                            + db.schema()
                            + "?sslMode=verify-full&connectTimeout=2000&socketTimeout=3500&allowLocalInfile=false");
            h.setUsername(db.user());
            h.setPassword(secret);
        }
        pool = new HikariDataSource(h);
        try {
            migrate();
        } catch (RuntimeException e) {
            pool.close();
            throw e;
        }
    }

    private interface Work<T> {
        T run(Connection c) throws SQLException;
    }

    private <T> T tx(Work<T> action) {
        long start = System.nanoTime();
        try (var c = pool.getConnection()) {
            c.setAutoCommit(false);
            try {
                T result = action.run(c);
                c.commit();
                return result;
            } catch (SQLException | RuntimeException error) {
                c.rollback();
                throw error;
            }
        } catch (SQLException e) {
            throw new Failure(STORAGE);
        } finally {
            metrics.database.record(start);
        }
    }

    private static PreparedStatement query(Connection c, String sql, Object... args)
            throws SQLException {
        var p = c.prepareStatement(sql);
        try {
            for (int i = 0; i < args.length; i++) p.setObject(i + 1, args[i]);
            return p;
        } catch (SQLException e) {
            p.close();
            throw e;
        }
    }

    private static int update(Connection c, String sql, Object... args) throws SQLException {
        try (var p = query(c, sql, args)) {
            return p.executeUpdate();
        }
    }

    private void migrate() {
        tx(
                c -> {
                    update(
                            c,
                            "CREATE TABLE IF NOT EXISTS ls_schema (singleton INTEGER PRIMARY KEY,"
                                + " version_no INTEGER NOT NULL)");
                    try (var p = query(c, "SELECT version_no FROM ls_schema WHERE singleton=1");
                            var r = p.executeQuery()) {
                        if (r.next()) {
                            if (r.getInt(1) != 1) throw new Failure(STORAGE);
                            return null;
                        }
                    }
                    update(
                            c,
                            "CREATE TABLE IF NOT EXISTS ls_texture (tid CHAR(64) PRIMARY KEY,"
                                + " payload TEXT NOT NULL, sig TEXT NOT NULL)");
                    update(
                            c,
                            "CREATE TABLE IF NOT EXISTS ls_cache (lookup_key VARCHAR(80) PRIMARY"
                                + " KEY, tid CHAR(64) NOT NULL, fresh BIGINT NOT NULL, expires"
                                + " BIGINT NOT NULL, FOREIGN KEY(tid) REFERENCES ls_texture(tid))");
                    update(
                            c,
                            "CREATE TABLE IF NOT EXISTS ls_player (player_id CHAR(36) PRIMARY KEY,"
                                + " lookup_key VARCHAR(80) NOT NULL, tid CHAR(64) NOT NULL,"
                                + " revision BIGINT NOT NULL, FOREIGN KEY(tid) REFERENCES"
                                + " ls_texture(tid))");
                    update(
                            c,
                            "CREATE TABLE IF NOT EXISTS ls_named (skin_name VARCHAR(16) PRIMARY"
                                + " KEY, tid CHAR(64) NOT NULL, FOREIGN KEY(tid) REFERENCES"
                                + " ls_texture(tid))");
                    for (var pair :
                            List.of(
                                    "ls_cache expires",
                                    "ls_cache tid",
                                    "ls_player tid",
                                    "ls_named tid")) {
                        var parts = pair.split(" ");
                        String idx = parts[0] + "_" + parts[1];
                        boolean exists = false;
                        try (var indices =
                                c.getMetaData()
                                        .getIndexInfo(
                                                c.getCatalog(), null, parts[0], false, false)) {
                            while (indices.next())
                                if (idx.equalsIgnoreCase(indices.getString("INDEX_NAME")))
                                    exists = true;
                        }
                        if (!exists)
                            update(
                                    c,
                                    "CREATE INDEX "
                                            + idx
                                            + " ON "
                                            + parts[0]
                                            + "("
                                            + parts[1]
                                            + (parts[1].equals("expires") ? ",lookup_key" : "")
                                            + ")");
                    }
                    update(c, "INSERT INTO ls_schema(singleton,version_no) VALUES(1,1)");
                    return null;
                });
    }

    private void put(Connection c, Texture t) throws SQLException {
        update(
                c,
                "INSERT INTO ls_texture(tid,payload,sig) VALUES(?,?,?) "
                        + (sqlite
                                ? "ON CONFLICT(tid) DO NOTHING"
                                : "ON DUPLICATE KEY UPDATE tid=tid"),
                t.id(),
                t.value(),
                t.signature());
    }

    private Texture texture(ResultSet r) throws SQLException {
        Texture t = validator.verify(r.getString("payload"), r.getString("sig"));
        if (!t.id().equals(r.getString("tid"))) throw new Failure(TEXTURE);
        return t;
    }

    @Override
    public Cached lookup(String key) {
        return tx(
                c -> {
                    try (var p =
                                    query(
                                            c,
                                            "SELECT t.*,a.fresh,a.expires FROM ls_cache a JOIN"
                                                + " ls_texture t ON t.tid=a.tid WHERE lookup_key=?",
                                            key);
                            var r = p.executeQuery()) {
                        return r.next()
                                ? new Cached(texture(r), r.getLong("fresh"), r.getLong("expires"))
                                : null;
                    }
                });
    }

    @Override
    public void cache(String key, Cached data) {
        tx(
                c -> {
                    put(c, data.texture());
                    update(
                            c,
                            "INSERT INTO ls_cache(lookup_key,tid,fresh,expires) VALUES(?,?,?,?) "
                                    + (sqlite
                                            ? "ON CONFLICT(lookup_key) DO UPDATE SET"
                                                  + " tid=excluded.tid,fresh=excluded.fresh,expires=excluded.expires"
                                                  + " WHERE excluded.fresh>=fresh"
                                            : "ON DUPLICATE KEY UPDATE"
                                                  + " tid=IF(fresh<=VALUES(fresh),VALUES(tid),tid),expires=IF(fresh<=VALUES(fresh),VALUES(expires),expires),fresh=GREATEST(fresh,VALUES(fresh))"),
                            key,
                            data.texture().id(),
                            data.fresh(),
                            data.expires());
                    // If capacity was lowered on restart, remove all overflow in one transaction.
                    try (var p =
                                    query(
                                            c,
                                            "SELECT expires,lookup_key FROM ls_cache ORDER BY"
                                                + " expires DESC,lookup_key DESC LIMIT 1 OFFSET ?",
                                            max);
                            var r = p.executeQuery()) {
                        if (r.next())
                            update(
                                    c,
                                    "DELETE FROM ls_cache WHERE expires<? OR (expires=? AND"
                                        + " lookup_key<=?)",
                                    r.getLong(1),
                                    r.getLong(1),
                                    r.getString(2));
                    }
                    if (writes.getAndIncrement() % 32 == 0) clean(c);
                    return null;
                });
    }

    private void clean(Connection c) throws SQLException {
        update(c, "DELETE FROM ls_cache WHERE expires<=?", System.currentTimeMillis());
        update(
                c,
                "DELETE FROM ls_texture WHERE NOT EXISTS (SELECT 1 FROM ls_cache WHERE"
                    + " ls_cache.tid=ls_texture.tid) AND NOT EXISTS (SELECT 1 FROM ls_named WHERE"
                    + " ls_named.tid=ls_texture.tid) AND NOT EXISTS (SELECT 1 FROM ls_player WHERE"
                    + " ls_player.tid=ls_texture.tid)");
    }

    @Override
    public void invalidate(String key) {
        tx(c -> update(c, "DELETE FROM ls_cache WHERE lookup_key=?", key));
    }

    @Override
    public Texture named(String name) {
        return tx(
                c -> {
                    try (var p =
                                    query(
                                            c,
                                            "SELECT t.* FROM ls_named a JOIN ls_texture t ON"
                                                + " a.tid=t.tid WHERE skin_name=?",
                                            name);
                            var r = p.executeQuery()) {
                        if (!r.next()) throw new Failure(MISSING);
                        return texture(r);
                    }
                });
    }

    @Override
    public List<String> names() {
        return tx(
                c -> {
                    var list = new ArrayList<String>();
                    try (var p =
                                    query(
                                            c,
                                            "SELECT skin_name FROM ls_named ORDER BY skin_name"
                                                + " LIMIT 512");
                            var r = p.executeQuery()) {
                        while (r.next()) list.add(Source.name(r.getString(1)));
                    }
                    return List.copyOf(list);
                });
    }

    @Override
    public void define(String name, Texture texture) {
        Source.name(name);
        tx(
                c -> {
                    if (texture == null) {
                        if (update(c, "DELETE FROM ls_named WHERE skin_name=?", name) == 0)
                            throw new Failure(MISSING);
                    } else {
                        put(c, texture);
                        update(
                                c,
                                "INSERT INTO ls_named(skin_name,tid) VALUES(?,?) "
                                        + (sqlite
                                                ? "ON CONFLICT(skin_name) DO UPDATE SET"
                                                      + " tid=excluded.tid"
                                                : "ON DUPLICATE KEY UPDATE tid=VALUES(tid)"),
                                name,
                                texture.id());
                    }
                    if (writes.getAndIncrement() % 32 == 0) clean(c);
                    return null;
                });
    }

    @Override
    public Preference read(UUID id) {
        return tx(
                c -> {
                    try (var p =
                                    query(
                                            c,
                                            "SELECT t.*,a.lookup_key FROM ls_player a JOIN"
                                                + " ls_texture t ON a.tid=t.tid WHERE player_id=?",
                                            id.toString());
                            var r = p.executeQuery()) {
                        return r.next()
                                ? new Preference(
                                        Source.saved(r.getString("lookup_key")), texture(r))
                                : null;
                    }
                });
    }

    @Override
    public void save(UUID id, Preference pref) {
        tx(
                c -> {
                    if (pref == null)
                        update(c, "DELETE FROM ls_player WHERE player_id=?", id.toString());
                    else {
                        put(c, pref.texture());
                        update(
                                c,
                                "INSERT INTO ls_player(player_id,lookup_key,tid,revision)"
                                    + " VALUES(?,?,?,1) "
                                        + (sqlite
                                                ? "ON CONFLICT(player_id) DO UPDATE SET"
                                                      + " lookup_key=excluded.lookup_key,tid=excluded.tid,revision=revision+1"
                                                : "ON DUPLICATE KEY UPDATE"
                                                      + " lookup_key=VALUES(lookup_key),tid=VALUES(tid),revision=revision+1"),
                                id.toString(),
                                pref.source().key(),
                                pref.texture().id());
                    }
                    if (writes.getAndIncrement() % 32 == 0) clean(c);
                    return null;
                });
    }

    static void releaseDrivers() {
        // JDBC drivers can outlive the plugin classloader. Never deregister Leaf's own driver.
        DriverManager.drivers()
                .filter(
                        driver ->
                                driver.getClass().getClassLoader()
                                                == JdbcRepository.class.getClassLoader()
                                        && driver.getClass()
                                                .getName()
                                                .equals("org.mariadb.jdbc.Driver"))
                .forEach(
                        driver -> {
                            try {
                                DriverManager.deregisterDriver(driver);
                            } catch (SQLException e) {
                                throw new Failure(STORAGE);
                            }
                        });
    }

    @Override
    public void close() {
        pool.close();
    }
}
