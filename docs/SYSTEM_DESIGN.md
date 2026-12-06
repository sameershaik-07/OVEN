# LiteTunnel Multi-Tab Browser — System Design

| Field | Value |
| --- | --- |
| Document version | 1.4 |
| Date | 2026-12-06 |
| Based on | PRD v3.5 (`docs/PRD.md`) and SRS v3.5 (`docs/SRS.md`). Visual style: `DESIGN.md` (Cal.com-inspired). |
| Status | Proposed. Items marked **[M0]** are measured; see §16. |

This document explains how LiteTunnel is built. It does not add requirements. Where it gives a detail the SRS leaves open, the detail is a design choice and can be changed without touching the PRD.

Diagrams use Mermaid. They render on GitHub, GitLab, Obsidian, and VS Code with a Mermaid extension.

---

## 1. Design principles

1. **One tab, one tunnel, one cookie jar.** Nothing that identifies a session is shared between tabs.
2. **Fail closed everywhere.** Any request that cannot be sent through the tab's tunnel is refused.
3. **Nothing on disk.** Cookies, storage, and page data exist only in RAM. The only stored data is the encrypted server list.
4. **The WebView's own network stack never connects.** All traffic goes through OkHttp, which is given exactly one proxy per tab.
5. **Small on purpose.** One Gradle module, few dependencies, arm64 only.
6. **Pages never stop.** A WebView is never paused, hidden, detached, resized, or reloaded because the user looked at another tab or changed the view.

---

## 2. Technology stack

| Layer | Choice | Reason |
| --- | --- | --- |
| Language | Kotlin | |
| UI | Jetpack Compose, single `Activity` | Lighter than XML layouts or multiple activities. |
| WebView | System `WebView` through `AndroidView` | The product is a browser. |
| WebView helpers | androidx.webkit 1.9.0 or later | Document-start scripts. |
| HTTP | OkHttp 5.x | SOCKS proxy support, streaming bodies, WebSockets later. |
| Storage | Room | Server list only. |
| Crypto | Android Keystore, AES-GCM | No extra library. |
| Native core | sing-box 1.14.x as `libbox.aar` | WireGuard endpoint plus SOCKS5 and HTTP outbounds. Built with `with_gvisor`; see SRS-01. |
| QR | ZXing core | Under 1 MB. |

Exact library versions are pinned when the project is created and recorded here.

---

## 3. Build shape

The app is one Gradle module, `:app`, with the package `com.litetunnel`. Layers are separated by package, not by module. Extra modules add build configuration and no size benefit at this scale.

```
com.litetunnel
├── LiteTunnelApp            Application: redacting logger, Keystore warm-up, WebView pre-warm
├── ui
│   ├── MainActivity         Single activity, Compose navigation
│   ├── launcher             LauncherScreen, LauncherViewModel
│   ├── browser              BrowserScreen, TabStrip, TabStage, GridOverlay, BrowserViewModel
│   └── pool                 PoolScreen, ImportSheet, QrScanScreen, PoolViewModel
├── data
│   ├── ServerConfigEntity, ServerConfigDao, AppDatabase
│   ├── ServerRepository     Import, dedupe, health state
│   ├── KeystoreCipher       AES-GCM encrypt and decrypt
│   └── parsers              WireGuardConfParser, ProxyTextParser, QrDecoder
└── core
    ├── proxy                TunnelManager, TunnelConfigGenerator, LibboxPlatform, HealthChecker
    ├── net                  ClientFactory, MemoryCookieJar, MemoryStorage,
    │                        FailClosedInterceptor, InterceptionProcessor
    ├── web                  WebViewFactory, IsolatedWebViewClient, TabBridge,
    │                        ErrorPage, assets/lt-boot.js
    ├── lifecycle            TabSessionManager, TabSession, MemoryWatchdog,
    │                        SessionKeepAliveService
    └── agent                TaskRunner, Planner, PageSnapshot, Executor (planned)
```

Dependency direction: `ui` depends on `core` and `data`. `core` depends on `data` only for server IDs and decrypted outbound JSON. `data` and `core` never depend on `ui`.

---

## 4. Component overview

```mermaid
flowchart TB
    subgraph UI[ui]
        L[LauncherScreen] 
        B[BrowserScreen]
        P[PoolScreen]
    end
    subgraph Lifecycle[core.lifecycle]
        TSM[TabSessionManager]
        MW[MemoryWatchdog]
    end
    subgraph Web[core.web]
        WV[WebView 1..N]
        IB[IsolatedWebViewClient]
        BR[TabBridge]
    end
    subgraph Net[core.net]
        CF[ClientFactory]
        CJ[MemoryCookieJar]
        MS[MemoryStorage]
        FC[FailClosedInterceptor]
        IP[InterceptionProcessor]
    end
    subgraph Proxy[core.proxy]
        TM[TunnelManager]
        CG[TunnelConfigGenerator]
        HC[HealthChecker]
        LB[libbox CommandServer 1..N]
    end
    subgraph Data[data]
        SR[ServerRepository]
        DB[(Room)]
        KS[KeystoreCipher]
    end
    VM[BrowserViewModel]

    L --> VM
    B --> VM
    VM --> TSM
    P --> SR
    TSM --> TM
    TSM --> CF
    TSM --> WV
    MW --> TSM
    WV --> IB
    IB --> IP
    WV --> BR
    BR --> CJ
    BR --> MS
    BR --> CF
    IP --> CF
    IP --> FC
    FC --> CJ
    CF --> LB
    TM --> CG
    TM --> LB
    HC --> TM
    SR --> DB
    SR --> KS
    TSM --> SR
```

