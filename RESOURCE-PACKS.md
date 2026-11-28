# BreadSMP resource packs

`build.ps1` generates one base pack and one version-specific distributable pack for each gameplay plugin. The ZIPs are in `build/output` after a build. Versioned names follow `<Plugin>-<PaperVersion>-resource-pack.zip`:

- `BreadSteal-resource-pack.zip` / `BreadSteal-<version>-resource-pack.zip` — hearts and revival beacon
- `BreadRanked-resource-pack.zip` / `BreadRanked-<version>-resource-pack.zip` — ranked tokens and division badges
- `BreadMoney-resource-pack.zip` / `BreadMoney-<version>-resource-pack.zip` — physical cash notes and market tokens
- `BreadLands-resource-pack.zip` / `BreadLands-<version>-resource-pack.zip` — claim markers and land permits
- `BreadDuel-resource-pack.zip` / `BreadDuel-<version>-resource-pack.zip` — duel tokens and arena keys
- `BreadAnarchy-resource-pack.zip` / `BreadAnarchy-<version>-resource-pack.zip` — chaos shards and bounty contracts
- `BreadOrigins-resource-pack.zip` / `BreadOrigins-<version>-resource-pack.zip` — origin orbs and origin relics

The art is deterministic, hand-drawn-style pixel art rendered locally by `tools/PixelPackGenerator.java`. Each pack uses vanilla item model overrides keyed by the custom model data written by its plugin.

For a production server, distribute the ZIP matching the server's Paper/Minecraft version or merge its assets into the server's main pack. The plugins remain playable without a pack; the underlying vanilla item is used as a fallback.
