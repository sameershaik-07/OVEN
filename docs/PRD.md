# LiteTunnel Multi-Tab Browser — Product Requirements Document

| Field | Value |
| --- | --- |
| Product name | LiteTunnel Multi-Tab Browser |
| Platform | Android (minSdk 28 / Android 9.0, targetSdk 35 / Android 15, arm64-v8a) |
| Architecture | Ultra-lightweight native Android (System WebView + OkHttp + stripped sing-box `libbox.aar`) |
| Document version | 3.5 |
| Supersedes | 3.4 (which superseded 3.3, 3.1, and 3.2, which superseded 3.0) |
| Date | 2026-12-06 |
| Status | Ready for development. APK size and 10-tab memory are measured; memory is at its limit. The battery-drop target is still open because the reference phone cannot be unplugged while adb is in use. |
| Companion documents | `docs/SRS.md` (SRS v3.5), `docs/SYSTEM_DESIGN.md` (System Design v1.4), `DESIGN.md` (visual style) |

---

## 0. What changed in v3.1 and why

v3.0 was reviewed against upstream sources before development starts. Every change below is documented with its source in SRS Appendix A.

| Area | v3.0 said | Research found | v3.1 change |
| --- | --- | --- | --- |
| APK size | < 15 MB, core "about 6 MB" | The official sing-box Android app (arm64, all features) is 37 MB. Full `libbox.aar` builds are 85–97 MB. No public build supports the "~6 MB core" figure. | Target raised to **≤ 25 MB**, stretch goal ≤ 20 MB, arm64-only. Measured in M0. |
| Kill switch | "Abort all tab network requests if its tunnel drops" | WebView has network paths that request interception never sees: WebSocket, WebRTC, HTML form POST navigations, service workers. | New **FR-12 (P0)**: those paths must be blocked or fail closed. |
| Background tab freezing | Pause JS timers per tab with `pauseTimers()` | `pauseTimers()` is global: it pauses every WebView in the app, not one tab. | FR-10 reworded. Mechanism in SRS-10. |
| IP re-roll | Hot-swap one tab's tunnel | A libbox instance has no per-outbound switch. Selector outbounds can only be changed through the Clash API. | FR-08 kept. Per-tab tunnel instance specified in SRS-12. |
| Pool health check | "TCP/UDP latency, 1500 ms timeout" | WireGuard does not answer TCP or UDP probes. Only an end-to-end request proves a tunnel works. | FR-02 redefined as an end-to-end check that also returns the exit IP. |
| Unique servers | One unique server per tab gives one IP per tab | Two configs can share an exit IP (two peers on one WireGuard server). | FR-04 now warns when there are fewer distinct exit IPs than tabs. |
| Launch speed | All 10 tunnels "loading pages within 2.5 s" | The 150 ms stagger alone takes 1.35 s before any handshake or page load. | KPI split into tunnel-ready time and page-load time. |
| Turbo Lite Mode | "3x faster, 60% less RAM" | Not measured. | Reworded as targets measured on a reference page set. |
| Panic wipe | Everything "wiped in < 500 ms" | Destroying 10 WebViews on the main thread cannot be guaranteed in 500 ms. | Split: network and cookies dead within 500 ms, WebViews destroyed within 2 s. |
| Encrypted storage | "Encrypted Room SQLite" (implies SQLCipher) | SQLCipher adds several MB per ABI. | Field-level encryption with Android Keystore instead (SRS §5). |

### What changed in v3.2

v3.2 adds two features requested after v3.1: a grid of live pages, and pages that keep working when they are not the tab in front.

| Area | v3.1 said | v3.2 change |
| --- | --- | --- |
| Background tabs | Freeze tabs that are not selected (FR-10). | FR-10 is withdrawn. **FR-16 (P0)** keeps every open page running while LiteTunnel is in use. |
| Viewing tabs | One tab on screen at a time. | **FR-17 (P0)** adds a grid that shows every open page, live and interactive. |
| App in the background | Nothing specified. | **FR-18 (P0)** keeps the app alive when the user switches to another app or turns the screen off. WebView itself limits what pages can do then. See SRS-17. |
| Memory pressure | Put background tabs to sleep when memory is low. | Only done when memory is critically low, because otherwise the whole app is killed. |
| Battery and heat | Not measured. | New risk R-8 and new M0 measurement, because pages that keep running use more CPU and GPU. |

### What changed in v3.3

v3.3 adds one planned feature, to be built after the first release: automation agents that operate a website on the user's behalf.