---

## 5. Core components

### 5.1 TabSessionManager (`core.lifecycle`)

Owns every open tab. It is the only class allowed to create or destroy a `TabSession`, a tunnel, or a WebView.

```kotlin
class TabSessionManager(
    private val tunnelManager: TunnelManager,
    private val clientFactory: ClientFactory,
    private val webViewFactory: WebViewFactory,
    private val serverRepository: ServerRepository,
    private val memoryWatchdog: MemoryWatchdog,
    private val tunnelExecutor: Executor,
    private val scope: CoroutineScope
) {
    val sessions: StateFlow<List<TabSession>>
    val selectedTab: StateFlow<Int?>

    suspend fun launch(tabCount: Int, url: String?, liteMode: Boolean): LaunchResult
    fun select(tabIndex: Int)
    fun retry(tabIndex: Int)
    suspend fun reroll(tabIndex: Int): RerollResult
    fun closeTab(tabIndex: Int)
    fun terminateAll()
    fun hibernateBackgroundTabs(destroyWebViews: Boolean)
}
```

`launch` rejects the request before creating anything if there are too few healthy servers or too little memory. The UI shows the reason.

### 5.2 TabSession

One per tab. Lives in memory only.

```kotlin
class TabSession(
    val tabIndex: Int,                     // 1..20
    val port: Int,                         // 10001..10020
    val liteMode: Boolean,
    val cookieJar: MemoryCookieJar,
    val storage: MemoryStorage,
    val okHttpClient: OkHttpClient,
    var currentUrl: String,
    var webView: WebView?,                 // null while hibernated or before creation
    var tunnel: TunnelHandle?,
    var serverId: Long?,
    var exitIp: String?,
    val tokenGate: BridgeTokenGate
) {
    @Volatile var connectionState: ConnectionState
    @Volatile var hibernated: Boolean
}
```

State machine:

```mermaid
stateDiagram-v2
    [*] --> INITIALIZING
    INITIALIZING --> CONNECTED: tunnel probe succeeded
    INITIALIZING --> FAILED_CLOSED: tunnel start or probe failed
    CONNECTED --> FAILED_CLOSED: request failed (timeout, connection, proxy)
    FAILED_CLOSED --> INITIALIZING: Retry (re-probe) or Re-roll (new tunnel)
    CONNECTED --> HIBERNATED: critical memory pressure
    HIBERNATED --> CONNECTED: tab selected and page reloaded
    CONNECTED --> [*]: close tab or Panic
    FAILED_CLOSED --> [*]: close tab or Panic
    HIBERNATED --> [*]: close tab or Panic
```

Only `TabSessionManager.retry` and `reroll` may leave `FAILED_CLOSED`. A request failure never retries on its own.

### 5.3 TunnelManager (`core.proxy`)

```kotlin
class TunnelManager(private val libbox: LibboxPlatform, private val executor: Executor) {
    fun start(port: Int, server: DecryptedServer): TunnelHandle   // blocking, call on executor
    fun close(handle: TunnelHandle)                               // blocking, call on executor
    fun closeAll(handles: List<TunnelHandle>)
}
```

`start` does four things in order: check that the port is free, generate JSON, call `Libbox.newCommandServer`, call `startOrReloadService`. If the start throws, the handle is discarded and the port is released. libbox writes the full config to `BasePath/configuration.json` before starting; the app prevents that write (SRS-02).

Each tunnel is one libbox `CommandServer` with one SOCKS inbound and one outbound or WireGuard endpoint (SRS-02, SRS-03). The core build includes the cache-file patch; without it, only the first instance in a process can start. The fallback for a device-only failure is described in SRS-12. **[M0 host: ten instances pass]**

### 5.4 TunnelConfigGenerator

Turns one server into the JSON from SRS §6.3.

- Outbound JSON is produced by three small builders: `WireGuardOutbound`, `SocksOutbound`, `HttpOutbound`.
- The generator always writes `"listen": "127.0.0.1"`, adds the `block-all` outbound, and sets `route.final` to `block-all`.
- It never emits a `direct` outbound.
- Unit tests assert these four properties for every protocol.

### 5.5 HealthChecker

Implements SRS-13. It uses `TunnelManager` to start a temporary tunnel on a port from 10201 to 10250, sends one request through it, records the exit IP and the time taken, then closes the tunnel. Concurrency is limited to 6 with a semaphore.

Results are written to Room by `ServerRepository`.

### 5.6 WebViewFactory and IsolatedWebViewClient (`core.web`)

`WebViewFactory.create(session)` builds a WebView with the settings from SRS-07 and SRS-08, adds the bridge object, and registers the document-start script. The script is one file, `assets/lt-boot.js`, so it can be reviewed and tested on its own.

`IsolatedWebViewClient` holds three callbacks:

| Callback | Job |
| --- | --- |
| `shouldInterceptRequest(view, request)` | Hand the request to `InterceptionProcessor`. |
| `shouldOverrideUrlLoading` | Handle `litetunnel://reroll`. Refuse other non-HTTP schemes. |
| `onPageStarted`, `doUpdateVisitedHistory` | Update `session.currentUrl`. |

### 5.7 InterceptionProcessor (`core.net`)

Contains the decision chain from SRS-05. It has no Android dependencies beyond the WebView request types, so it can be unit-tested with plain request objects.

```kotlin
class InterceptionProcessor(private val session: TabSession, private val errorPage: ErrorPage) {
    fun process(request: RequestInfo): Result   // WebResourceResponse or null (never: every http(s) request is answered)
}
```

Decision chain, in order:

```mermaid
flowchart TD
    A[Request] --> B{http or https?}
    B -- no --> X1[Block]
    B -- yes --> C{Local or private destination?}
    C -- yes --> X1
    C -- no --> D{Tab CONNECTED?}
    D -- no --> E{Main frame?}
    E -- yes --> X2[Return error page at this URL]
    E -- no --> X3[Return 502, empty body]
    D -- yes --> F{Has a body and did not come from the bridge?}
    F -- yes --> X4[Return 451, empty body]
    F -- no --> G{Lite mode and URL looks like media or font?}
    G -- yes --> X5[Return empty body]
    G -- no --> H[Forward through the tab's OkHttp client]
    H --> I{Success?}
    I -- yes --> J{Lite mode and Content-Type is media or font?}
    J -- yes --> X5
    J -- no --> K[Stream response to WebView]
    I -- no --> X6[Mark tab FAILED_CLOSED, then X2 or X3]
```

A main-frame request in a failed tab receives the error page as the response for the requested URL. The address bar keeps the real address, so Retry is a normal reload.

### 5.8 ClientFactory and FailClosedInterceptor (`core.net`)

`ClientFactory.create(session)` returns the per-tab client from SRS-05. All clients share one `ConnectionPool` and one `Dispatcher`. A pooled connection remembers its proxy, so a connection opened for one tab can never be reused by another.

`FailClosedInterceptor` is the last line of defence inside OkHttp. It throws if the tab is not `CONNECTED` or if the client's proxy is not a SOCKS proxy on 127.0.0.1.

### 5.9 MemoryCookieJar and MemoryStorage

`MemoryCookieJar` follows the browser cookie rules: domain match, path match, expiry, `Secure`, and `HttpOnly`. It is a `ConcurrentHashMap` of host to cookie list. It has a `clear()` method and a `snapshotFor(url)` method used by the `document.cookie` shim.

`MemoryStorage` is two maps per tab, one for `localStorage` and one for `sessionStorage`. Each maps an origin to a key-value map. `clearSession(origin)` runs when the top-level document changes.

### 5.10 SessionKeepAliveService (`core.lifecycle`)

A foreground service that runs from the first tab to the last. It does no work itself. Its only job is to tell Android that the user knows the app is running, so the process is not treated as a cached app.

- **Start.** `TabSessionManager.launch` starts it before creating the first tab. Starting a foreground service is allowed because the app is on screen at that moment.
- **Stop.** `terminateAll()` stops it after the tunnels are closed. If the system stops the service, the tabs stay as they are. The user sees no notification then, which is acceptable.
- **Notification.** Low-importance channel. Text: "LiteTunnel is running, N tabs open". Updated whenever a tab is opened or closed. One action: **Close all tabs**.
- **Close all tabs action.** The action opens `MainActivity` with an extra that says "close all". The activity passes it to `TabSessionManager.terminateAll()`. No exported component is needed, because the pending intent targets the app's own launcher activity.

```xml
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_SPECIAL_USE" />
<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />

<service
    android:name=".core.lifecycle.SessionKeepAliveService"
    android:exported="false"
    android:foregroundServiceType="specialUse">
    <property
        android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE"
        android:value="Keeps the user's open browser tabs and their proxy tunnels alive while another app is in front." />
</service>
```

On Android 13 and later the app asks for the notification permission the first time the user launches tabs. If the user refuses, the service still runs and the notification is simply not shown.

### 5.11 Battery saving exemption

The app has a setting, **Battery saving exemption**, that opens the Android battery settings page for this app. It is off by default and the app never requests the exemption itself. The setting screen explains in one sentence what it changes: pages keep network access while the phone is idle with the screen off.

---

## 6. JavaScript bridge design

### 6.1 Pieces

| Piece | Where | Role |
| --- | --- | --- |
| `TabBridge` | Kotlin, added with `addJavascriptInterface("ltNative")` | Native methods. Synchronous. |
| `lt-boot.js` | Asset, added with `addDocumentStartJavaScript` in all frames | Installs the shims and holds the token. |
| `BridgeTokenGate` | Kotlin, one per tab | Issues and checks the per-document token. |

### 6.2 Token issue and use

1. When `InterceptionProcessor` sees a main-frame request, it calls `tokenGate.openForNewDocument()`. The gate creates a fresh random token and marks it as unclaimed.
2. The top frame's `lt-boot.js` runs before any subframe exists and calls `ltNative.claimToken()`. The gate hands out the token and marks it claimed. Later callers get nothing.
3. Every later call passes the token. The gate rejects unknown tokens.

