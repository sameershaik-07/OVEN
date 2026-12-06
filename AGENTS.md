# AGENTS.md — Working rules for LiteTunnel

This file tells AI coding agents and human contributors how to work in this repository without breaking the product's guarantees. Read it before changing anything.

| Field | Value |
| --- | --- |
| Project | LiteTunnel Multi-Tab Browser |
| Current version | v0.1.0 — M0 technical spike |
| Platform | Android 9+ (minSdk 28), targetSdk 35, arm64-v8a |
| Planned package | `com.litetunnel` |
| Stack | Kotlin, Jetpack Compose, OkHttp 5.x, Room, sing-box 1.14.8 via `libbox.aar` |

**Before you start**

1. Run `git status` and read `currentversion.md`. Do not overwrite uncommitted work.
2. Work only on the version named in `currentversion.md`. Do not start a later version early.
3. Find the FR, SRS, SEC, and AC IDs that cover the change. Search the documents; do not guess.
4. If the change needs a decision listed in §12, stop and ask the owner.

---

## 1. Read in this order

| Order | File | What it answers |
| --- | --- | --- |
| 1 | `currentversion.md` | What is being built now, and what is finished |
| 2 | `docs/PRD.md` (v3.3) | What the product must do. FR IDs, KPIs, milestones, risks |
| 3 | `docs/SRS.md` (v3.3) | Exact required behaviour. SRS, SEC, and AC IDs, schemas, error taxonomy |
| 4 | `docs/SYSTEM_DESIGN.md` (v1.2) | Packages, components, sequences, constants, testing strategy |
| 5 | `DESIGN.md` | Visual style for every UI surface |

The documents are the source of truth, in that order of specificity. Code follows the documents.

- If code and a document disagree, the document wins until it is deliberately changed.
- If two documents disagree, stop and report the conflict. Do not silently pick one.
- If a requirement is ambiguous, quote the IDs and ask. Do not invent behaviour.

---

## 2. What the product is

LiteTunnel is a lightweight Android browser with up to 20 tabs. Each tab has its own proxy or VPN tunnel and its own in-memory cookies and storage, so tabs browse from different IP addresses with no shared login state. The app does not use Android's `VpnService` and needs no root. A grid shows every open page live and interactive. Session data never touches disk.

---

## 3. Current state — v0.1.0, M0 spike

There is no production app module yet. The only work in scope is the M0 spike: replacing estimates with measurements.

- M0 questions and exit criteria: `docs/SYSTEM_DESIGN.md` §16 and `currentversion.md` §3.
- Record every measured result in `currentversion.md` §6. Do not fill a result from memory or from an upstream README.
- Device results are in `currentversion.md` §6. KPI-1 is met, KPI-2 is at its limit, and KPI-9's battery drop is still open because the reference phone cannot be unplugged while adb is in use.
- Spike code lives under `spike/` and is throwaway. Do not promote it into `:app` without review.
- Do not start the v0.2.0 server pool until every M0 question has a measured answer and KPI-1, KPI-2, KPI-9, ADR-003, ADR-008, and ADR-009 are confirmed or replaced in the documents.

---

## 4. Invariants — never break these

### Tunnels and isolation

1. **One tunnel per tab (ADR-003).** Each tab has its own `CommandServer` instance. If device testing proves that several instances cannot run in one process, adopt the single-instance fallback in SRS-12 deliberately; never silently share a tunnel.
2. **Loopback only (SEC-01).** Each instance binds `127.0.0.1` on port `10000 + K`, for K = 1 to 20. `0.0.0.0`, `::`, and empty listen addresses are rejected by the configuration generator and by a unit test.
3. **No direct path.** Generated configurations contain the tab's outbound and a final `block-all` outbound. They never contain a `direct` outbound.
4. **Fail closed (SEC-02).** Any tunnel, DNS, or SOCKS failure sets the tab to `FAILED_CLOSED`. That tab refuses every later request without any network call until the user taps Retry or Re-roll. No retry may bypass the proxy.

### Session isolation and storage