| Area | Change |
| --- | --- |
| Website automation | **FR-19 (P2, planned)** adds two agents per tab: a planner that decides the next action, and an executor that carries it out on the page. The user names the site and the task. |
| Risks | Two new risks about cost and about agents acting on the wrong element. |

### What changed in v3.4

v3.4 records what the M0 spike measured about the native core. No feature was added or removed.

| Area | Change |
| --- | --- |
| WireGuard and gVisor | sing-box 1.14.8 no longer has a WireGuard outbound. WireGuard is an `endpoint`, and it needs the `with_gvisor` build tag even though LiteTunnel never opens a TUN device. SRS-01 and SRS §6.3 corrected. Host start confirmed; device confirmed in v3.5. |
| Core size | The arm64 core with gVisor and the local cache-file patch is 19 MB (14 MB without gVisor). KPI-1 stays at ≤ 25 MB for the release APK; the release measurement is recorded at M0. |
| Per-tab instances | The core enables a shared cache database whenever libbox sets its platform log writer, so only the first instance in a process started. A local patch removes that database; ten instances then started in one process and served ten distinct source addresses. ADR-003 confirmed on the host and in v3.5 on the device. |
| Credentials at rest | libbox writes the full configuration, including private keys, to `BasePath/configuration.json` before it starts an instance, even when startup fails. The app must block that write. SEC-03 and AC-7 extended. |

### What changed in v3.5

v3.5 records the device measurements. No feature was added or removed.

| Area | Change |
| --- | --- |
| Ten tabs of memory | 10 text-only tabs used 459,778 KB total PSS (app + renderer): 449 MiB, or 471 MB in decimal units. This is at the KPI-2 limit if the target means MiB and over it if the target means decimal MB. The owner must define the unit and choose between a re-baseline and a lower tab cap on 4 GB devices. |
| Pages not on screen | A covered page keeps full-speed timers and animation. The app leaving the foreground is different: timers fall to ~1/s for 60 s and then freeze at about 90 s; animation stops sooner. SRS-17 now states this measured limit, and the product must not promise background page execution. |
| Grid | Scaled cells receive touch correctly. Laying pages out at cell size saves only 53 MiB (12%) and reflows pages, so ADR-009 stays. |
| Service and Safe Browsing | The `specialUse` foreground service works on Android 16. Safe Browsing on and off produced the same single proxy request, so it stays off pending a packet capture. |
| Battery and heat | 10 live tabs for 15 minutes raised the battery temperature by 2.8 °C and the phone did not become hot. Battery drop could not be measured while the phone was attached to USB; KPI-9 remains open. |

---

## 1. Executive summary

Standard Android VPN apps take the OS's single VpnService slot and push all device traffic through one IP address. Standard mobile browsers share cookies across tabs and use a lot of memory.

LiteTunnel is a fast, lightweight Android browser that lets the user open up to 20 isolated tabs at once. Each tab gets its own proxy or VPN tunnel and its own in-memory session storage, so tabs browse from different IP addresses at the same time on mid-range and budget phones (3–4 GB RAM).

LiteTunnel does not use VpnService and needs no root. Each tab's requests are routed through a local proxy port owned by that tab.

---

## 2. Goals and non-goals

### Goals

1. Open 1–20 tabs, each with a different exit IP, on a 4 GB RAM phone without crashes.
2. No cookie, storage, or login state shared between tabs.
3. No request from a tab ever leaves through the device's real IP address.
4. Leave nothing on disk: cookies, storage, and page data live only in RAM.
5. Stay small enough to install on budget phones.
6. Keep every open page running. A page must not stop working just because the user is looking at another tab.
7. Show all open pages at once in a grid, each one live.

### Non-goals for v1

- Being a general-purpose daily browser (no extensions, no sync, no password manager).
- File uploads and downloads (both use WebView paths that cannot carry a body through the per-tab tunnel; see SRS-06).
- Hiding the device fingerprint. All tabs share one user agent and hardware fingerprint.
- Routing other apps' traffic. LiteTunnel only tunnels its own tabs.

---

## 3. Target users

| Persona | Need |
| --- | --- |
| QA and localisation testers | Check geo-restricted content and localised behaviour in several countries at once on one device. |
| Privacy and security researchers | Isolated sessions with distinct exit IPs and no cookie sharing between tabs. |
| Multi-account operators | Several concurrent, isolated sessions on one site without shared-cookie conflicts. |

---

## 4. User flows

