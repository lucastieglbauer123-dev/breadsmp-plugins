# BreadSMP plugins

This folder contains eleven standalone Paper plugins. Each plugin is a version-neutral JAR with its own storage, commands, and configuration. The seven BreadSMP gameplay plugins also ship resource-pack assets and BreadPass tier checks. BreadBridge is the optional outbound HTTPS bridge for BreadSMP account verification, server status, and Discord chat. ValeEssentials groups configurable TPA, trade, RTP, RTP pool, homes, warps, and spawn utilities in one JAR. ValeRefunds records death inventories and can send signed Discord approval actions through the Valen bot. KissMarryKill is a self-contained solo challenge with configurable prompts, pools, companions, and elite encounters. No inbound Minecraft port is required for the bridge. BreadPass unlocks premium behavior only for the seven tiered plugins.

## Install

1. Run `build.ps1` in PowerShell. It refreshes `build/compatibility.json` for Paper 26.3, 26.2, and 1.21.11, compiles all eleven plugins, and creates the packs.
2. Copy the required JARs from `build/output/` into the server's `plugins/` folder.
3. For the seven BreadSMP gameplay plugins, copy the matching `<Plugin>-<PaperVersion>-resource-pack.zip` into the server resource-pack host, or use the base pack when one pack must cover several tested versions. BreadBridge, ValeEssentials, ValeRefunds, and KissMarryKill do not need a resource pack.
4. Start the server once, edit each generated `plugins/<Plugin>/config.yml`, and restart. Avoid `/reload` for production state changes.
5. Install BreadPass before the BreadSMP plugins when premium access is enabled. Without it, every plugin remains functional in its free tier.

The current generated compatibility list is in [`build/compatibility.json`](build/compatibility.json). The official validation scripts are `verify.ps1` and `compatibility-test.ps1`.

## Free and premium behavior

Free mode is intentionally a narrow but usable demo. It has the complete core loop, but it is capped, slower, and less customizable. Public broadcasts include the BreadSMP upgrade watermark. Premium mode is enabled through BreadPass and removes the relevant caps, uses the premium cooldowns, unlocks the larger content roster, and removes the watermark from public broadcasts.

| Plugin | Free tier | Premium tier |
|---|---|---|
| BreadSteal | 12-heart cap, 1 heart per kill, 1-heart withdraw/gift, Revival Beacon required, top 5 | Configured heart cap, configured stealing, larger withdraw/gift amounts, direct revives, top 50 |
| BreadRanked | Sword kit only, top 5, 20-second queue cooldown | All configured kits, top 100, 10-second queue cooldown |
| BreadMoney | $100 payment cap, $500 cash-note cap, 20-second action cooldowns, top 5 | $1,000,000 configured cap, 10-second cooldowns, top 100 |
| BreadLands | 1 claim, 1 trusted player, 30-second claim cooldown, top 5 | 8 claims, 25 trusted players per claim, 10-second cooldown, top 100 |
| BreadDuel | Sword kit, 20-second request cooldown | All configured kits, 10-second request cooldown, full spectator restore |
| BreadAnarchy | 1 home, $500 bounty cap, limited chaos event intensity | 5 homes, $1,000,000 bounty cap, stronger event intensity |
| BreadOrigins | Human, Avian, and Merling, 2x ability cooldown, 2x origin-change cooldown | Full configured origin roster and normal cooldowns |
| BreadBridge | One-time Discord verification codes, status heartbeat, and chat relay | Expanded dashboard and analytics hooks later |

All tiers still use the same persistent data format and can be upgraded without wiping player data. The tier is evaluated at action time, so a license can be enabled without rebuilding the JARs.

## Plugin guide

### BreadSteal

LifeSteal hearts are stored per UUID. Kills transfer hearts only outside configured protected worlds and outside Creative/invulnerable play. Heart fragments are signed custom items; right-clicking one increases the player's current/max heart state within the active tier cap. The plugin clamps old data when a player enters free mode so an old premium-sized profile cannot bypass the free cap.

Commands: `/breadsteal`, `/hearts`, `/breadsteal top`, `/withdrawheart [amount]`, `/gift <player> <hearts>`, `/revive <player>`, and `/sethearts <player> <amount>` for staff. Free players need a crafted Revival Beacon to revive someone; premium access removes that item requirement. Data is stored in `data.yml`.

### BreadRanked

Ranked ratings are stored independently per configured kit. A result requires both players to be in the same world, using the same kit, and not protected by the repeat-kill window. ELO uses the configured K-factor and minimum rating. Queue pairing only matches players on the same kit; leaving the server removes the player from the queue.