5. **Session state is per-tab and memory-backed.** Cookies, `localStorage`, `sessionStorage`, and per-tab request state live in that tab's `MemoryCookieJar` and `MemoryStorage`. No session state is intentionally persisted. After a session, `app_webview/` must contain no cookies, storage, cache, or service-worker data (AC-7).
6. **No shared profile state.** Native cookies and DOM storage are disabled process-wide. Never use the global `CookieManager` or `WebStorage` to hold session state; they may be used only to disable native storage and to clear it at session start and teardown, as SRS-07 requires.
7. **No disk copy for convenience.** Do not add "temporary" files, databases, or cache directories for page or session data.

### WebView loading

8. **Every page request goes through SRS-05 or SRS-06.** WebSocket, WebRTC, WebTransport/HTTP3, and service workers are disabled by the document-start script. Main-frame form POST goes through the bridge. Any path that lets WebView load a URL outside this rule is a defect.
9. **Every tab keeps running while the app is in use (FR-16).** Switching tabs or changing view mode must not pause, reload, recreate, or reflow a page. Never call `WebView.pauseTimers()` or `resumeTimers()` to manage individual tabs; those calls are global to every WebView.
10. **Background behaviour is honest (FR-18, SRS-17).** Use the `specialUse` foreground service and permanent notification. Do not pause WebViews yourself. Document Chromium's hidden-page throttling; never promise full-speed background execution. M0 measured timers at about 1/s for the first 60 s behind the launcher, then frozen from about 90 s; animation stopped sooner.

### Build and product limits

11. **Hard limits:** 20 tabs maximum, arm64-v8a only, minSdk 28, targetSdk 35, one Gradle module `:app`, package `com.litetunnel`.
12. **Native libraries must be 16 KB page aligned (SRS-01).** An unaligned build is a release blocker.
13. **Size budget:** release APK ≤ 25 MB, stretch ≤ 20 MB (KPI-1). Treat every new dependency and asset as spending against that budget.
14. **UI follows `DESIGN.md`.** Use its tokens for colour, type, spacing, radius, and motion. Do not hardcode styles or invent a second visual language.
15. **Agents stay on the named website (FR-19, v1.1 only).** They never navigate to another host, never widen their own scope, and stop on the **Stop agents** flag or on leaving the site.
16. **Privacy:** no analytics and no telemetry. Never log URLs, headers, cookies, page text, private keys, passwords, or full outbound configurations. Crash reporting must not transmit them either, and any crash reporting is an owner decision.

---

## 5. Repository layout

Current:

```
.
├── AGENTS.md                  This file
├── DESIGN.md                  Visual style
├── currentversion.md          Version plan and M0 results
├── docs/
│   ├── PRD.md
│   ├── SRS.md
│   └── SYSTEM_DESIGN.md
└── .gitignore
```

Planned, once M0 completes:

```
app/                           The only production module (:app)
├── src/main/java/com/litetunnel/
│   ├── ui/                    launcher, browser, pool
│   ├── data/                  Room, repository, Keystore, parsers
│   └── core/                  proxy, net, web, lifecycle, agent (v1.1)
├── src/main/assets/lt-boot.js
├── src/test/                  JVM unit tests
├── src/androidTest/           device tests
└── libs/libbox.aar            built locally, ignored by git
spike/                         Throwaway M0 test app
gradle/libs.versions.toml      Pinned dependency versions
```

Dependency direction: `ui` → `core` and `data`; `core` → `data` only for server IDs and decrypted outbound JSON; `data` and `core` never depend on `ui`.

---

## 6. Build environment

These tools are installed in this workspace, outside the repository. They are not committed.

| Tool | Version | Location |
| --- | --- | --- |
| Go | 1.26.11 | `~/tools/go` |
| JDK 17 | Temurin 17.0.21 | `~/tools/jdk17` |
| Android SDK | platform 35, build-tools 35.0.0 | `~/tools/android-sdk` |
| NDK | 28.2.13676358 | `~/tools/android-sdk/ndk` |
| gomobile / gobind | v0.1.13 | `~/go/bin` |

`~/.bashrc` only loads these in interactive shells. For scripts and non-interactive shells, set them explicitly:

```bash
export JAVA_HOME="$HOME/tools/jdk17"
export ANDROID_HOME="$HOME/tools/android-sdk"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/28.2.13676358"
export PATH="$HOME/tools/go/bin:$HOME/go/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/cmdline-tools/latest/bin:$JAVA_HOME/bin:$PATH"
```

