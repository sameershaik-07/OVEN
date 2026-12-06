# LiteTunnel — Implementation Plan by Version

| Field | Value |
| --- | --- |
| Repository | `sameershaik-07/OVEN` on GitHub |
| Current version | **v0.1.0 — M0 technical spike (in progress)** |
| Last updated | 2026-12-06 |
| Requirements | `docs/PRD.md` (PRD v3.5) |
| Specifications | `docs/SRS.md` (SRS v3.5) |
| Architecture | `docs/SYSTEM_DESIGN.md` (System Design v1.4) |
| Visual style | `DESIGN.md` |

This file is the single place that says what the current version is, what each version contains, and when a version is finished. It is updated at the start and at the end of every version.

---

## 1. Current status

| Item | State |
| --- | --- |
| Documents | Done. PRD, SRS, system design, and design guide are written and checked against each other. |
| Working rules | `AGENTS.md` defines the invariants, build commands, code rules, security rules, and owner decisions. |
| Build tools | Installed in `~/tools`: Go, JDK 17, Android SDK with NDK. See §5. |
| v0.1.0 M0 spike | **Complete. Questions 1–12 have measured answers. KPI-1 and KPI-2 pass; KPI-9's heat target passes and its battery-drop part moved to M2 with owner approval.** |
| Next version | v0.2.0 may start. |

---

## 2. Versions at a glance

Versions before 1.0 are test builds. They are not published to users.

| Version | Name | Main goal | Requirements | Finished when |
| --- | --- | --- | --- | --- |
| v0.1.0 | M0 spike | Answer the open technical questions by measuring | None. A test app only. | All questions in §3 have measured answers |
| v0.2.0 | Server pool | Import, store, and test servers | FR-01, FR-02, FR-13 | AC-2 passes |
| v0.3.0 | Isolated browsing | Tabs with their own tunnel, cookies, and storage | FR-03, FR-04, FR-05, FR-06, FR-07, FR-12 | AC-1, AC-3, AC-4 pass |
| v0.4.0 | Live pages | Grid of live pages, pages that keep running, Lite mode, re-roll | FR-08, FR-09, FR-16, FR-17, FR-18 | AC-5, AC-6, AC-11, AC-12, AC-13 pass |
| v0.5.0 | Hardening | Leak tests, bridge security, panic wipe | FR-11, SRS-14, SEC-01 to SEC-07 | AC-7, AC-8, AC-9, AC-10 pass |
| v1.0.0 | First release | A release build that meets the targets | All P0 and P1 requirements except FR-19 | All KPIs met, or re-baselined in writing in the PRD |
| v1.1.0 | Website agents | Agents that carry out a task on the user's own website | FR-19 | AC-14 passes |

Later versions that are not planned yet: FR-14 (downloads and uploads) and FR-15 (per-tab user agent). Both are P2 in the PRD.

---

## 3. v0.1.0 — M0 technical spike

**Goal:** replace the estimates in the documents with measured numbers, and settle the design choices that depend on them.

This version does not build the app. It builds a small test app that is thrown away.

### 3.1 Work

| Step | What | Output |
| --- | --- | --- |
| 1 | Install the build tools | Go, JDK 17, Android SDK, NDK, gomobile |
| 2 | Build the stripped `libbox.aar` (SRS-01) | The library file, and its size |
| 3 | Check the library for 16 KB page alignment | Pass or fail |
| 4 | Run 10 tunnels side by side in one app process | Works, or does not |
| 5 | Send a request through a tunnel with OkHttp | Exit IP is the server's, not the device's |
| 6 | Open 10 WebViews with running pages and read the memory | Memory per tab |
| 7 | Cover one WebView with another and watch an animation | Animation keeps running, or stops |
| 8 | Scale WebViews into a grid and test touch | Memory cost, and touch position correct or not |
| 9 | Leave the app in the background with the screen on and off | How long page scripts keep running |
| 10 | Run the background service on Android 14 or later | Service starts and keeps the process alive |
| 11 | Run 10 tabs for 15 minutes | Battery drop and device temperature |