1. **Pool setup.** Open Config Pool. Import WireGuard (`.conf`), SOCKS5, or HTTP/HTTPS proxies from a file, pasted text, or a QR code. Tap **Ping All**. Each server is tested end to end and shows its latency and exit IP. Dead servers are marked.
2. **Launch.** Open Home. Choose the number of tabs (1–20). The RAM indicator shows whether the phone can handle it. Enter a URL or leave it blank. Optionally turn on Turbo Lite Mode. Tap **Launch Tabs**.
3. **Browse and re-roll.** Tabs open one after another. Every page keeps running, including the ones not on screen. Switch tabs from the top tab strip. If a tab's IP is slow or blocked, tap **Shuffle IP** on that tab to move it to a different server. Other tabs keep their connections.
4. **Grid view.** Tap **Grid** to see every open page at once as a grid of live pages. Each page is the real page, still running, and can be tapped and scrolled in its cell. Tap a page's label to open it full screen. Pages are not reloaded when switching between grid and full screen.
5. **In the background.** The user switches to another app or turns the screen off. LiteTunnel shows a notification: "LiteTunnel is running, N tabs open". Pages keep working at a slower rate, which Android decides. When the user comes back, every page is where it was and was not reloaded. The notification has a **Close all tabs** button.
6. **Panic.** Tap **Panic / Close All**. Every tab's network access and cookies are gone within 500 ms. All WebView objects are destroyed within 2 s.
7. **Automate a website (planned).** The user enters the address of their own website and a task in plain words, for example "add the first item to the cart, open Contact us, and type a question in the help box". They launch tabs. In every tab, two agents do the task: a planner decides what to do next, and an executor does it on the page, scrolling and tapping and typing at a natural pace. Each tab shows whether its task is running, finished, or stuck. The user can stop all agents with one tap.

---

## 5. Functional requirements

Priorities: P0 = must have for v1, P1 = should have, P2 = could have (deferred).

| ID | Feature | Requirement | Priority | Change |
| --- | --- | --- | --- | --- |
| FR-01 | Multi-protocol import | Import WireGuard `.conf`, SOCKS5, and HTTP/HTTPS proxies by file picker, bulk paste, or QR scan. Duplicate servers are detected and skipped. Credentials are encrypted at rest. | P0 | Added dedupe and encryption at rest. |
| FR-02 | Pool health check | Test every server end to end: open a temporary tunnel, fetch an HTTPS IP-echo endpoint, record latency and exit IP. Timeout 5 s. Mark failures as dead. Flag servers that share an exit IP. At most 6 checks run at once. | P0 | Rewritten. |
| FR-03 | Tab selector | Choose 1–20 tabs. A live indicator reads free system memory and shows Safe, Caution, or Over budget. | P0 | None. |
| FR-04 | 1:1 assignment | Shuffle healthy servers and give each tab a different one. Warn the user if there are fewer healthy servers than tabs, or if fewer distinct exit IPs than tabs. | P0 | Added exit-IP check. |
| FR-05 | Per-tab tunnel | Every HTTP/HTTPS request from a tab goes only through that tab's local proxy port. The port listens on 127.0.0.1 only. | P0 | None. |
| FR-06 | In-memory isolation | Cookies, localStorage, and sessionStorage are kept per tab in RAM. IndexedDB, Cache Storage, and service workers are disabled. Nothing is written to disk. Destroying a tab erases its state. | P0 | Added disabled storage types and disk check. |
| FR-07 | Fail-closed kill switch | If a tab's tunnel fails, that tab stops making requests until the user retries. It never falls back to the device IP address. The tab shows an error page with Retry and Re-roll IP buttons. | P0 | Clarified. |
| FR-12 | WebView channel lockdown | Block every WebView network path that bypasses per-tab routing: WebSocket, WebRTC, WebTransport, form POST navigations, service workers. If a path cannot be routed through the tab's tunnel, it must fail closed. | P0 | **New.** |
| FR-13 | Credential protection | Server credentials are encrypted with a key held in Android Keystore. They are excluded from backups and never written to logs. | P0 | **New.** |
| FR-08 | Single-tab re-roll | Move one tab to a new random healthy server in under 2 s. Other tabs keep their connections and are not reloaded. | P1 | Added time target and "no reset" rule. |
| FR-09 | Turbo Lite Mode | Optional. Blocks images, video, audio, and custom fonts. Targets on the reference page set: at least 50% fewer bytes transferred and at least 35% less per-tab memory than normal mode. | P1 | Numbers replaced with measurable targets. |
| FR-11 | Panic wipe | One tap ends all tab network access and clears all in-memory cookies and storage within 500 ms. All WebView objects and tunnels are destroyed within 2 s. | P1 | Timing split. |
| FR-10 | Background tab freezing | Withdrawn in v3.2. Replaced by FR-16. | — | **Withdrawn.** |
| FR-16 | Continuous background execution | Every open page keeps running while LiteTunnel is in use, whether or not it is the tab on screen. Timers, scripts, media, and network requests continue. Switching tabs never pauses, reloads, or re-creates a page. | P0 | **New.** |
| FR-17 | Grid of live pages | A grid view shows every open page as a live, interactive page. Each page can be scrolled and tapped inside its cell. Tapping a page's label opens it full screen. Long-press for Shuffle IP, Reload, and Close. Switching between grid and full screen never reloads a page or changes how the page is laid out. | P0 | **New.** |
| FR-18 | Keep running when the app is in the background | When the user switches to another app or turns the screen off, LiteTunnel stays alive through a permanent notification. Pages keep working as far as Android allows, and they continue without reloading when the user returns. The notification has a **Close all tabs** button. | P0 | **New.** Raised to P0 after the user confirmed the notification is acceptable. |
| FR-19 | Website automation agents (planned) | The user gives a website address and a task in plain words. In each tab, a planner agent decides the next action and an executor agent carries it out: scrolling, tapping buttons, and typing. The agents act only on the named website. Each tab shows the task status. The user can stop all agents with one tap. | P2, after the first release | **New in v3.3.** |
| FR-14 | Downloads and uploads | Support file upload and download through the tab's tunnel. | P2 | **New, deferred.** |
| FR-15 | Per-tab user agent | Give each tab a different user agent. | P2 | **New, deferred.** |