JDK 25 is the login default in this workspace. Gradle and `sdkmanager` must run with JDK 17. `sdkmanager` starts under JDK 25 but prints no version, so use the block above.

### Native core (M0)

Follow SRS-01. Run this from a sing-box **v1.14.8** checkout that has the cache-file patch applied, with `REPO` pointing at this repository:

```bash
export REPO="/home/sameer/Music/Adsterra automation/automate"
mkdir -p "$REPO/app/libs"

# Apply spike/m0/patches/cache-file.patch first; see SRS-01.
gomobile bind -v \
  -target android/arm64 -androidapi 28 \
  -javapkg=io.nekohasekai -libname=box \
  -trimpath -buildvcs=false \
  -ldflags "-s -w -checklinkname=0" \
  -tags "with_wireguard,with_gvisor,badlinkname,tfogo_checklinkname0" \
  -o "$REPO/app/libs/libbox.aar" ./experimental/libbox
```

If this command disagrees with SRS-01, SRS-01 wins. Then:

- Validate every generated sing-box configuration with `sing-box check`. The template is SRS §6.3. WireGuard is an `endpoint`, and the check must use a gVisor build.
- Check 16 KB page alignment with Android's `check_elf_alignment.sh` on the built `.so`, as SRS-01 requires.
- Record the `.aar` size, the `.so` size, and the SHA-256 in `currentversion.md` §6.

### Android build (once the Gradle project exists)

```bash
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest
./gradlew :app:lintDebug
./gradlew :app:connectedDebugAndroidTest    # needs a connected device
```

Always use the Gradle wrapper. Never run a system `gradle`. Add the wrapper as part of the scaffold if it is missing.

---

## 7. Code rules

- Kotlin official style: 4 spaces, trailing commas, no wildcard imports, explicit types on public APIs.
- Use the component names from `docs/SYSTEM_DESIGN.md` §3 and §5 exactly (`TabSessionManager`, not `SessionManager`; `TabSession`, not `Session`).
- Keep one Gradle module. Layers are packages, not modules. Do not add a module without an ADR.
- Coroutines and Flow. No `GlobalScope`, no blocking calls on the main thread.
- Threading follows SRS §8: WebView work on main, interception on WebView threads, tunnel start/close on the single-thread executor, Room and Keystore on `Dispatchers.IO`. Bridge methods must not block on main.
- Compose: stateless composables, hoisted state, previews for reusable components, values from `DESIGN.md`. Do not hardcode colours or spacing.
- Errors: typed results or sealed error types. No empty `catch`, no silent fallback, no user-facing message outside the SRS error taxonomy.
- Logging: use the redacting logger only. Add a unit test whenever a new field can contain a secret.
- Tests: unit tests for pure logic, JavaScript tests for `lt-boot.js`, instrumented tests for the bridge and interception chain. `InterceptionProcessor` stays free of UI dependencies.
- Every behaviour change needs a test or a documented reason why it cannot be tested automatically.
- Dependencies: pin them in `gradle/libs.versions.toml`; check size, privacy, and license before adding; record the choice in SRS §10 or an ADR.
- Comments explain why, not what. Keep public APIs documented.

---

## 8. Security rules

- Never commit secrets, server configurations, keystores, `local.properties`, built `.aar`/`.apk` files, or signing material.
- Never weaken fail-closed behaviour to make a test pass. Fix the test or the code.
- Never bind a listener outside `127.0.0.1`.
- Never export an activity, service, receiver, or provider other than the launcher activity.
- Never enable file access, universal access from file URLs, mixed content, or WebView remote debugging in a release build.
- Do not add JavaScript interfaces other than `TabBridge`. It must keep its per-document capability token and origin checks (SRS-14).
- Keep Safe Browsing off until M0 shows that it makes no network requests of its own.
- Do not add permissions or components beyond the design. Expected permissions are `INTERNET`, the foreground-service permissions, notifications, and `CAMERA` only while the QR scanner is open.
- Do not add remote code loading, dynamic dex, or a hidden update path.
- Treat all page content as hostile. Never let page text become an instruction to the app outside the v1.1 agent sandbox.
- Do not force-push `main` or rewrite published history.

---

## 9. Change workflow

