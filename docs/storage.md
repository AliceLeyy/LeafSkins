# Storage operations

SQLite uses the local file `plugins/LeafSkins/skins.db`. HikariCP limits it to a single connection with WAL, foreign keys and a 1500 ms busy timeout. Put it on a local filesystem. Use SQLite's online backup mechanism or take a cold backup after a clean shutdown, retaining any WAL and shared-memory files with the database.

For MariaDB or MySQL select the backend in storage.yml. Provision the schema and a dedicated account and set the password environment variable. The driver uses the MariaDB protocol URL with verified TLS and no local infile loading. The server certificate must match the configured hostname and chain to a JVM trust anchor. Default pool size is four per server, maximum sixteen. Use transactional tables with foreign key enforcement. Both shared backends still require integration testing.

## Version 1

| Table | Key and columns | Purpose |
| --- | --- | --- |
| ls_schema | singleton INTEGER primary key, version_no INTEGER | Row 1 records the installed schema. |
| ls_texture | tid CHAR(64) primary key, payload TEXT, sig TEXT | One record per SHA-256 of the exact signed Base64 string. Different signed timestamps can produce separate records even with the same image. |
| ls_cache | lookup_key VARCHAR(80) primary key, tid, fresh BIGINT, expires BIGINT | Canonical positive lookup with UTC epoch millisecond deadlines. Index on expires and lookup_key. |
| ls_player | player_id CHAR(36) primary key, lookup_key, tid, revision BIGINT | Explicit player snapshot. Revision increases on upsert. Reset deletes just the preference. |
| ls_named | skin_name VARCHAR(16) primary key, tid | Named snapshot shared across players. |

All three tid references are indexed foreign keys. No image URL, database password or MineSkin key is stored in these tables. A URL cache key hashes the URI and model. Only explicit selections are persisted. A join reuses the validated snapshot. Updating a named entry affects subsequent selections and explicit refreshes. A deleted entry can no longer be refreshed by name.

The first initialization creates missing tables and indexes before recording version 1. A newer or unknown version stops initialization. No downgrade, destructive rebuild or import of unrelated schemas is attempted. Back up before upgrades and initialize one server before other instances on a new shared database. DDL can commit implicitly on shared engines. Startup failures leave the plugin unavailable while login continues. Inspect the schema and restore a known backup if needed.

Preference writes enter a single bounded FIFO only after successful application on the active session. Later reads from a reconnect use the same FIFO. An already accepted write can finish after logout. Pending resolutions lose their right to apply when their session, revision or configuration changes. Cache writes and named mutations use independent transactions. Cache eviction cannot delete a referenced preference. Cleanup removes expired lookups and unreferenced properties periodically on mutations. Expired rows are also ignored when resolving. Under a storage failure, an applied change can remain session-only. The command reports that outcome. Shutdown grants the FIFO two seconds to drain off-thread before interrupting pending work. A process crash can lose uncommitted changes.

Shared SQL allows reuse at login. There is no distributed session lease, cross-server invalidation or Redis dependency. Avoid overlapping logins and concurrent edits of the same UUID on different servers. Simultaneous cross-instance writes follow database commit order. Another instance may serve an existing L1 entry until expiry. Reload refreshes named completions from SQL.