### 3.2 Questions this version must answer

| # | Question | Decides |
| --- | --- | --- |
| 1 | How large is the stripped library? | KPI-1, the app size target |
| 2 | Does `with_wireguard` build without `with_gvisor`? | SRS-01 |
| 3 | Is the library aligned to 16 KB pages? | SRS-01 |
| 4 | Can several sing-box instances run in one process? | ADR-003, how re-roll works |
| 5 | Does the sing-box configuration template pass `sing-box check`? | SRS §6.3 |
| 6 | How much memory does one WebView use? | The tab cap and KPI-2 |
| 7 | Do animations keep running in a covered WebView? | How full-screen mode lays out pages |
| 8 | What does the scaled grid cost in memory? | How the grid is built |
| 9 | Is touch correct inside a scaled grid cell? | How the grid is built |
| 10 | How long do scripts run in the background? | What the app promises about background running |
| 11 | Does the background service work on Android 14 and later? | FR-18 |
| 12 | Does Safe Browsing make network requests of its own? | SRS-14 |

### 3.3 Finished when

- Every question in §3.2 has a measured answer written into this file (§6).
- KPI-1 (app size), KPI-2 (memory), and KPI-9 (battery) are confirmed or given new targets in the PRD.
- The design choices ADR-003 (tunnels), ADR-008 (pages stay visible), and ADR-009 (scaled grid) are confirmed or replaced in the SRS.

**Owner decisions, 2026-12-06:** KPI-2 uses MiB, so 449 MiB passes against 450 MiB; Lite mode defaults above 6 tabs. KPI-9's heat target passes at M0, and its battery-drop part is measured at M2 because the reference phone must stay on USB for adb.

---

## 4. Later versions

### v0.2.0 — Server pool

| Item | Detail |
| --- | --- |
| Screens | Pool screen: list, import sheet, QR scanner |
| Components | Parsers, `KeystoreCipher`, Room database, `ServerRepository`, `TunnelConfigGenerator`, `HealthChecker` |
| Requirements | FR-01, FR-02, FR-13 |
| Finished when | AC-2 passes: wrong-credential servers are marked dead, and two servers with the same exit IP are flagged |

### v0.3.0 — Isolated browsing

| Item | Detail |
| --- | --- |
| Screens | Launcher, Browser (full-screen view only) |
| Components | `TabSessionManager`, `TunnelManager`, `ClientFactory`, `MemoryCookieJar`, `MemoryStorage`, `WebViewFactory`, `IsolatedWebViewClient`, `InterceptionProcessor`, `lt-boot.js`, `TabBridge` |
| Requirements | FR-03, FR-04, FR-05, FR-06, FR-07, FR-12 |
| Finished when | AC-1 (ten tabs show ten different addresses), AC-3 (kill switch), and AC-4 (cookie isolation) pass |

### v0.4.0 — Live pages

| Item | Detail |
| --- | --- |
| Screens | Browser gains the grid view and the task-free tab strip |
| Components | `TabStage`, `GridOverlay`, `MemoryWatchdog`, `SessionKeepAliveService` |
| Requirements | FR-08, FR-09, FR-16, FR-17, FR-18 |
| Finished when | AC-5, AC-6, AC-11, AC-12, and AC-13 pass |

### v0.5.0 — Hardening

| Item | Detail |
| --- | --- |
| Work | The document-start script for channels that bypass interception, the token gate, the error pages, panic wipe, the redacting logger |
| Requirements | FR-11, SRS-14, SRS-15, SEC-01 to SEC-07 |
| Finished when | AC-7 (nothing on disk), AC-8 (channel lockdown), AC-9 (panic wipe), and AC-10 (DNS leak) pass, and AC-3 and AC-8 and AC-10 pass together in one run |

### v1.0.0 — First release

| Item | Detail |
| --- | --- |
| Work | Performance pass, size pass, battery pass, store listing, user documentation that states the background limit and the known limitations |
| Finished when | Every KPI in the PRD is met, or its target is changed in the PRD with the measured reason |