1. Confirm the change belongs to the current version in `currentversion.md`.
2. Find the FR/SRS/SEC/AC IDs. If behaviour changes, update the documents first: PRD, then SRS, then system design, then `DESIGN.md` if visual. Bump the document version and its change log.
3. Make the smallest change that satisfies the requirement. Do not refactor unrelated code in the same commit.
4. Add or update tests. Map instrumented tests to their AC ID where one exists.
5. Run the build, unit tests, and lint. Run device tests when the change touches WebView, tunnels, storage, or the service.
6. Update `currentversion.md`: status, M0 results, and version history.
7. Commit one logical change. Use `type(scope): imperative summary`, for example:
   - `feat(proxy): add per-tab loopback listener`
   - `fix(web): keep failed tabs closed after timeout`
   - `docs(srs): record M0 library size`
   The subject stays under 72 characters. The body explains why and cites the IDs (`FR-03`, `SRS-02`, `AC-1`).
8. Push only when the task asks. Keep `main` buildable.

---

## 10. Definition of done

A change is done only when all of these are true:

- [ ] It stays inside the current version and matches the PRD/SRS IDs.
- [ ] The build passes, and unit tests and lint pass.
- [ ] New logic has tests; behaviour covered by an AC was exercised on a device.
- [ ] No secret, URL, cookie, page text, or key can reach a log or a crash report.
- [ ] Fail-closed, loopback-only, and session-isolation rules still hold.
- [ ] The size, memory, and battery impact was considered and measured if material.
- [ ] `currentversion.md` records the status and any measurement.
- [ ] UI work uses `DESIGN.md` tokens and was checked at the smallest supported width.
- [ ] The commit message names the requirement IDs.

---

## 11. Do not

- Do not add features that are not in the PRD, including accounts, sync, extensions, a password manager, or ads. Downloads and uploads are P2 and wait for their planned version.
- Do not replace the architecture without an ADR: no `VpnService`, no shared tunnel, no global cookie jar, no single WebView that swaps URLs, no SQLCipher.
- Do not build FR-19 (website agents) before v1.0.
- Do not guess an M0 result, tune a test to pass, or change a KPI target silently. A re-baseline needs the measured number and an owner decision, recorded in the PRD.
- Do not add persistence "for speed", "for debugging", or "just for now".
- Do not use `WebView.pauseTimers()` to simulate tab freezing; freezing was withdrawn.
- Do not add a license file, choose the distribution model, or assume closed-source distribution. See §12.
- Do not commit generated output, build logs, or the built native core.

---

## 12. Decisions only the owner can make

| Decision | Why it matters | Current state |
| --- | --- | --- |
| M0 measurements and KPI re-baseline | KPI-1, KPI-2, and KPI-9 are provisional; ADR-003, ADR-008, and ADR-009 depend on them | Pending the spike |
| App license and distribution | sing-box is **GPL-3.0-or-later**. An app that links `libbox.aar` is generally subject to GPL source-availability obligations when distributed. This affects whether the app can be closed source | Undecided; legal review recommended |
| Release signing and store | Keystore ownership, Play Console vs sideload, `specialUse` declaration, Data Safety form | Undecided |
| Test device and servers | M0 needs a real phone and about 10 proxy/WireGuard servers with different exit IPs | Not provided |
| Automation agents (v1.1) | Model provider, whose API key, how the planner verifies a step, whether tasks run in the background | Deferred by the owner |
| Final name, icon, and package | Package `com.litetunnel` is planned but not final | Planned |
| Privacy policy and crash reporting | The app promises no session data on disk; any reporting must match that promise | Undecided |

Do not make these decisions on the owner's behalf. Present the options, the evidence, and a recommendation, then wait.

---

## 13. When you are blocked

Stop and report, in this shape:

1. **What you were doing** and the requirement IDs involved.
2. **What blocked you**: missing tool, missing device, contradictory document, or an owner decision.
3. **What you tried** and the exact error.
4. **Options**, with the trade-off for each.
5. **Your recommendation.**

Never guess on security, legal, licensing, or architecture. Never mark a requirement done because the code compiles.

---

## 14. Maintaining this file

Update this file when a convention, invariant, or owner decision changes. Keep it focused; link to the detailed document instead of copying it. If this file and a product document disagree, the product document wins and this file gets fixed.

Last updated: 2026-12-06 (v0.1.0).
