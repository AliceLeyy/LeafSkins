# Verification record

The [GUI review](gui-review.md) records the subsequent 54-test build and its remaining live checks.

## Original import verified offline on 2026-12-13 UTC

* JDK Temurin 25.0.5.1, Gradle wrapper 9.2.1 and Kotlin DSL. The dependency preparation script checked the preserved release and extracted API plus Brigadier. The final command `./gradlew --offline clean build` succeeded.
* Leaf release SHA-256 `97e9325e3e0ce0c81d476db4020d52ce7490a4bb1a8280940fa0ac0c1ce0bbe2`. Leaf API SHA-256 `2e08479f36653615fc900c6a3eca54128ef548c9d4a3a098b3d6d7bfacb459fc`. See [inspection and decisions](design.md) for exact source revisions and verified call paths. The optional inspection script passed with the Mojang 26.3 bundler and build 39.
* The unsigned distribution JAR contains plugin metadata, English and Vietnamese resources, profile public keys, Apache HttpClient, HikariCP and MariaDB Connector/J. Leaf provides its API, SQLite JDBC, Caffeine, Adventure, Gson, SLF4J and SnakeYAML. Third-party notices are packaged in META-INF/leafskins. Java 25 emitted a native-access warning from the SQLite JDBC loader. SQLite tests completed successfully. Review JVM native-access policy at deployment.

| Suite | Passed | Failed | Skipped |
| --- | ---: | ---: | ---: |
| PipelineTest | 12 | 0 | 0 |
| SecurityTest | 11 | 0 | 0 |
| StorageTest | 5 | 0 | 0 |
| Total | 28 | 0 | 0 |

The offline suite uses fake clocks, barriers, mock lookups, an ephemeral test-only trust root and disposable SQLite. In a controlled 100-caller test of one canonical username, one mock provider fetch was observed and all callers received the same result. Other tests cover cache expiry, stale failures, negative pollution isolation, deadline and circuit behavior, shutdown interruption, FIFO ordering, reconnect and revision checks, reload failure, URL and DNS policy, PNG validation, signature failures, SQL rollback and migration, literal messages and the refresh decision. This is a correctness result. No benchmark ran.

## Limits and release gates

* No Minecraft server, bot or benchmark ran. No client rendering, packet capture, real login, proxy, server lifecycle, vanish plugin, shared database, external profile request or signature generation was tested end to end. Production DNS, TLS, service quotas, account data and future public key rotation can affect behavior. Unit tests do not perform external requests.
* The verified Leaf implementation does work proportional to online players for each actual change. It filters visible clients, can cause show/hide events and sends the wearer a client respawn and same-position correction. The adapter has no separate NMS sequence. State preservation, motion, visibility and tab rendering must be checked on the intended build. No guarantee is made about third-party profile modifiers, asynchronous trackers or client-side inventory screens.
* Only the inspected build has source and bytecode evidence. The brand/version guard admits other Leaf 26.3 builds. Recheck changes before deploying another build. No throughput, latency or safe player count has been measured.
* Rate or queue saturation can skip automatic restoration. Login continues and players can retry. Pending selections are invalidated on reload. The previous configuration survives a rejected reload. Signed URL selections remain wearable from storage when signing is disabled. Invalidate an automatic-model URL with its path. Explicit slim/classic URL keys expire independently.
* SQL sharing provides no live invalidation or global ordering across independent servers. Local session revision checks and the FIFO enforce per-instance ordering. A failed save leaves the current appearance session-only. A hard process stop can lose queued writes.
* Use the [controlled smoke test](smoke-test.md) before deployment. No performance or production readiness certification is implied.