### v1.1.0 — Website agents

| Item | Detail |
| --- | --- |
| Requirements | FR-19 and SRS-18 |
| Components | `TaskRunner`, `Planner`, `PageSnapshot`, `Executor` |
| Not decided yet | The logic of the two agents, which language model to use, how the planner sees that a step worked, and whether tasks run in the background. The project owner will define these. |
| Finished when | AC-14 passes |

---

## 5. Build tools

All tools are installed in the user folder, because this machine does not allow system-wide installs without a password.

| Tool | Location | Used for |
| --- | --- | --- |
| Go | `~/tools/go` | Building the sing-box core |
| JDK 17 | `~/tools/jdk17` | Android builds and the sing-box core build |
| Android SDK | `~/tools/android-sdk` | Android platform, build tools, NDK |
| gomobile | `~/go/bin` | Binding the sing-box core into `libbox.aar` |

The environment variables that point to them are added to `~/.bashrc`.

Note: the Android command-line tools (`sdkmanager`) run correctly with `JAVA_HOME=~/tools/jdk17`. Under JDK 25 they start but print no version.

---

## 6. M0 results

Filled in during v0.1.0. One row per question in §3.2.

| # | Question | Result | Measured on | Change made to the documents |
| --- | --- | --- | --- | --- |
| 1 | Library size | **`libbox.aar` 19 MB; `libbox.so` 58,081,224 bytes. Release APK 19,039,498 bytes (19.04 MB) with compressed native libraries, R8, arm64 only.** Uncompressed native libraries give a 58.7 MB APK. | Host build (Go 1.26.11, NDK 28.2, gomobile 0.1.13), `llvm-readelf`, Gradle 8.14.6 | KPI-1 met, including the 20 MB stretch; SRS-01 packaging rule; SYSTEM_DESIGN §16 |
| 2 | `with_wireguard` without `with_gvisor` | **Builds, but WireGuard cannot start.** The endpoint fails with `create WireGuard device: gVisor is not included in this build`. `with_gvisor` is mandatory. | Host, sing-box v1.14.8, Go 1.26.11 | SRS-01 tags and rationale; SRS §6.3; SYSTEM_DESIGN §16 |
| 3 | 16 KB page alignment | **Pass.** Every ELF `LOAD` segment has `Align 0x4000`; `zipalign -c -P 16 4` passes for the uncompressed `.so`. | `llvm-readelf -l`, Android `zipalign` | SRS-01 confirmed |
| 4 | Several instances in one process | **Pass on host and device after the cache-file patch.** Host: ten instances started in 5–10 ms each and served ten distinct loopback sources; closing all ten took 29 ms. Device: ten tunnels started 136–166 ms each after a 493 ms cold start and all ten probes returned HTTP 200 in 19–87 ms from `127.0.0.2`–`127.0.0.11`. Without the patch only the first instance starts; the rest fail after ~9.5 s with `initialize cache-file: timeout`. | Host harness (linux/amd64); vivo I2404, Android 16, arm64 | SRS-01 local patch; SRS-12; ADR-003 confirmed; SYSTEM_DESIGN §5.3, §16 |
| 5 | Configuration template passes `sing-box check` | **Pass after correction, host and device.** The v3.3 WireGuard outbound is rejected with `unknown field "server"`. The 1.14.8 form is an `endpoint` with `peers[]`; it passes `sing-box check` and starts with gVisor. On device `config.socks`, `config.wireguard`, `config.no_direct`, and `config.loopback` all returned `ok`. | `sing-box check` (host, with gVisor); on-device `Libbox.checkConfig` | SRS-03 and SRS §6.3 template replaced |
| 6 | Memory per WebView | **10 text-only tabs, stacked: app 327,369 KB + renderer 132,409 KB = 459,778 KB (449.0 MiB).** Graphics is 185,566 KB of the app PSS; Java heap is 12,748 KB. Average 45 MiB per tab including the shared base. 10 WebViews created in 409 ms (first 255 ms); pages loaded in 556–731 ms. Passes the 450 MiB KPI-2 target with almost no margin. | vivo I2404, Android 16, 5.6 GB RAM, 1080×2408, WebView 158.0.8127.92 | KPI-2 pass in MiB; SRS-11; PRD R-2; Lite mode defaults above 6 tabs |
| 7 | Animation in a covered WebView | **Runs at full speed.** The bottom tab, fully covered by the top tab, read 59 ticks (4/s) and 884 animation frames (~59/s) at 15 s; `document.visibilityState` stayed `visible`. The top tab read the same. Covering a page does not slow it. | vivo I2404, Android 16, two stacked WebViews | ADR-008 confirmed; SRS-10 |
| 8 | Memory cost of the scaled grid | **Scaled grid: app 323,445 KB + renderer 137,740 KB = 461,185 KB (450.4 MiB), no saving over stacked.** Cell-sized layout: app 246,398 KB + renderer 160,215 KB = 406,613 KB (397 MiB), 53 MiB (12%) less, but it reflows every page. The fallback is not worth losing FR-17's constant layout. | vivo I2404, Android 16, 10 cells (513×263 px) | ADR-009 confirmed; SRS-16; SYSTEM_DESIGN §10 |
| 9 | Touch in a scaled grid cell | **Correct in both modes.** Synthetic dispatch: 10/10 cells received exactly one tap, no cross-cell taps, in scaled and cell-sized grids. A real `adb shell input tap` in the scaled grid hit exactly one cell (cell 6, taps=1) at the correct local point. | vivo I2404, Android 16, 10 cells | ADR-009 confirmed; SRS-16 |
| 10 | Scripts in the background | **Timers slow to ~1/s, then freeze at ~90 s; animations stop sooner.** With the screen on and the app behind the launcher: at 30 s hidden the page had 65 ticks and 685 frames; ticks rose to 96 at 60 s and 107 at 91 s, then stayed at 107 through 454 s. Frames stopped at 685. `visibilityState` was `hidden`. The process and foreground service stayed alive. | vivo I2404, Android 16, four tabs, `specialUse` service | SRS-17 rewritten with the measured limit; PRD FR-18; KPI-8 note |
| 11 | Background service on Android 14 and later | **Works on Android 16 (SDK 36).** `M0Service` reported `isForeground=true`, `foregroundId=1`, `types=0x40000000` (`specialUse`), and `startRequested=true`; the process survived more than 8 minutes behind the launcher. The notification was not visible because `POST_NOTIFICATIONS` was not granted (`importance=NONE`); the service still ran. | vivo I2404, Android 16 | SRS-17 confirmed; notification permission note |
| 12 | Safe Browsing network requests | **No app-visible requests either way.** With Safe Browsing off and on, the WebView proxy logged exactly one `CONNECT example.com:443` per load and nothing else; the page loaded in both cases. A packet capture was not available, so Google Play Services traffic cannot be excluded. Keep Safe Browsing off. | vivo I2404, Android 16, logging proxy on `127.0.0.1:8888` | SRS-14; SYSTEM_DESIGN §16; keep the current default |