The top frame keeps the token in a closure. For same-origin child frames, the top script also sets a non-enumerable property on the top window that returns the token. Browser same-origin rules stop cross-origin frames from reading it, and an attempt by a cross-origin frame throws.

### 6.3 Native methods

| Method | Used by | Returns |
| --- | --- | --- |
| `claimToken()` | Top-frame boot script | Token string, once per document |
| `getCookies(token, url)` | `document.cookie` getter | Cookie header string for that URL |
| `setCookie(token, url, setCookieString)` | `document.cookie` setter | `true` if stored |
| `storageGet(token, area, origin, key)` | Storage shims | Value or null |
| `storagePut(token, area, origin, key, value)` | Storage shims | `true` |
| `storageRemove(token, area, origin, key)` | Storage shims | `true` |
| `storageKeys(token, area, origin)` | Storage shims | JSON array of keys |
| `storageClear(token, area, origin)` | Storage shims | `true` |
| `requestStart(token, id, method, url, headersJson, bodyJson)` | `fetch`, XHR, form, beacon shims | Request ID, or an error code |
| `requestCancel(token, id)` | Abort handling | `true` |

Every method checks the token first. Cookie and storage methods serve only the origin the caller names and is allowed to read. URL methods accept only `http` and `https` and refuse local and private destinations.

### 6.4 Body encoding

`bodyJson` is `{"enc": "utf8"}` or `{"enc": "base64"}`, plus `data`. The boot script reads strings, `URLSearchParams`, and text-only `FormData` directly. It reads `Blob` and `ArrayBuffer` bodies through `FileReader` as base64. Bodies over 8 MB are refused with the SRS limitation L-3 notice. File uploads are refused (L-2).

### 6.5 Response delivery

`requestStart` returns at once. OkHttp runs the call asynchronously. When it finishes, the app calls `webView.evaluateJavascript` on the main thread with `__ltRespond(id, status, headersJson, bodyBase64)`. The boot script turns that into a `Response` for `fetch`, or updates the `XMLHttpRequest` object.

If the page has navigated away, the response is dropped.

---

## 7. Key sequences

### 7.1 Launch

```mermaid
sequenceDiagram
    participant U as User
    participant VM as BrowserViewModel
    participant S as TabSessionManager
    participant T as TunnelManager
    participant W as WebViewFactory
    participant P as InterceptionProcessor
    participant X as libbox

    U->>VM: Launch(n tabs, url, lite)
    VM->>S: launch()
    S->>S: Check healthy servers, distinct exit IPs, memory
    S->>S: Shuffle servers, assign one per tab
    loop Tab k = 1..n (staggered, see 7.2)
        S->>T: start(port, server)
        T->>X: newCommandServer(json), startOrReloadService()
        S->>S: Probe exit-IP endpoint through port
        S->>S: state = CONNECTED
        S->>W: create(session)
        W->>P: (WebView loads url)
    end
    S-->>VM: LaunchResult
```

### 7.2 Stagger

Each tab waits until both of these are true before the next tab starts:

- at least 150 ms have passed since the previous tab began, and
- the previous tab has signalled `onPageStarted`, or 400 ms have passed.

The tunnel start and probe run on background threads while the WebView is created on the main thread, so the two overlap.

### 7.3 Request through a tab

```mermaid
sequenceDiagram
    participant Page as Page in WebView
    participant WV as WebView
    participant P as InterceptionProcessor
    participant F as FailClosedInterceptor
    participant O as OkHttp
    participant L as sing-box (127.0.0.1:port)
    participant R as Remote server

    Page->>WV: GET https://example.com/
    WV->>P: shouldInterceptRequest (background thread)
    P->>P: Scheme, destination, circuit, method, lite checks
    P->>F: execute(request)
    F->>F: Check tab CONNECTED and proxy is loopback SOCKS
    F->>O: Send hostname, unresolved
    O->>L: SOCKS5 CONNECT example.com:443
    L->>R: Open connection through the tab's outbound
    L->>R: TLS, HTTP request
    R-->>L: 200, response headers
    L-->>O: Stream
    O-->>P: Response
    P-->>WV: WebResourceResponse (streamed body, cleaned headers)
    WV-->>Page: Response
```

### 7.4 Re-roll one tab

```mermaid
sequenceDiagram
    participant U as User
    participant S as TabSessionManager
    participant Tab as TabSession
    participant T as TunnelManager
    participant X as libbox

    U->>S: Shuffle IP on tab k
    S->>Tab: state = INITIALIZING, requests refused
    S->>S: Pick a random healthy server not used by another tab
    S->>T: close(old handle)
    T->>X: closeService(), close()
    S->>T: start(same port, new server)
    T->>X: newCommandServer(json), startOrReloadService()
    S->>S: Probe, record new exit IP
    S->>Tab: state = CONNECTED
    S->>Tab: Reload current URL
```

Other tabs' tunnels are not touched, so their connections stay open. If any step fails, the tab goes to `FAILED_CLOSED` and shows the error page.

### 7.5 Tab switch

A tab switch changes only which WebView is drawn on top:

1. Call `bringToFront()` on the new tab's WebView.
2. Highlight the tab in the tab strip.

