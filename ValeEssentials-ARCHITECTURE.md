# ValeEssentials

ValeEssentials is the configurable player-utility plugin for the BreadSMP server. It keeps small player utilities in one JAR while allowing each feature to be disabled independently in `config.yml` or with `/valeessentials toggle`.

```mermaid
flowchart TD
    C[Player command or GUI click] --> F{Feature enabled?}
    F -- no --> M[Clear disabled message]
    F -- yes --> S{Feature state}
    S --> T[TPA request + expiry]
    S --> X[Secure trade session]
    S --> R[RTP destination search]
    S --> P[RTP pool queue]
    S --> H[Home / warp / spawn location]
    T --> W[Warmup + movement check]
    R --> W
    H --> W
    P --> W
    X --> E[Both sides ready]
    E --> I[Capacity check]
    I --> D[Exchange or safely return items]
    W --> L[Teleport on main server thread]
    H --> Y[(data.yml)]
    X --> Y
```

## Player commands

| Area | Commands |
| --- | --- |
| TPA | `/tpa`, `/tpahere`, `/tpaccept`, `/tpdeny` |
| Trade | `/trade <player>`, `/trade cancel` |
| RTP | `/rtp`, `/rtp pool`, `/rtp pool leave`, `/rtp pool status` |
| Homes | `/sethome`, `/home`, `/delhome`, `/homes` |
| Warps | `/setwarp`, `/warp`, `/delwarp`, `/warps` |
| Spawn | `/spawn`, `/setspawn` |
| Admin | `/valeessentials reload`, `/valeessentials toggle <feature> <on|off>` |

## Important states

- RTP: menu → enabled Overworld, Nether, or The End button → safe location search → warmup → teleport.
- RTP pool: waiting → countdown once the minimum is reached → one destination area → individual safe positions.
- Trade: open → item offers → each player ready → inventory capacity check → exchange, or cancellation with item return.
- TPA: pending → clickable green accept or red deny button → warmup → teleport, with movement cancelling the warmup.

The diagram is an architecture reference, not a screenshot of a live server.