---

## 6. Non-functional requirements and KPIs

| ID | Metric | Target | Status |
| --- | --- | --- | --- |
| KPI-1 | Release APK size (arm64-v8a) | ≤ 25 MB. Stretch: ≤ 20 MB. | Measured at M0: **19.04 MB** with compressed native libraries (release, R8, arm64 only). Stretch met. Uncompressed native libraries give 58.7 MB and miss the target. |
| KPI-2 | RAM with 10 tabs in Lite Mode | < 450 MB total PSS, counting the app process and the WebView renderer processes. No out-of-memory crashes on a 4 GB device. | **Measured at M0: 459,778 KB total PSS (449 MiB; 471 MB decimal) with 10 text-only tabs.** Meets the target only if MB means MiB; misses by 4.6% in decimal units. The unit and the tab cap are an owner decision. See R-2. |
| KPI-3 | Tunnel ready | Every tunnel passes a handshake within 2.5 s of Launch on a network with round-trip time ≤ 100 ms. | Revised. |
| KPI-4 | Page load | Tab K sends its first page request within (150 ms × K) + 300 ms of Launch. | New. |
| KPI-5 | Leak protection | Zero IP, DNS, or WebRTC leaks in the acceptance tests (SRS §9). | Scope clarified by FR-12. |
| KPI-6 | UI smoothness | No frozen frame longer than 250 ms while tabs are being created. | New. |
| KPI-7 | Cold start | App interactive in under 1.5 s on the reference device. | New. |
| KPI-8 | Background execution | While the app is in use, a page that is not on screen runs its timers at the same rate as the page on screen. | New in v3.2. |
| KPI-9 | Battery and heat | With 10 tabs in Lite Mode for 15 minutes, the device does not become hot to the touch and the battery drops by less than 15%. | **Heat measured at M0: +2.8 °C over 15 minutes with 10 live tabs; not hot.** The battery drop could not be measured while the phone was attached to USB for adb. Still open until an unplugged run. |

Reference device for all measurements: an arm64 phone with 4 GB RAM running Android 13 or later. Results from a second device with 3 GB RAM are recorded but do not gate release.

---

## 7. Milestones and exit criteria

