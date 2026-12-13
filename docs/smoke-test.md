# Controlled smoke test proposal

**Awaiting approval.** This document authorizes no execution. The first run is a functional smoke test with one Leaf JVM and one bot. No concurrency or full-size benchmark is included.

## Before launch

1. Obtain explicit approval for the specific host, disposable copy, one-bot smoke test and any external lookups. Confirm that the operator has accepted the Minecraft EULA and supplied an authorized test client or appropriate local-only test setup. Never copy production secrets.
2. Immediately recheck existing JVMs, bots, port use, available RAM, cgroup headroom, swap capacity, swap activity over multiple samples, disk and CPU load. Stop before launch on overlapping test processes or inadequate headroom. Leave unrelated processes running. A build-time observation of roughly 2 GiB total RAM makes this host a poor candidate without a fresh check.
3. Use a new disposable directory with a verified Leaf 26.3 build 39, Java 25, this JAR, fresh logs, separate local SQLite database, isolated port and a tiny test world. Preserve existing logs and configurations. Bind strictly to loopback. Set view distance 3 and simulation distance 3. No production proxy, player data or shared database. Keep URL signing off.
4. Budget a capped heap and native memory for Leaf, the client and the OS. Require free headroom for the combined budget plus at least 512 MiB of reserve before launching. Do not launch on sustained swap activity. Disable JFR startup, heap dumps on failure and automatic diagnostic profilers. Verify the effective command line including inherited JVM options.
5. Start an independent watchdog first. Record the disposable directory, process IDs, start times and process groups of just this test. Sample host and cgroup memory and swap counters every second. Abort at less than 384 MiB remaining headroom, sustained swapping over three samples, loss of watchdog coverage or excessive memory pressure. Use a separate 180-second hard timeout including startup. Stop the bot and send a graceful stop to the test JVM on failure. Escalate only for surviving processes whose recorded ownership and start time match.

## Initial run

1. Start exactly one Leaf JVM and wait for readiness. Stop on any plugin initialization, API, dependency or native loader errors. Launch exactly one bot, with no automatic restarts. Confirm normal login and plugin status.
2. Record UUID, permissions, position and rotation, velocity, equipment, inventory, XP, effects, game mode, flight, health, scoreboard and tab state. Test one named selection using an approved signed source, a repeat selection, refresh and reset. Check the client's profile and packet state, tab entry, unchanged identity, restored state and absence of a disconnect. A protocol bot cannot verify rendered pixels.
3. Verify one pending reset, a disconnect and reconnect by the same bot, the saved preference, safe deferral during a ride or open container and failure under a temporarily unavailable provider. Validate ordinary and elevated permissions, localization and a rejected configuration reload. Stop at the hard timeout even if checks remain.
4. Stop both test processes, capture exit status, preserve the new logs and report all skipped checks. Remove only disposable files generated for the run after preserving evidence. The operator's original logs and files remain untouched.

## Separate approvals

Additional runs are needed for a rendered client, other viewers, vanish and unlisted viewers, cross-world tracking, authenticated Velocity, online-mode authentication, MineSkin, and shared MariaDB/MySQL. Require explicit separate approval before any concurrent or full-size benchmark. Do not infer performance, rendering or state preservation from the initial test.