Nothing else happens. No WebView is paused, hidden, detached, resized, or reloaded (SRS-10). All the other WebViews stay behind the front one, at full size, and keep running.

If the new tab is hibernated, which only happens after critical memory pressure, `TabSessionManager` creates a WebView for it and loads `currentUrl`.

`pauseTimers()`, `resumeTimers()`, `onPause()`, and `onResume()` are not called anywhere.

A WebView that is covered by another view still counts as visible to WebView, so its scripts run at full speed. **[M0]** M0 confirms that `requestAnimationFrame` also keeps firing in covered WebViews. If it does not, see §16 for the fallback.

### 7.6 Switching between full-screen and grid

1. `TabStage` computes the cell size from the number of columns.
2. For each WebView, it sets the scale and position for that mode on the main thread. No view is removed or added.
3. `GridOverlay` shows or hides the cell labels.

This is a layout pass only. It takes well under the 300 ms allowed by SRS-16.

### 7.7 Panic wipe

`terminateAll()` follows the step table in SRS SEC-03. Steps 1 to 5 run first and are quick. WebView destruction is posted to the main thread and finishes later. The UI returns to the Launcher as soon as step 5 is done, and `SessionKeepAliveService` is stopped.

### 7.8 App goes to the background

```mermaid
sequenceDiagram
    participant U as User
    participant A as MainActivity
    participant S as SessionKeepAliveService
    participant W as WebViews
    participant T as Tunnels

    Note over A: Session already open, service running
    U->>A: Press Home (or screen off)
    A->>W: No pause call. WebView sees the window as hidden and slows pages itself.
    A->>T: No change. Tunnels stay open.
    S-->>U: Notification stays visible
    Note over W: Timers limited by Android and WebView. See SRS-17.
    U->>A: Return to LiteTunnel
    A->>W: Nothing to restore. Pages were never stopped by the app.
```

The app does nothing special here. That is the design: it never stops a page itself, and the service keeps the process alive.

### 7.9 Close all tabs from the notification

1. The user taps **Close all tabs** in the notification.
2. The notification action opens `MainActivity` with the extra `close_all`.
3. If the activity already exists, `onNewIntent` receives it. Otherwise the launcher activity receives it and starts `BrowserViewModel` first.
4. `TabSessionManager.terminateAll()` runs (§7.7), which also stops the service.

---

## 8. Memory design

| Item | Estimate | Basis |
| --- | --- | --- |
| App process without tabs | 60–80 MB | Compose UI, Room, OkHttp |
| sing-box runtime, 10 tunnels | 25–40 MB | Shared Go runtime plus one WireGuard session per tab |
| One tab, Lite mode | about 40 MB | Mostly the page in the renderer process |
| One tab, normal mode | about 70 MB | Images and fonts included |
| 10 tabs, Lite mode | **449 MiB measured** | 10 text-only tabs, app + renderer, stacked; `dumpsys meminfo` |

These are estimates except the last row, which M0 measured. The measured 10-tab total is 459,778 KB (449 MiB), within the PRD's 450 MiB target by 1 MiB. Graphics alone was 185,566 KB of the app PSS, so per-tab surface buffers dominate; the earlier 485–615 MB estimate was too pessimistic. Real pages with images will use more than the text-only test page.

The design has two ways to reduce memory without stopping pages, and one last resort:

1. **Tab cap.** The RAM indicator lowers the allowed tab count so that free memory stays above 15% of total RAM.
2. **Lite mode by default above 6 tabs.** Fewer images means smaller pages.
3. **Last resort, critical memory only.** Tabs that are not on screen are hibernated. This stops those pages, and the tab strip shows them as sleeping.

Pages are not paused at any other time, because that is what the user asked for (FR-16).

`MemoryWatchdog` also samples memory every 5 seconds while the app is in front, for the RAM indicator and for the AC-5 measurement log.

---

## 9. Threading

| Thread | Used for | Rules |
| --- | --- | --- |
| Main | UI, WebView creation and lifecycle, `evaluateJavascript`, bridge token bookkeeping | No network or disk work. |
| WebView intercept threads | `shouldInterceptRequest`, synchronous OkHttp | Never blocks the main thread. |
| WebView bridge thread | `TabBridge` synchronous methods | Must return quickly. Only map lookups. |
| `tunnel` executor (1 thread) | libbox start and close | Serialised so port checks are safe. |
| `probe` pool (6 threads) | Health checks and tunnel probes | Bounded. |
| `Dispatchers.IO` | Room, Keystore | |

Bridge calls for cookies and storage are synchronous from JavaScript. They only read in-memory maps, so they return in microseconds. Requests with bodies are asynchronous (§6.5).

---

## 10. UI design

One activity, three screens.

| Screen | Content | Main actions |
| --- | --- | --- |
| Launcher | Tab count slider with RAM indicator, URL field, Turbo Lite switch, button to open Pool | Launch Tabs, Open Pool |
| Browser | Tab strip, address bar, **Grid** and **Full screen** buttons, pages | Select tab, Switch to grid or full screen, Shuffle IP, Retry, Panic |
| Pool | Server list with protocol, latency, exit IP, health | Import file, Paste, Scan QR, Ping All, Delete |

### How the pages are placed on screen