Commands: `/rank [player]`, `/ranked top`, `/ranked season`, `/ranked queue`, and `/ranked kit [kit]`. Free players can use the default sword kit. Data is stored in `data.yml`.

### BreadMoney

Balances are integer cents. Physical cash notes contain a signed amount and signature, so arbitrary renamed paper cannot be deposited. Withdrawals drop leftovers on the ground instead of deleting cash when an inventory is full. Depositing a stack or using `/deposit` is protected by a cooldown. Console and player staff can use `/money admin <give|take|set> <player> <amount>`.

Commands: `/balance [player]`, `/pay <player> <amount>`, `/cash <amount>`, `/deposit`, `/baltop`, and `/money admin ...`. Set `cash.secret` to a unique, random value on each server before handling cash notes. Changing it invalidates every note in circulation. Data is stored in `data.yml`.

### BreadLands

Claims are chunk-keyed by world, X, and Z. Build, interaction, explosions, pistons, and PVP checks are independent and honor their configuration. Trusted players can build and use containers. Explosion protection removes only blocks inside claims, and piston movement into a claim is blocked. The `/lands top` leaderboard counts actual claim ownership instead of showing only a total.

Commands: `/land claim`, `/land unclaim`, `/land trust <player>`, `/land untrust <player>`, `/land flag pvp <on|off>`, `/land map`, `/land info`, and `/lands top`. Data is stored in `data.yml`.

### BreadDuel

Duel requests expire, are rate-limited, and remember the requested kit. A match snapshots inventory, armor, effects, health, food, fire, flight, gamemode, and location. The snapshot is restored immediately for living players and on respawn for dead players; quitting during a match no longer leaves the player wearing the temporary kit. `/duel leave` remains usable even when command locking is enabled.

Commands: `/duel <player> [kit]`, `/duel accept [player]`, `/duel deny`, `/duel leave`, `/duel spectate <player>`, `/duel kits`, and `/duel reload`. Free players have the sword kit. Data is stored in `data.yml`.

### BreadAnarchy

Block activity is recorded asynchronously so normal block breaking is not held up by disk I/O. Entries include old and new materials. Staff can use `/anarchy rollback <player> <seconds>` to restore logged block changes when the current block still matches the recorded result. The retention window is applied at startup. Chaos events validate their names, respect the enabled flag, and implement mob rush, unstable gravity, and double drops.

Commands: `/anarchy status`, `/anarchy events`, `/anarchy event start <event>`, `/anarchy log <player>`, `/anarchy rollback <player> <seconds>`, `/anarchy bounty <player> <amount>`, `/anarchy sethome [name]`, `/anarchy home [name]`, `/anarchy tpa <player>`, `/anarchy tpaccept`, and `/anarchy reload`. Data is stored in `data.yml`; the activity log is `activity.log`.

### BreadOrigins

Origins are selected from configuration and stored per UUID. Free mode exposes a small fixed roster; premium mode exposes every configured origin. Passive-effect cleanup only removes potion effects previously marked as applied by BreadOrigins, rather than clearing unrelated effects from other plugins. Enderian blink checks the world border, feet/head clearance, solid ground, and liquids before teleporting.

Commands: `/origin`, `/origin menu`, `/origin choose <origin>`, `/origin random`, `/origin ability`, `/origins list`, plus staff set/reset/reload commands. Data is stored in `data.yml`.

### BreadBridge

BreadBridge targets Paper 1.21.11 first. On join, an unlinked player receives a short-lived one-time code and a clickable BreadSMP Discord invite. They finish verification through the bot's private modal, so the code never has to be posted in a public ticket. The plugin stores the link by Minecraft UUID, sends status heartbeats, and relays Minecraft chat outbound to the bot. Discord-to-Minecraft messages are delivered through the same signed event queue. The bridge is disabled until `bridge.base-url` and `bridge.secret` are configured.

### ValeEssentials

ValeEssentials is the configurable all-in-one player utility plugin. Each feature can be disabled under `features.<name>.enabled`, or staff can use `/valeessentials toggle <feature> <on|off>`. `/rtp` opens a dimension GUI for the enabled Overworld, Nether, and The End worlds; `/rtp pool` places players into a timed group queue that sends them to one safe destination area. Trades use a shared inventory GUI, require both players to ready, verify destination inventory capacity, and return offered items when cancelled. TPA requests include clickable green accept and red deny buttons. Homes, warps, spawn, and cancelled-trade returns are stored in `data.yml`.

Commands: `/tpa`, `/tpahere`, `/tpaccept`, `/tpdeny`, `/trade`, `/rtp`, `/sethome`, `/home`, `/delhome`, `/homes`, `/setwarp`, `/warp`, `/delwarp`, `/warps`, `/spawn`, `/setspawn`, and `/valeessentials reload|toggle ...`.

