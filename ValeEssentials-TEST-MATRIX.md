# ValeEssentials acceptance matrix

This is the test plan for the current ValeEssentials implementation. It records the checks that can be automated in the repository and the gameplay checks that still require a real player session.

| Area | Check | Evidence | Status |
| --- | --- | --- | --- |
| Packaging | `plugin.yml`, `config.yml`, and main class are present in the JAR | `verify.ps1` | Verified |
| Compilation | ValeEssentials and shared sources compile against the cached Paper API | `javac --release 21` | Verified |
| Startup | Plugin loads and enables with the other BreadSMP plugins | Paper 26.3, 26.2, and 1.21.11 startup harness | Verified |
| Configuration | Invalid RTP pool sizes and home limits are corrected on enable/reload | `validateConfig()` | Code-reviewed |
| TPA | Request, expiry, accept, deny, cooldown, warmup, movement cancellation | Live player session | Unverified here |
| Trade | Protected sides, ready-state buttons, capacity check, cancellation return, quit return | Live two-player session | Unverified here |
| RTP | GUI dimension selection, safe block checks, cooldown, warmup | Live player session | Unverified here |
| RTP pool | Minimum queue, countdown, leave, disconnect cleanup, shared destination area | Live multi-player session | Unverified here |
| Homes/warps | Set, list, delete, missing-world handling, persistence after restart | Live player session | Unverified here |
| Shutdown | Pending teleports cancel; open trade items return; pending returns persist | Paper stop/restart plus live inventory | Partially verified |
| Compatibility | Paper 26.3, 26.2, and 1.21.11 from the live matrix | `compatibility-test.ps1` | Verified |

The Paper startup check is an actual server run, not a mock screenshot or conceptual result. It uses a disposable flat world so the timing reflects plugin startup instead of normal terrain generation. Player-facing GUI behavior still needs manual gameplay validation with two connected accounts.