All WebViews live in one Android `FrameLayout` called `TabStage`, shown through a single `AndroidView`. WebViews are owned by `TabSession`, not by the Compose tree, so recomposition never destroys them. A WebView is added to `TabStage` once, when the tab is created, and removed only when the tab is closed.

Every WebView is laid out at the full-screen content size and keeps that size for its whole life. This is what keeps pages from reflowing when the view mode changes.

**Full-screen mode.** Every WebView fills `TabStage`. The selected tab is brought to the front and covers the others.

```mermaid
flowchart LR
    subgraph Stage[TabStage]
        W3[Tab 3 WebView, on top] --> W2[Tab 2 WebView, behind]
        W2 --> W1[Tab 1 WebView, behind]
    end
```

**Grid mode.** Each WebView is scaled down and moved into its cell. Only the scale and position change. The page itself does not know.

For a cell in column `c` and row `r`:

- scale = cell width ÷ stage width
- position = (`c` × (cell width + gap), `r` × (cell height + gap))
- The scaling pivot is set to the top-left corner of the WebView, so the position is the cell's top-left corner.

The stage becomes as tall as the grid and scrolls vertically. In full-screen mode it does not scroll, because each page handles its own scrolling.

```mermaid
flowchart TB
    subgraph Stage[TabStage, scrollable]
        direction LR
        W1[Tab 1, scaled into cell 1] --- W2[Tab 2, scaled into cell 2]
        W3[Tab 3, scaled into cell 3] --- W4[Tab 4, scaled into cell 4]
    end
```

`GridOverlay` is a Compose layer above the stage. It draws the label for each cell at the same position: tab number, exit IP or state, and the state indicator. Tapping or long-pressing a label opens the tab full screen or its menu. The label takes touch input only on its own small area. Every other touch goes through to the WebView in that cell, so the page can be tapped and scrolled inside the grid.

**Fallback if M0 finds a problem with scaling:** lay each WebView out at its cell size in grid mode and at full size in full-screen mode. This uses less drawing memory and needs no touch mapping, but pages reflow on each switch.

**Fallback if animations stop in covered WebViews in full-screen mode:** lay the WebViews out in a tall, scrollable column instead of stacked, and keep the selected one scrolled into view. Each WebView is then partly on screen, which keeps it animating, at the cost of a scroll step when switching tabs.

The import sheet accepts pasted text. It recognises WireGuard `.conf` content and `socks5://`, `socks://`, and `http://` proxy links, one per line.

There is no state restore after the system kills the process. The app opens on the Launcher, because tab data is deliberately not saved.

Colours, type, spacing, and component shapes follow `DESIGN.md` at the project root.

---

## 11. Data design

```mermaid
erDiagram
    SERVER_CONFIGS ||--o{ TUNNEL : "used by"
    TUNNEL ||--|| TAB_SESSION : "belongs to"
    TAB_SESSION ||--|| COOKIE_JAR : "owns"
    TAB_SESSION ||--|| MEMORY_STORAGE : "owns"

    SERVER_CONFIGS {
        long id PK
        string label
        string protocol
        string unique_key UK
        bytes outbound_ciphertext
        string tunnel_dns
        int last_latency_ms
        string exit_ip
        boolean is_healthy
        long checked_at
        long created_at
    }
```

Only `SERVER_CONFIGS` is stored. `TUNNEL`, `TAB_SESSION`, `COOKIE_JAR`, and `MEMORY_STORAGE` exist in memory for the life of a session.

Import pipeline: raw text goes to a parser, which returns a `ParsedServer` (protocol, unique key, outbound JSON, optional tunnel DNS). `ServerRepository` encrypts the outbound JSON, skips duplicates, and inserts the row. Health check fills in latency, exit IP, and health.

---

## 12. Error handling

| Situation | Where handled | Result |
| --- | --- | --- |
| Tunnel start fails | `TunnelManager.start` | Tab `FAILED_CLOSED`, error page |
| Probe fails | `TabSessionManager` | Tab `FAILED_CLOSED`, error page |
| Request fails in a tab | `InterceptionProcessor` | Tab `FAILED_CLOSED`. Main frame gets the error page, subresources get 502 |
| Local port taken | `TunnelManager.start` | Try the next free port in the range |
| Config file invalid | Parser | Row rejected, reason shown in the import sheet |
| WebView feature missing | `WebViewFactory` | Session refused, explanation shown |
| libbox close hangs | libbox itself | Process exits (SRS L-7). Cannot be prevented. |

Errors are logged through `RedactingLogger`, which removes private keys, passwords, preshared keys, and cookie values before writing.

---

## 13. Security design summary

| Threat | Control | Where |
| --- | --- | --- |
| Request leaves without the tunnel | One proxy per client, fail-closed interceptor, no `direct` outbound | SRS-05, SRS-03 |
| DNS lookup from the device | Hostnames passed unresolved, WireGuard DNS routed through the tunnel | SRS-04 |
| WebView path that skips interception | Channels disabled at document start, body requests captured by the bridge | SRS-06, SRS-15 |
| Page reads another tab's cookies | Per-tab jar, no shared state | SRS-07 |
| Page reads another origin's cookies in the same tab | Token gate and origin check | SRS-14, §6.2 |
| Page reaches a local service on the phone | Local and private destinations refused | SRS-05 |
| Other app reaches a tunnel port | Listen on 127.0.0.1 only, no exported components | SEC-01, SEC-06 |
| Credentials read from storage or backup | Keystore encryption, backups off | SRS §6.1 |
| Secrets in logs | Redacting logger and a unit test | SEC-07 |