See [`ValeEssentials-ARCHITECTURE.md`](ValeEssentials-ARCHITECTURE.md) for the player-flow diagram and state reference, and [`ValeEssentials-TEST-MATRIX.md`](ValeEssentials-TEST-MATRIX.md) for the acceptance checks and remaining manual validation.

### KissMarryKill

`/kmk` opens three distinct prompts from the player's selected pool. Each round uses Kiss, Marry, and Kill once; assigning an action to a second prompt moves it from the first. The menu expires after 15 seconds by default; `timeout-choice` is used first for unanswered prompts, then the other unused actions fill the rest. Closing or forfeiting the menu consumes the configured cost and cooldown but does not resolve the prompts.

Kiss applies the prompt's configured effects, items, and XP. Marry spawns a persistent companion that follows and defends its owner, or grants the configured gear. Tameable mobs are tamed, and companions cannot target their owner. The sample Witch gives its owner regeneration after damage; the sample Creeper drops gunpowder and keeps nearby Skeletons from targeting its owner. Companion Creeper explosions are disabled. Companions are removed when the player starts another round. Kill spawns a named elite nearby; it drops configured rewards and XP when defeated, and an unfinished encounter expires after its configured lifetime.

`/kmk pool <easy|hard|chaos>` selects a pool for that player. Add pools and prompts in `plugins/KissMarryKill/config.yml`. A prompt's `kind` labels its theme in the menu; it does not place blocks or change a biome by itself. Configure each prompt's Kiss, Marry, and Kill outcomes to define what those choices do, including for item- and event-themed prompts. `/kmk streak` shows completed kill-round streaks. Each three survived kill rounds adds 0.25x to Kiss rewards, and streak also increases the chance of rare elite drops. Set `cost.type` to `none`, `item`, or `levels` to configure the entry cost. `/kmk compass [player]` gives an admin-marked Fate Compass that opens the same round flow on right-click.

Commands: `/kmk`, `/kmk streak`, `/kmk pool <name>`, `/kmk compass [player]`, and `/kmk reload`. Player streaks, pool preference, cooldown expiry, and unfinished kill-round outcomes are stored in `data.yml`.

### ValeRefunds

Every player death creates a durable `VR-YYYYMMDD-number` case and snapshots the main inventory, armor, and offhand. Approved items are delivered immediately when the player is online; overflow and offline deliveries go to a mailbox claimed with `/refund claim`.

Players can use `/refund status` and `/refund claim`. Staff with `vale.refund.staff` can use `/refund list`, `/refund view <case>`, `/refund approve <case>`, and `/refund deny <case> <reason>`.

For Discord buttons, configure `plugins/ValeRefunds/config.yml` with the Valen bot's public HTTPS URL, a new 32+ byte `bridge.secret`, and the Discord guild ID. Configure the bot's matching `BRIDGE_SECRET`, restart it, and run `/refund setup channel:#refund-review`. Discord approvals are signed, queued, and applied by the Paper plugin; the bot never directly edits inventories. Disable/remove the old Skript before enabling this plugin so deaths and `/refund` are not handled twice.

## Shared integrations

- BreadPass: optional premium license bridge. The plugins use reflective calls, so they still load when BreadPass is absent.
- Discord: premium-only webhook delivery. Configure `integrations.discord-webhook` with an HTTPS Discord webhook URL.
- BreadBridge: configure `bridge.base-url`, `bridge.secret`, and `bridge.invite-url` in `plugins/BreadBridge/config.yml`; use the same bridge secret in the bot environment. Codes are one-time and expire automatically.
- Vault, PlaceholderAPI, ProtocolLib, Packetevents, Dynmap, BlueMap, WorldEdit, and CoreProtect remain soft dependencies. They are not bundled, and the standalone core does not fail when they are missing.

## Verification and troubleshooting

Run these after changing source or configuration defaults:

```powershell
Set-Location .\plugins
.\build.ps1
.\verify.ps1
.\compatibility-test.ps1
```

`compatibility-test.ps1` downloads the three configured Paper servers, boots all eleven JARs together, checks that all eleven initialize, and fails on plugin load exceptions. If a server stops during startup, inspect that version's `build/compatibility-tests/<version>/compatibility.log`. The most common deployment mistakes are using the wrong resource-pack ZIP, changing a cash secret without migrating notes, or installing BreadPass after the first server start without restarting.

See [`RECIPES.md`](RECIPES.md), [`RESOURCE-PACKS.md`](RESOURCE-PACKS.md), and [`IMPLEMENTATION-STATUS.md`](IMPLEMENTATION-STATUS.md) for the item catalog, pack details, and integration boundaries.
