# LeafSkins 1.0.0

A Java 25 skin manager for Leaf 26.3. The build targets [Leaf 26.3 build 39](https://github.com/Winds-Studio/Leaf/releases/tag/ver-26.3), an alpha build. The plugin checks the Leaf brand and Minecraft version on enable. No server or client has been launched for this release. Treat the JAR as a release candidate until the [smoke plan](docs/smoke-test.md) passes on your deployment.

## Install and configure

1. Back up the installation. Place only `LeafSkins-1.0.0.jar` in the disposable test server's plugins directory. Use Java 25. Do not run the plugin JAR directly.
2. On enable, the plugin initializes asynchronously and copies missing resources under `plugins/LeafSkins/`. During initialization players can log in. If configuration or storage fails, resolve the error and use `/skinadmin reload`.
3. SQLite is enabled by default. No image hosts, signing credentials, default skins or external analytics are configured. Automatic restoration can make public Mojang requests for a missing original. The identity used for preferences is always the UUID provided by Leaf.
4. For an optional catalog entry, use `/skinadmin create forest Alex`. A name with an @ prefix refers to a saved entry in source arguments. For example, put `defaults: ["@forest", "Alex"]` in skins.yml and reload. Use `/skin select forest` to wear the saved entry.
5. Keep the backend inaccessible to direct player connections when using Velocity. Configure authenticated forwarding in Leaf and Velocity independently. This plugin never handles forwarding secrets. A direct offline server cannot establish account ownership from a username.

## Player commands

Each player verb uses `leafskins.<verb>`. All default to everyone except URL access, which defaults to operators. Help is available from console. Other player verbs require a connected player.

| Command | Effect |
| --- | --- |
| `/skin set <username>` | Look up a Minecraft name. |
| `/skin uuid <uuid>` | Look up a dashed or compact UUID. |
| `/skin url <url> [auto\|classic\|slim]` | Generate a signed property from an approved PNG. Disabled at startup by default. |
| `/skin select <name>` | Wear a named entry without the @ prefix. |
| `/skin reset` | Remove the saved preference after successfully applying the original or fallback. Can supersede a pending selection or refresh during cooldown. |
| `/skin refresh` | Refresh a saved account or named entry. Image selections reuse the saved signed property. Re-submit the URL to request new generation after cache invalidation. |
| `/skin random` | Select and save one configured default. |
| `/skin list` | List known names and defaults. |
| `/skin gui` | Left-click a skin to review it, then accept to apply and save or cancel to return to the same page. Icons require no lookup. Normal source permissions and cooldown apply. |
| `/skin info` | Show the current selection and model when known. |
| `/skin help` | Show player syntax. |

See the [GUI layout, security review and regression results](docs/gui-review.md) for the updated catalog and confirmation flow. Existing message files can override the bundled `gui-*` templates without a migration.

Operators also default to `leafskins.bypass.cooldown` and `leafskins.protected`. The latter permits protected sources. A blacklist has no permission bypass. Administrators can configure individual names, UUIDs, quoted named entries or `hash:<hex>` values. Policies are checked against the source and the signed owner, name and texture hash. A directly authenticated original has a protected-owner exception. An image copied to another account may have a different source identity. Use a texture hash for content restrictions. Rules apply during resolution and restoration. Reload does not forcibly strip a currently displayed skin.

## Administrative commands

Each verb uses `leafskins.admin.<verb>` and defaults to operators. All subcommands operate on this instance. Player arguments require exact visible online names. A source is a username, UUID, `@name` or approved HTTPS path. The create and set permissions authorize these sources, including enabled URL generation. Assign them carefully.

| Command | Effect |
| --- | --- |
| `/skinadmin set <player> <source>` | Apply and save for a connected player. |
| `/skinadmin reset <player>` | Restore and clear the preference. |
| `/skinadmin create <name> <source>` | Create or replace a named snapshot. |
| `/skinadmin delete <name>` | Delete the catalog entry. Previously saved snapshots remain. |
| `/skinadmin inspect <player>` | Show the active selection. |
| `/skinadmin cache stats` | Show aggregate cache, request, queue and timing counters. |
| `/skinadmin cache invalidate <source>` | Clear a username, UUID or automatic-model URL entry. Requires both `leafskins.admin.cache` and `leafskins.admin.invalidate`. An active lookup returns busy. |
| `/skinadmin provider status` | Show provider mean time, failure rate, HTTP 429 count and circuit state. |
| `/skinadmin reload` | Validate all files, retain the working snapshot on failure, and invalidate pending selections on success. |
| `/skinadmin debug` | Show debug state and aggregate diagnostics. |
| `/skinadmin help` | Show administrative syntax. |

Names are 1–16 ASCII letters, digits or underscores. Catalog display and completions use a snapshot of the first 512 entries. The default list accepts up to 18 entries. A nonstandard Leaf username still has a UUID preference and can use configured fallback skins.

## Settings and maintenance

| Resource | Reload behavior |
| --- | --- |
| config.yml | Language, cooldown, GUI and sampled debug logging are live. Restart for worker counts and cache settings. |
| storage.yml | Restart for all changes. Use a local SQLite file or configure a shared database with verified TLS. |
| providers.yml | Restart to change effective limits, URL hosts, authorization or timeouts. |
| skins.yml | Reload defaults and policy lists. |
| messages/en_US.yml and messages/vi_VN.yml | Both must validate. Choose the language in config.yml. Dynamic values use the literal MiniMessage placeholder `<value>`. |

For image signing, set the documented environment variable with a MineSkin key, configure an exact lowercase domain allowlist, and enable URLs. Allow only hosts whose content you trust. The plugin accepts simple case-sensitive paths ending in `.png`, without user info, explicit ports, queries, fragments, path escapes or redirects. Image bytes leave the server for unlisted signing via [MineSkin V2](https://docs.mineskin.org/docs/mineskin-api/generate-a-skin/). Unlisted content is accessible to people who obtain its link. Do not use sensitive images. The accepted subset covers non-interlaced 64×64 and 64×32 PNGs, 8-bit channels and 1/2/4/8-bit indexed images. The transfer cap is 128 KiB. Only verified signed texture properties are applied.

To change database engines, migrate independently with a tested backup. See [storage](docs/storage.md). Redis is absent. See [architecture and threats](docs/design.md) and [verification limits](docs/verification.md).

## Build

Use JDK 25, bash, curl, unzip and sha256sum. The first command retrieves dependencies including the pinned Leaf API extracted as data from build 39. It never starts the server. If the moving upstream release is replaced, supply a preserved build 39 archive via `LEAF_JAR`. The script checks both checksums. Never substitute a different build without reviewing its source and updating verification.

```sh
./scripts/prepare.sh
./gradlew --offline clean build
```

The Gradle Kotlin DSL project uses Gradle 9.2.1. The output is `build/libs/LeafSkins-1.0.0.jar`. Tests run without Minecraft, bots, external provider calls or a shared SQL instance. The report is under `build/reports/tests/test/`. The extra static inspection script takes the exact release and Mojang 26.3 bundler files with Python 3 and JDK 25 on PATH.

```sh
python3 scripts/inspect-leaf.py /path/to/leaf-26.3-39.jar /path/to/mojang_26.3.jar
```