| Milestone | Scope | Exit criteria |
| --- | --- | --- |
| M0 Technical spike | Build the stripped `libbox.aar`. Measure its size. Run 10 tunnels side by side. Measure memory and battery per WebView. Check the grid and the background service. Run a packet-capture leak test. | Every item in the list "Items the M0 spike must settle" (System Design §16) has a measured answer. KPI-1, KPI-2, and KPI-9 are confirmed or re-baselined with measured numbers. |
| M1 Server pool | Import, dedupe, encryption at rest, health check. | Acceptance test AC-2 passes. |
| M2 Isolated browsing | Tabs, request routing, cookie and storage isolation, kill switch. | AC-1, AC-3, AC-4 pass. |
| M3 Lite mode, grid, and memory | Turbo Lite Mode, grid of live pages, continuous background execution, running in the background, memory pressure handling, re-roll. | AC-5, AC-6, AC-11, AC-12, AC-13 pass. |
| M4 Hardening | Channel lockdown, bridge security, teardown. | AC-3, AC-7, AC-8, AC-9 pass. |
| M5 Release | Performance pass, size pass, store listing. | All KPIs met or re-baselined in writing. |
| Later: automation agents | FR-19: planner, executor, task screen, status display. | AC-14 passes. Built only after the first release. |

---

## 8. Risks

| ID | Risk | Impact | Mitigation |
| --- | --- | --- | --- |
| R-1 | Stripped sing-box core is larger than expected. | APK over 25 MB. | Measured first at M0. Options: arm64-only build, drop more optional features, accept a larger APK. |
| R-2 | 10 WebViews use more than 450 MB. | **Measured: 449 MiB (471 MB decimal).** KPI-2 is met only if the target means MiB; it is at the limit either way. | Lite mode by default above 6 tabs. Lower the default tab cap on 4 GB devices. Put background tabs to sleep only when memory is critical. Settle the unit and the cap before v0.4.0. |
| R-3 | A WebView network path we have not blocked leaks. | A request uses the real IP. | Every known path is blocked (FR-12). A packet capture runs in every release test. |
| R-4 | Sites detect the injected JavaScript and block the tab. | Some sites show a bot check. | Accepted for v1. Leak prevention comes first. Logged as a known limitation. |
| R-5 | Form POST and iframe POST break on some sites. | Some logins and payment widgets fail. | The top-frame form POST bridge covers most cases. Failures fail closed and show an explanation. |
| R-6 | Running several sing-box instances in one process has not been done upstream. | Re-roll needs a slower fallback. | Checked at M0. Fallback in SRS-12. |
| R-7 | The device's WebView is too old for document-start scripts. | Isolation shims race with page scripts. | The app checks the feature and refuses to start a session if it is missing. |
| R-8 | Pages that keep running drain the battery and heat the phone. | KPI-9 missed. Users stop using the app. | Heat measured at M0 (+2.8 °C in 15 minutes, not hot). Battery drop still needs an unplugged run. Options: pause pages only while the app is in the background, or an optional battery saver setting. |
| R-9 | WebView slows or stops pages when the app is in the background. | Pages progress slowly, or stop, while another app is in front or the screen is off. | Android and WebView behaviour that no app can override. The app offers a setting that lets the user exempt it from battery saving. The limit is explained in the app. Measured at M0. |
| R-10 | The grid makes pages slow or stops their animations. | Grid is not usable. | Checked at M0. Fallback in SRS-16. |
| R-11 | Google Play rejects the background service. | The app cannot be updated on Google Play. | The service uses the type Android provides for cases no other type covers, with a written explanation. Checked before the store release. Installing outside Google Play is not affected. |
| R-12 | Agents are slow or expensive with many tabs. | Tasks take too long or cost too much. | Only the planner calls a language model. The executor runs on the device. Each task has a step limit. |
| R-13 | An agent taps the wrong element or leaves the named website. | Unwanted entries on the user's site, such as test orders or support messages. | The agents act only on the named website. A step limit stops runaway tasks. The user can stop all agents with one tap. |

---

## 9. Glossary

| Term | Meaning |
| --- | --- |
| Tab | One isolated browsing session: one WebView, one tunnel, one cookie jar. |
| Tunnel | One sing-box instance with one local SOCKS5 port and one remote server. |
| Pool | The user's saved list of servers. |
| Exit IP | The public IP address websites see for a tunnel. |
| Re-roll | Moving one tab to a different server. |
| Fail closed | Refusing a request instead of sending it without the tunnel. |
| Hibernation | Replacing a background tab's page with a blank page while keeping its URL and session. Only used when memory is critical. |
| Grid view | The view that shows every open page at once as live pages. |
| Full-screen view | The view that shows one tab at full size. |
| Planner | The agent that decides which action a tab takes next. |
| Executor | The agent that carries out a planner's action on the page. |
| Task | The plain-language instruction the user gives the agents, plus the website it applies to. |