---

## 14. Constants

| Name | Value | Set by |
| --- | --- | --- |
| Tab ports | 10001–10020 | SRS-02 |
| Probe ports | 10201–10250 | Design |
| Maximum tabs | 20 | PRD |
| Stagger minimum and maximum | 150 ms, 400 ms | SRS-09 |
| Tunnel probe timeout | 8 s first time, 5 s after | Design |
| Health check timeout and concurrency | 5 s, 6 at once | SRS-13 |
| OkHttp connect and read timeout | 10 s, 30 s | SRS-05 |
| Bridge body limit | 8 MB | Design |
| Memory sample interval | 5 s | Design |
| Exit-IP endpoint | `https://api.ipify.org`, user setting | SRS-13 |
| Grid columns | 2 below 600 dp, 3 above. User may choose 2 to 4. | SRS-16 |
| Grid gap | 8 dp | Design |
| Maximum view-mode switch time | 300 ms | SRS-16 |

---

## 15. Testing strategy

| Level | What | Examples |
| --- | --- | --- |
| Unit | Pure Kotlin logic | Cookie matching, config generator (loopback only, no `direct`), parsers, token gate, logger redaction, Lite mode filter |
| JavaScript | `lt-boot.js` in a JVM browser test runner | Shim installation, body encoding, same-origin token sharing |
| Instrumented | On a device or emulator with WebView | Bridge round trip, interception chain, channel lockdown (AC-8), cookie isolation (AC-4), continuous background execution (AC-11), grid of live pages (AC-12) |
| Manual acceptance | SRS §9 | AC-1, AC-3, AC-5, AC-6, AC-7, AC-9, AC-10, AC-13. AC-13 must be run on a real device, because emulators do not apply the same battery rules |

`InterceptionProcessor` is written without UI dependencies so its whole decision chain is unit-tested.

---

## 16. Items the M0 spike must settle

| Item | Affects | If the result is negative |
| --- | --- | --- |
| Size of the stripped `libbox.aar` | KPI-1 | Measured: 19 MB with gVisor and the cache-file patch (14 MB without). Release APK with compressed native libraries: 19.04 MB, which meets KPI-1 and the 20 MB stretch. |
| Several libbox instances in one process | ADR-003, §5.3, §7.4 | Pass on host and device after the cache-file patch: ten started in 5–10 ms on host and 136–166 ms each on device, serving ten distinct addresses. Without the patch, only the first starts. |
| Memory per WebView | Tab cap, hibernation policy, KPI-2 | Measured: 10 text-only tabs use 459,778 KB total PSS (449 MiB), under the 450 MiB target with almost no margin. Lite mode defaults above 6 tabs. |
| First WebView creation time | Pre-warm step at app start | Measured: first WebView 255 ms, 10 WebViews 409 ms; pages load in 556–731 ms. |
| Safe Browsing network behaviour | SRS-14 | Measured: on and off produced the same single proxy `CONNECT`; no app-visible extra request. Keep it off pending a packet capture. |
| `with_wireguard` builds without `with_gvisor` | SRS-01 | Measured: it builds, but WireGuard cannot start. `with_gvisor` is required; the AAR grows from 14 MB to 19 MB. |
| 16 KB page alignment of the built library | SRS-01 | Pass: every `LOAD` segment has `Align 0x4000`; `zipalign -c -P 16` passes. |
| libbox writes the config and a cache DB to disk | SEC-03, AC-7 | Measured: the config with the private key is written before a failed start. Cache DB is disabled by the SRS-01 patch; the config path must be guarded. |
| `requestAnimationFrame` keeps firing in a WebView covered by another view | §7.5, full-screen mode | Measured: the covered page ran at 59 frames/s and 4 timer ticks/s, same as the page on top. |
| Memory and battery cost of scaled WebViews in the grid | §10, KPI-2, KPI-9 | Measured: scaled grid 450.4 MiB, cell-sized grid 397 MiB (53 MiB less, 12%). Keep the scaled layout; the fallback reflows pages for little gain. |
| Touch position inside a scaled grid cell | §10 | Measured: 10/10 cells received exactly one tap in both layouts; a real input tap hit exactly one cell. |
| How long page scripts run with the app in the background, and with the screen off | SRS-17, KPI-8 outside the app | Measured with the screen on: ~1 tick/s for 60 s, then frozen from about 90 s; animation stopped by 30 s. Screen-off was not measured (lock screen blocks adb unlock). |
| `specialUse` service starts and keeps the process alive on Android 14 and later | §5.10 | Measured on Android 16: `isForeground=true`, `types=0x40000000`, process alive behind the launcher. The notification needs `POST_NOTIFICATIONS` to be visible. |
| Battery and heat with 10 running tabs | KPI-9 | Heat measured: +2.8 °C over 15 minutes, not hot. Pass. The battery drop is measured at M2 by owner decision. |