### 6.1 Other measured findings

These do not map to a numbered question but change the documents.

| Finding | Result | Evidence | Change made |
| --- | --- | --- | --- |
| libbox service API | 1.14.8 has no `BoxService`. The per-tunnel API is `Libbox.newCommandServer(handler, platform)`, `startOrReloadService(config, override)`, `closeService()`, `close()`. `CommandServer.Start()` is not needed and opens a Unix socket. | AAR class list, `experimental/libbox` source | SRS-02, SRS-12, SYSTEM_DESIGN §5.3, AGENTS §4 |
| Credentials written to disk | `startOrReloadService` writes the full config, including the WireGuard private key, to `BasePath/configuration.json` before starting, even when the start fails. The spike also found `CrashReport-<source>.log` and `PlatformMetadata-<source>.json` writes. | Host harness: `snapshot.bytes=677`, `snapshot.has_private_key=true` after a failed start | SEC-03, AC-7, SRS-02; spike redirects all three paths to `/dev/null` |
| Shared cache file | libbox always sets `PlatformLogWriter`, which made sing-box open `BasePath/cache.db`; the first instance held the bbolt lock and later instances failed after ~9.5 s with `initialize cache-file: timeout`. | Host harness, unpatched core | Local patch in `spike/m0/patches/cache-file.patch`; SRS-01; all configs set `cache_file.enabled=false` |
| Ten instances after the patch | Ten started in 5–10 ms, ten probes returned `127.0.0.2` … `127.0.0.11`, no `cache.db`, close took 29 ms. | `spike/m0/results/host-libboxcheck.jsonl` | ADR-003 confirmed on host; device run pending |
| Fail-closed routing | A tab whose SOCKS outbound points at a closed port returns `connection refused` through the tunnel; no direct fallback. A config with no route rule ends at `block-all`. | Host harness `dead.probe_error` | SEC-02 confirmed at the core level; app-level state still needs the device test |
| OkHttp version | 5.5.1 needs compileSdk 37; 5.4.0 needs 36. compileSdk 35 caps the project at 5.3.2. | `aar-metadata.properties` in each release | SRS Appendix A; `spike/m0/app/build.gradle.kts` |
| Platform `findConnectionOwner` must not return null | libbox 1.14.8 dereferences the result without a nil check (`experimental/libbox/service.go`). Returning `null` from `PlatformInterface.findConnectionOwner` crashed the whole process with `SIGSEGV` on the first SOCKS connection. A placeholder `ConnectionOwner` with an empty package list fixes it. | Device crash log, `M0Platform.java` | SRS-02 platform contract; SYSTEM_DESIGN §5.3 |
| Battery drop cannot be measured on USB | The reference phone must stay on USB for adb. The charger held the level: 82%→81% in 15 minutes, charge counter +1 mAh. The earlier run net-discharged 95 mAh and fell 92%→90%, so charger state varies. Temperature is measurable: 10 live tabs for 15 minutes raised the battery from 33.5 °C to 36.3 °C (+2.8 °C); the phone did not become hot. | `spike/m0/results/battery-clean.jsonl`, `battery-uncontrolled.jsonl` | KPI-9 heat passes; battery drop moved to M2 by the owner; PRD KPI-9; SRS-17 |
| Notification permission on Android 13+ | The `specialUse` foreground service ran with `isForeground=true`, but the notification had `importance=NONE` because `POST_NOTIFICATIONS` was not granted. The service still kept the process alive. | `dumpsys notification`, `dumpsys activity services` | SRS-17 already requires the permission request; keep it |

---

## 7. Version history

| Date | Version | Change |
| --- | --- | --- |
| 2026-12-06 | v0.1.0 | Started. Documents written (PRD 3.3, SRS 3.3, system design 1.2, design guide). Build tools installed. |
| 2026-12-06 | v0.1.0 | Built the arm64 core with gVisor and the cache-file patch. Measured AAR, `.so`, and release APK. Confirmed ten instances in one process and the corrected WireGuard endpoint. Documents moved to PRD 3.4, SRS 3.4, system design 1.3. |
| 2026-12-06 | v0.1.0 | Ran the device tests on a vivo I2404 (Android 16). Measured 10-tab memory, covered-page animation, grid memory and touch, background freezing, the `specialUse` service, and Safe Browsing proxy traffic. Confirmed ADR-003, ADR-008, and ADR-009 on device. Documents moved to PRD 3.5, SRS 3.5, system design 1.4. At that point KPI-2 was at its limit and KPI-9's battery drop was open. |
| 2026-12-06 | v0.1.0 | **M0 complete.** Owner set KPI-2's unit to MiB (449 MiB passes) and moved KPI-9's battery drop to M2; heat passes at +2.8 °C. v0.2.0 may start. |
