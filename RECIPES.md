# BreadSMP custom content

All recipes are registered at runtime with namespaced keys, so they do not overwrite vanilla recipes. Every custom result also carries custom model data for the matching resource pack.

- BreadSteal: heart (`red dye` + `totems` + `diamond`), revival beacon (`emerald blocks` + `netherite ingots` + `beacon` + `nether star`). `/gift` transfers permanent hearts between online players.
- BreadRanked: ranked token and division badge. `/ranked kit <crystal|sword|axe|mace|spear|nethpot|uhc>` selects a per-kit rating profile.
- BreadMoney: market token. Cash notes remain signed and physical, can be dropped on death, and are deposited by right-click or `/deposit`.
- BreadLands: claim marker and land permit. `/land map` gives a marker when the player does not already have one.
- BreadDuel: duel token and arena key. Duel requests accept a kit suffix, for example `/duel Alex crystal`; inventory and effects are restored after the fight, including after a death respawn.
- BreadAnarchy: chaos shard and bounty contract. The plugin also has persisted homes plus `/anarchy tpa` and `/anarchy tpaccept`.
- BreadOrigins: origin orb and origin relic. The roster includes free starter origins and additional premium-eligible origins with positive and negative effects.

The free tier remains usable: public leaderboards cap at five entries, player-facing cooldowns are doubled, and the free origin roster is capped by `selection.free-origin-limit`. Premium gates are kept in the code through BreadPass reflection rather than hard-linking the optional plugin.