When M0 is complete, update the estimates in §8, the stack versions in §2, and the constants in §14 with measured values.

---

## 17. Website automation agents (planned)

This section is a proposal for FR-19 and SRS-18. It is built after the first release. The user names their own website and gives a task in plain words, and every tab does that task.

### 17.1 What the two agents do

Each tab that runs a task has two agents. They take turns.

| Agent | It answers | It does |
| --- | --- | --- |
| **Planner** | "What should happen next on this page?" | Reads a short description of the page and the task. Chooses one action. |
| **Executor** | "How do I carry out that action?" | Sends the touch or key input to the WebView. Reports whether it worked. |

Only the planner talks to a language model. The executor is plain Kotlin, so it is fast, free, and works the same way every time. With 20 tabs there are 20 planners and 20 executors, and only the planners cost money.

One step:

```mermaid
sequenceDiagram
    participant R as TaskRunner
    participant P as Planner
    participant W as WebView
    participant E as Executor

    R->>W: Take page snapshot
    W-->>R: Buttons, links, inputs, labels with IDs and positions
    R->>P: Snapshot, task, history of steps so far
    P-->>R: One action, for example tap element 14
    R->>E: Do the action
    E->>W: Touch press and release at the element's position
    E-->>R: Done, or "element not found"
    R->>R: Wait for the page to settle
```

This repeats until the planner says `done`, the step limit is reached, or the user stops the agents.

### 17.2 Components

| Component | Package | Job |
| --- | --- | --- |
| `TaskRunner` | `core.agent` | One per tab. Runs the step loop. Enforces the step limit and the website scope. |
| `Planner` | `core.agent` | Sends the snapshot and the task to a language model. Reads back one action. |
| `PageSnapshot` | `core.agent` | Reads the page with `evaluateJavascript` and returns a compact list of what can be acted on. |
| `Executor` | `core.agent` | Turns one action into input events on the main thread. |

### 17.3 How the planner sees the page

The planner does not see a picture of the page. It receives a list:

```json
[
  { "id": 3,  "kind": "button", "label": "Add to cart", "visible": true },
  { "id": 7,  "kind": "link",   "label": "Contact us", "href": "/contact" },
  { "id": 12, "kind": "input",  "label": "How can we help?", "value": "" }
]
```

`PageSnapshot` collects elements from the page's own document: buttons, links, inputs, text areas, and headings. It skips hidden elements. It keeps labels to 60 characters. It limits the list to 80 elements, with visible elements first.

Elements inside frames from other websites are not collected, because page script cannot read into them. Advertisements are loaded in such frames, so they are never offered to the planner.

### 17.4 How the executor acts

| Action | Input sent to the WebView | Natural pace |
| --- | --- | --- |
| `tap` | Touch press, then release, at the element's centre | The press lasts 60 to 120 ms |
| `scroll` | A swipe: touch down, about 12 move points, touch up | 300 to 800 ms. Slows towards the end |
| `type` | One key event per character | 80 to 200 ms between characters |
| `wait` | None | As given by the planner |

The input is sent with `WebView.dispatchTouchEvent` and `dispatchKeyEvent`, so the page receives it through the same path as a person's touch. In the grid, where a WebView is scaled down, the executor converts the point through the WebView's scale first.

A phone has no mouse pointer, so there is no cursor to move. Touch input is the equivalent.

### 17.5 Keeping the agents on the named website

`TaskRunner` holds the host name of the website the user named.

- Before a `tap` on a link, it checks where the link leads. If the link leads to another website, the tap is refused and the task stops with the status "Left the website".
- After every step, it checks the address of the page. If the tab is on another website, the task stops with the same status.
- The prompt to the model names the website and tells the planner to stay on it.

This also keeps test actions away from payment pages and outside services that the site links to.

### 17.6 Control for the user

- The tab strip and the grid show a task badge on each tab: running, finished, stuck, stopped, or left the website.
- **Stop agents** in the toolbar sets a stop flag. Every `TaskRunner` checks the flag before each step.
- A touch from the user on a tab pauses that tab's task until the user taps **Resume**.
- The step limit is 40 steps per tab by default.

### 17.7 Model calls and privacy

- The user enters their own API key in settings. It is stored with Keystore encryption, the same way as server credentials.
- Planner calls use a separate OkHttp client with no proxy. They do not use a tab's tunnel.
- Each call sends the task, the snapshot, and the list of actions taken so far. Page text from the named website therefore reaches the model provider. The settings screen says so.
- A run with 10 tabs and 30 steps each makes about 300 calls.

### 17.8 Threading

| Work | Thread |
| --- | --- |
| Page snapshot | Main thread (`evaluateJavascript`), result read on a callback |
| Planner call | `Dispatchers.IO` |
| Executor input | Main thread. Input events must be sent on the main thread. |

Each tab's steps run one at a time. Tabs run independently of each other.

### 17.9 Open questions for this feature

| Question | Why it matters |
| --- | --- |
| Which language model is fast and cheap enough for 20 parallel planners? | Decides how long a task takes and what it costs |
| How does the planner recognise that a step worked? | Needed to stop a task from repeating a failed step |
| Should a task run while the app is in the background? | Android slows pages in the background (SRS-17), so steps would be slow |
