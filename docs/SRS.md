# LiteTunnel Multi-Tab Browser — Software Requirements Specification

| Field | Value |
| --- | --- |
| Document version | 3.5 |
| Supersedes | 3.4 (which superseded 3.3, 3.2, 3.1, and 3.0) |
| Date | 2026-12-06 |
| Companion documents | `docs/PRD.md` (PRD v3.5), `docs/SYSTEM_DESIGN.md` (System Design v1.4), `DESIGN.md` (visual style) |
| Baseline | Android minSdk 28, targetSdk 35, arm64-v8a, Kotlin, Jetpack Compose, OkHttp 5.x, androidx.webkit 1.9+, sing-box 1.14.x (`libbox.aar`) |

Requirement keywords: **MUST**, **SHOULD**, **MAY** have their usual meanings. Requirement IDs from v3.0 are unchanged. New IDs continue the numbering. Items marked **[M0]** must be confirmed by the technical spike before the dependent code is written.

---

## 1. System overview

LiteTunnel runs entirely in user space. It does not use VpnService. Each tab owns a tunnel, and every HTTP/HTTPS request from that tab is forwarded through that tunnel by OkHttp.

```
┌──────────────────────────────────────────────────────────────────────┐
│ Presentation (Jetpack Compose)                                       │
│   Launcher  ·  Tab strip  ·  Pool manager  ·  Error pages            │
└───────────────────────────────┬──────────────────────────────────────┘
                                │
┌───────────────────────────────▼──────────────────────────────────────┐
│ Orchestration and lifecycle                                         │
│   TabSessionManager   ·  MemoryWatchdog  ·  TunnelManager            │
└──────────────┬───────────────────────────────────────┬───────────────┘
               │                                       │
┌──────────────▼────────────────────┐  ┌───────────────▼───────────────┐
│ WebView container (one per tab)   │  │ OkHttp client (one per tab)   │
│  WebViewClient.shouldIntercept    │  │  proxy = SOCKS 127.0.0.1:port │
│  Request → OkHttp                 │  │  MemoryCookieJar              │
│  Response stream → WebView        │  │  Fail-closed interceptor      │
│  Document-start JavaScript bridge │  │  No cache, no redirects       │
└───────────────────────────────────┘  └───────────────┬───────────────┘
                                                       │ 127.0.0.1:10001 … 10020
┌──────────────────────────────────────────────────────▼───────────────┐
│ Native proxy core (libbox.aar, one sing-box instance per tab)        │
│  in-tab-N  (SOCKS5, 127.0.0.1:1000N)  →  out-tab-N  (remote server)  │
│  route.final = block-all  (no direct outbound exists)                │
└──────────────────────────────────────────────────────────────────────┘
```

Request lifecycle for one tab:

1. WebView asks the app to intercept a request (background thread).
2. The interceptor checks the tab state. If the tab is not `CONNECTED`, it returns a blocking response and makes no network call.
3. The interceptor copies method, URL, and headers into an OkHttp request. OkHttp sends the hostname, unresolved, to the local SOCKS5 port.
4. sing-box routes it through the tab's outbound. The remote server resolves the hostname.
5. The response stream is handed back to WebView without buffering the body.

---

## 2. Design decisions

| ID | Decision | Reason |
| --- | --- | --- |
| ADR-001 | Every tab request goes through OkHttp. WebView's own network stack is never allowed to connect. | WebView's network stack cannot be given a per-tab proxy. |
| ADR-002 | Hostnames are passed to the proxy unresolved. OkHttp already does this for SOCKS proxies. | Prevents DNS lookups from the device. No custom DNS resolver is needed. |
| ADR-003 | One sing-box instance per tab. Fallback in SRS-12. **[M0: pass on host and device]** | `CommandServer` has no per-outbound switch. Separate instances let one tab re-roll without touching others. M0 found and fixed a shared cache-file lock. |
| ADR-004 | Isolation scripts are injected at document start with `WebViewCompat.addDocumentStartJavaScript`. | `onPageStarted` runs after page scripts may have started. |
| ADR-005 | Native WebView storage is switched off and replaced with in-memory shims. | All WebViews in an app share one on-disk profile. |
| ADR-006 | Build `libbox.aar` for arm64 only, without optional feature tags. | Size. |
| ADR-007 | Credentials are encrypted per database field with Android Keystore. | Smaller than SQLCipher. |
| ADR-008 | Every WebView stays attached, laid out, and visible for the whole session. **[M0: confirmed]** | A hidden WebView is treated as a background page and slowed down. Pages must keep running (FR-16). M0 measured a covered page at 59 animation frames/s, the same as the page on top. |
| ADR-009 | WebViews keep one layout size and are drawn scaled into grid cells. **[M0: confirmed]** | Changing the layout size makes pages reflow. M0 measured correct touch in both layouts; cell-sized layout saved only 53 MiB (12%) and forced a reflow, so scaling stays. |
| ADR-010 | Carry one local patch to the pinned sing-box core: do not enable the cache file only because `PlatformLogWriter` is set. | Without it, only one libbox instance per process can start (SRS-01, SRS-12). It also stops state being written to disk. The patch must be rebased when the core is upgraded. |

---

## 3. Native proxy core (`com.litetunnel.core.proxy`)

### SRS-01 Minimal binary build (revised)

sing-box MUST be compiled into `libbox.aar` with gomobile bind.

v3.0 said the tags exclude unused protocols. That is only partly true. Build tags switch off optional features (QUIC, uTLS, Tailscale, Clash API). Core protocols such as Shadowsocks, VMess, VLESS, and Trojan are always compiled in.

v3.3 assumed `with_gvisor` was only needed for TUN. M0 measured that this is wrong for WireGuard. sing-box 1.14.8 removed the WireGuard outbound; WireGuard is now an `endpoint`, and its userspace device needs gVisor. Without `with_gvisor`, the endpoint fails at startup with `gVisor is not included in this build`. The system interface needs root or `VpnService`, which ADR-003 forbids. `with_gvisor` is therefore mandatory even though the app never opens a TUN device.

The build MUST:

- Pin one sing-box release. Current stable at time of writing: v1.14.8.
- Use the Go version required by that release and JDK 17.
- Keep the tags that upstream requires for the release to link (`badlinkname`, `tfogo_checklinkname0` for 1.14.x).
- Add `with_wireguard` and `with_gvisor`.
- Omit `with_quic`, `with_utls`, `with_clash_api`, `with_tailscale`, `with_naive_outbound`, `with_openvpn`, `with_openconnect`, `with_usbip`, `with_acme`, `with_dhcp`.
- Include the local cache-file patch in this section.
- Use `-trimpath` and `-ldflags "-s -w"`.
- Build `-target android/arm64` only.
- Produce 16 KB page-aligned native libraries, which Google Play requires for apps targeting Android 15. Check with the Android `check_elf_alignment.sh` script or `llvm-readelf -l` (every `LOAD` segment must have `Align 0x4000` or larger). **[M0: pass]**

Starting point, measured at M0:

```bash
gomobile bind -v \
  -target android/arm64 -androidapi 28 \
  -javapkg=io.nekohasekai -libname=box \
  -trimpath -buildvcs=false \
  -ldflags "-s -w -checklinkname=0" \
  -tags "with_wireguard,with_gvisor,badlinkname,tfogo_checklinkname0" \
  -o app/libs/libbox.aar ./experimental/libbox
```

#### Local cache-file patch (required)

sing-box enables its cache file whenever `PlatformLogWriter` is set, and libbox's `CommandServer` always sets it. Every instance then opens the same `BasePath/cache.db`. M0 measured the result: the first instance starts, and every later instance fails after about 9.5 s with `initialize cache-file: timeout`. The cache file also persists DNS and selector state to disk, which AC-7 forbids.

The build MUST change this condition in `box.go`:

```go
// before
if experimentalOptions.CacheFile != nil && experimentalOptions.CacheFile.Enabled || options.PlatformLogWriter != nil {
// after
if experimentalOptions.CacheFile != nil && experimentalOptions.CacheFile.Enabled {
```

and every generated configuration MUST contain:

```json
"experimental": { "cache_file": { "enabled": false } }
```

With the patch, M0 measured ten instances in one process: each started in 5–10 ms, all ten requests used different loopback source addresses, no `cache.db` was created, and closing all ten took 29 ms. This is a local patch to the pinned core (ADR-010); it MUST be kept as a named patch file at `spike/m0/patches/cache-file.patch` and re-applied whenever the core is rebuilt or upgraded.

M0 measured on the arm64 build:

- `libbox.aar`: **19 MB** with gVisor and the patch (14 MB without gVisor), SHA-256 `340856d4a43e30e3ba9565665ded3cd3024d5c608ee645b2d4619402005fbef9`.
- `libbox.so`: **58,081,224 bytes** (55.4 MiB) on disk, ELF `LOAD` alignment `0x4000`.
- Release APK, arm64 only, R8 on, native libraries compressed (`useLegacyPackaging = true`): **19,039,498 bytes (19.04 MB)**. The `.so` deflates to 18,460,999 bytes. This meets KPI-1 and its 20 MB stretch target. With uncompressed native libraries the same APK is 58.7 MB, so the release build MUST use compressed native libraries.
- Install footprint: Android extracts the compressed library, so the installed app uses about 58 MB for `libbox.so` in addition to the APK. KPI-1 measures the APK, not the install.

M0 measured on the host libbox build (linux/amd64, same source and tags):

- `cache.db`: absent after the patch.
- Ten instances in one process: yes, after the patch.
- WireGuard endpoint: starts when gVisor is present; fails without it.
- Device confirmation of the last three items is still pending.

The app MUST implement libbox's `PlatformInterface` (Java package `io.nekohasekai.libbox`). The implementation is a no-op: `openTun` throws `UnsupportedOperationException`, and only interface and notification methods that sing-box actually calls are implemented.

### SRS-02 Loopback listeners

Each tab's instance is created from a JSON string held in memory. libbox 1.14.8 has no `NewService` or `BoxService` class; the API is `Libbox.newCommandServer(handler, platform)` followed by `CommandServer.startOrReloadService(configContent, overrideOptions)`. The configuration is passed as a string.

`startOrReloadService` writes the full configuration, including credentials, to `<BasePath>/configuration.json` **before** it starts the instance, and it writes the file even when the start then fails. M0 measured this with a WireGuard private key: the file contained the key after a failed start. The app MUST prevent that write. The spike uses a `/dev/null` symlink for `configuration.json`, `CrashReport-<source>.log`, and `PlatformMetadata-<source>.json`; production MUST use the same guard or patch libbox so those writes do not happen. A test MUST assert that no file under the app's data directory contains a private key, before and after a failed start (SEC-03, AC-7).

`PlatformInterface.findConnectionOwner` MUST return a non-null `ConnectionOwner`. libbox 1.14.8 dereferences the result without a nil check (`experimental/libbox/service.go`); M0 returned `null` and the first SOCKS connection killed the process with `SIGSEGV`. A placeholder owner with an empty package list is enough when the app does not route by process.

Each instance MUST contain exactly one inbound:

```json
{ "type": "socks", "tag": "in-tab-3", "listen": "127.0.0.1", "listen_port": 10003 }
```

Ports are allocated from 10001 to 10020. Tab index K uses port 10000 + K. Before starting an instance the app MUST check that the port is free.

### SRS-03 Deterministic routing

The instance MUST contain the tab's outbound, one route rule, and a block outbound as the final outbound:

```json
{
  "endpoints": [
    { "type": "wireguard", "tag": "out-tab-3", "...": "parsed from the .conf" }
  ],
  "outbounds": [
    { "type": "block", "tag": "block-all" }
  ],
  "route": {
    "rules": [ { "inbound": ["in-tab-3"], "action": "route", "outbound": "out-tab-3" } ],
    "final": "block-all"
  }
}
```

WireGuard is an `endpoint` in 1.14.8, not an outbound. SOCKS5 and HTTP outbounds stay in `outbounds[]`. A route rule may target an outbound tag or an endpoint tag.

The configuration MUST NOT contain a `direct` outbound. If the route rule ever fails to match, traffic is blocked.

Outbound mapping:

| Protocol | sing-box form |
| --- | --- |
| WireGuard | `endpoint` with `type: "wireguard"`, `address`, `private_key`, `peers[]` (`address`, `port`, `public_key`, optional `pre_shared_key`, `allowed_ips`), optional `mtu`. Requires `with_gvisor`. |
| SOCKS5 | `outbound` `type: "socks"`, `version: "5"`, `server`, `server_port`, optional `username`, `password` |
| HTTP/HTTPS | `outbound` `type: "http"`, `server`, `server_port`, optional `username`, `password`, `tls.enabled` for HTTPS proxies |

For a WireGuard tab, `peers[0].allowed_ips` MUST contain `0.0.0.0/0` and `::/0`. That forces every destination through the peer; a destination outside the server's own routes fails closed instead of taking another path.

The full template is in §6.3. It MUST be validated with `sing-box check` at M0. **[M0: corrected template passes; the v3.3 template fails]**

### SRS-04 DNS resolution (revised)

v3.0 required a custom OkHttp `Dns` resolver that resolves through the tunnel. That is unnecessary and does not work: OkHttp never calls `Dns` for SOCKS routes, and it already sends the hostname to the proxy unresolved (`InetSocketAddress.createUnresolved` in `RouteSelector`).

DNS MUST be handled as follows:

| Outbound | Destination hostname is resolved | Local DNS use |
| --- | --- | --- |
| SOCKS5, HTTP/HTTPS | By the remote proxy server. | None, unless the proxy server's own address is a hostname. |
| WireGuard | Inside the tunnel, by a DNS server that is reached through the tab's outbound. | Only for the WireGuard server's own hostname, if it is not an IP address. |

For WireGuard, the configuration MUST include a DNS server with `detour` set to the tab's outbound, and a DNS rule that sends all queries from the tab's inbound to it. The resolver address comes from the `DNS =` line of the `.conf`, or from a user setting if the file has none.

The local resolver MUST be used only to resolve the address of the proxy or VPN server itself. This lookup reveals the server's hostname to the user's ISP, which is unavoidable and is not counted as a DNS leak.

### SRS-12 Tunnel lifecycle and re-roll (new)

A tunnel is one `CommandServer` instance plus its port.

- `start(tab)`: build JSON, check the port, `Libbox.newCommandServer(handler, platform)`, `CommandServer.startOrReloadService(config, override)`. Target: under 300 ms on device. M0: 5–10 ms per instance after warm-up on the host; 136–166 ms per instance on the device after a 493 ms cold start.
- `close(tab)`: `closeService()` then `close()`. MUST run on the tunnel executor, never on the main thread.
- `reRoll(tab, server)`: open the tab's circuit (SRS §7 SEC-02), close the old instance, start a new instance on the same port with the new outbound, run the tunnel probe, close the circuit. Target: under 2 s. Other tabs' instances are not touched.

`CommandServer.closeService()` has no internal timeout in 1.14.8. M0 closed ten instances in 29 ms and the process did not exit. A hung close would block the tunnel executor; the executor MUST apply its own timeout and mark that tab failed.

**Fallback if device testing shows that several instances cannot run in one process:** one instance for all tabs. Each tab gets a `selector` outbound containing every server, and the app switches the selector through the Clash API on `127.0.0.1` with a mandatory secret. This requires the `with_clash_api` tag and adds an HTTP listener on the device. If that is also rejected, re-roll restarts the single instance, which resets every tab's connections. The M0 cache-file blocker is fixed by the patch in SRS-01, and M0 confirmed ten instances on the device, so this fallback is not needed.

### SRS-13 Pool health check (new; implements FR-02)

A TCP or UDP probe MUST NOT be used to decide that a server is healthy. WireGuard endpoints do not respond to them, and they do not test proxy credentials.

For each server the app MUST:

1. Start a temporary tunnel on a port from 10201 to 10250.
2. Send one HTTPS GET to an IP-echo endpoint through that tunnel (default `https://api.ipify.org`).
3. Record round-trip time and the returned exit IP.
4. Stop the temporary tunnel.

Timeout: 5 s. At most 6 checks run at once. Results: `healthy` (response received), `dead` (timeout or error). The exit IP is stored with the server.

---

## 4. WebView container and request interception (`com.litetunnel.core.web`)

### SRS-05 GET and asset interception (revised)

Every WebView MUST use a `WebViewClient` that overrides both `shouldInterceptRequest` overloads.

Processing order for each intercepted request:

1. **Scheme check.** Only `http` and `https` requests are processed. Requests for `file:`, `content:`, and custom schemes MUST return a blocking response.
2. **Local destination check.** Requests whose host is loopback, link-local, or private address space MUST return a blocking response. This stops page content from reaching the device's own services.
3. **Circuit check.** If the tab is not `CONNECTED`, return the fail-closed page (SEC-02).
4. **Method check.** Requests with a body that did not arrive through the bridge (SRS-06) MUST return a blocking response.
5. **Lite mode check.** If Lite mode is on and the request address ends in a known image, video, audio, or font file extension, return an empty body. Images SHOULD additionally be blocked with `settings.blockNetworkImage = true`, so WebView never requests them.
6. **Forward.** Build an OkHttp request from the WebView request and execute it synchronously on the intercepting thread.
7. **Lite mode response check.** If Lite mode is on and the response `Content-Type` is `image/*`, `video/*`, `audio/*`, or `font/*`, close the response and return an empty body. The body is never downloaded.

Forwarding rules:

- The `Cookie` header from WebView MUST be removed. `MemoryCookieJar` is the only source of cookies.
- `Accept-Encoding` MUST be copied from the WebView request unchanged, so OkHttp does not add its own and decode the body itself. If OkHttp did decode the body, `Content-Encoding` and `Content-Length` MUST be removed from the returned headers.
- `followRedirects` and `followSslRedirects` MUST be off. WebView handles each redirect step, so every step is intercepted and the address bar stays correct.
- Hop-by-hop response headers (`Connection`, `Keep-Alive`, `Transfer-Encoding`, `Proxy-Authenticate`, `Proxy-*`) and `Set-Cookie` MUST be removed from the response handed to WebView.
- The response body MUST be passed as a stream. It MUST NOT be read into memory. Closing the stream cancels the OkHttp call.
- Status code, reason phrase, `Location`, `Content-Type`, `Content-Length`, `Content-Range`, `Cache-Control`, `ETag`, and `Content-Disposition` MUST be passed through unchanged.
- The OkHttp client MUST have `cache = null`. WebView MUST use `cacheMode = LOAD_NO_CACHE`.

Per-tab OkHttp client:

```kotlin
OkHttpClient.Builder()
    .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port))) // literal IP: no DNS lookup
    .cookieJar(tab.cookieJar)
    .cache(null)
    .followRedirects(false)
    .followSslRedirects(false)
    .connectTimeout(10, TimeUnit.SECONDS)
    .readTimeout(30, TimeUnit.SECONDS)
    .addInterceptor(FailClosedInterceptor(tab.state))
    .build()
```

No client MAY be built without `.proxy(...)`. No client MAY use a `ProxySelector`. A unit test MUST assert that every client built by the app has a SOCKS proxy on 127.0.0.1.

### SRS-06 Request bodies and the JavaScript bridge (revised)

Android's `shouldInterceptRequest` is called for POST requests but never provides the body. Main-frame POST navigations are not intercepted at all. WebView would send these requests itself, from the real IP address. The bridge MUST therefore capture bodies before WebView sends them.

Scope rule: **GET and HEAD requests are never shimmed.** They already work through SRS-05. The bridge only handles requests with a body.

The document-start script (ADR-004) MUST, in every frame:

- Replace `window.fetch` for requests whose method is not GET or HEAD.
- Replace `XMLHttpRequest.prototype.send` for requests whose method is not GET or HEAD. Synchronous XHR with a body MUST throw.
- Replace `navigator.sendBeacon`.
- Remove `WebSocket`, `WebTransport`, `RTCPeerConnection` (all vendor-prefixed forms), `navigator.mediaDevices`, `navigator.serviceWorker`, `indexedDB`, and `caches`. Each MUST be `undefined`.

In the top frame only, the script MUST also:

- Intercept HTML form submission: the `submit` event in the capture phase, `HTMLFormElement.prototype.submit`, and `requestSubmit`. A POST form is sent through the bridge. Its response replaces the document and the URL is updated with `history.pushState`.
- Replace `document.cookie` (getter and setter) and `window.localStorage` and `window.sessionStorage`. These call the native side synchronously and read or write the tab's in-memory store.

Bridge calls MUST go to the tab's own OkHttp client, so they use the tab's cookies and tunnel.

Known limitations, which MUST be shown to the user as an in-page notice when triggered:

| ID | Limitation |
| --- | --- |
| L-1 | POST requests from cross-origin iframes are refused, because the iframe is not trusted with the bridge. Some payment and CAPTCHA widgets fail. |
| L-2 | File upload (`<input type="file">`) is disabled in v1. |
| L-3 | Streaming request bodies are refused. |
| L-4 | Sites that need WebSocket, IndexedDB, or service workers do not work. |
| L-5 | Sites that compare JavaScript functions with their native form can detect the shims. |

### SRS-07 Cookie and storage isolation (revised)

All WebViews in one app share a single WebView profile on disk. Isolation MUST be built as follows.

Native storage MUST be switched off globally, once per process, before any WebView is created:

- `CookieManager.getInstance().setAcceptCookie(false)`
- `WebSettings.setDomStorageEnabled(false)` on every WebView
- `WebView.clearCache(true)` and `WebStorage.deleteAllData()` at session start

Each tab MUST own:

- A `MemoryCookieJar` (`ConcurrentHashMap<String, List<Cookie>>`) attached only to that tab's OkHttp client. It implements domain, path, expiry, `Secure`, and `HttpOnly` rules.
- A `MemoryStorage` (map of origin to key-value pairs) for `localStorage` and `sessionStorage`. `sessionStorage` is cleared when the tab navigates to a new top-level document.

Because native cookies are off, `document.cookie` no longer works on its own. The SRS-06 shim MUST provide it, backed by `MemoryCookieJar`. `HttpOnly` cookies MUST be hidden from the shim's getter.

Destroying a tab MUST drop all references to its jar and store. Java cannot guarantee that memory is overwritten, so erasure is best-effort.

IndexedDB, Cache Storage, and service workers MUST be disabled by the SRS-06 script. Service workers need this because their requests bypass `shouldInterceptRequest` entirely, and the `ServiceWorkerController` callback does not identify the WebView, so it cannot be routed to a tab.

After a session, the app's `app_webview` directory MUST contain no cookies, storage, cache, or service-worker data. This is checked in AC-7.

### SRS-08 WebRTC and geolocation hardening (revised)

On every WebView:

- `settings.setGeolocationEnabled(false)`. The app MUST deny every geolocation permission request.
- `settings.setAllowFileAccess(false)`, `setAllowContentAccess(false)`, `setJavaScriptCanOpenWindowsAutomatically(false)`. `setSupportMultipleWindows(false)`.
- The SRS-06 script MUST remove `RTCPeerConnection` and `navigator.mediaDevices` at document start. Setting them from `onPageStarted` is too late.

### SRS-14 Bridge security (new)

Page content is untrusted. The bridge is the only path from page code to the app.

- The bridge MUST accept only `http` and `https` URLs.
- The bridge MUST refuse local and private destinations, as in SRS-05.
- Bridge methods MUST be bound to a per-document capability token. The token is issued to the first caller after a top-level navigation begins. Because the top frame's document-start script runs before any subframe exists, only the top frame's script holds it. The token MUST be held in a closure or behind an accessor that browser same-origin rules protect. It MUST NOT be a plain global variable. Cross-origin frames MUST NOT be able to read it. Calls with a missing or wrong token MUST be refused.
- Cookies and storage MUST be served only for the caller's own origin.
- A `WebViewFeature.isFeatureSupported(DOCUMENT_START_SCRIPT)` check MUST run before a session starts. If unsupported, the app MUST refuse to start the session and explain why. Without document-start injection, SRS-06, SRS-07, and SRS-08 cannot be guaranteed.
- Safe Browsing MUST be off until M0 shows that it makes no network requests of its own. **[M0]**

### SRS-15 Non-interceptable channels (new; implements FR-12)

| Channel | Why it bypasses SRS-05 | Required handling |
| --- | --- | --- |
| WebSocket | Connects directly from WebView's network stack. | Disabled by the document-start script. Bridging over OkHttp is a P2 improvement. |
| WebRTC (STUN, TURN) | UDP sockets opened by WebView. | API removed at document start. |
| WebTransport, HTTP/3 | Uses QUIC, not intercepted. | API removed at document start. |
| Main-frame form POST | Not passed to `shouldInterceptRequest`. | Captured by the document-start script and sent through the bridge. |
| Service workers | Requests bypass `shouldInterceptRequest`. | Registration made impossible by the script. |
| Request bodies from workers and cross-origin iframes | Body unavailable. | Refused (fail closed). |

Any future code path that lets WebView load a URL without going through SRS-05 or SRS-06 is a defect.

---

## 5. Concurrency, throttling, and memory (`com.litetunnel.core.lifecycle`)

### SRS-09 Staggered tab creation (revised)

Tab creation MUST run on the main thread, one tab at a time, starting with tab 1.

- The delay between tabs MUST be at least 150 ms, and MAY extend to 400 ms if the previous tab has not reported `onPageStarted`.
- The first WebView SHOULD be created during app start, before the user taps Launch, because the first WebView creation is the slowest.
- While tabs are being created, the UI MUST stay responsive (KPI-6).

### SRS-10 Every tab stays active (rewritten in v3.2)

v3.0 froze background tabs with `pauseTimers()` per tab, and v3.1 paused them with `onPause()`. v3.2 withdraws that requirement (FR-16): pages must keep working when they are not the tab on screen.

For as long as a session is open, every WebView MUST stay attached to the window, laid out, and `VISIBLE`. This matters because WebView treats a hidden view as a background page and slows its scripts down. M0 confirmed that a page fully covered by another page keeps running at full speed: 59 animation frames/s and 4 timer ticks/s, the same as the page on top. Only the app leaving the foreground triggers throttling (SRS-17).

The app MUST NOT, on tab switch or on a change of view mode:

- call `onPause()` or `pauseTimers()` on any WebView.
- set a WebView to `INVISIBLE` or `GONE`, or detach it from the window.
- change the layout size of any WebView.
- reload, re-create, or navigate any WebView.

Switching tabs MUST only change which WebView is drawn on top.

Bringing a tab to the front MUST NOT reload it. Its scroll position, form entries, and running scripts MUST be untouched.

`pauseTimers()` MUST NOT be called anywhere in the app. When the app leaves the foreground, WebView's own behaviour applies (SRS-17).

The only permitted reason to stop a page is critical memory pressure (SRS-11).

### SRS-11 Memory pressure (revised in v3.2)

The app MUST register `ComponentCallbacks2` and act on `onTrimMemory`:

| Level | Action |
| --- | --- |
| `TRIM_MEMORY_RUNNING_MODERATE` | Close idle OkHttp connections in every tab. |
| `TRIM_MEMORY_RUNNING_LOW` | Close idle OkHttp connections. Show a memory warning in the tab strip. Pages keep running. |
| `TRIM_MEMORY_RUNNING_CRITICAL` | Hibernate tabs that are not on screen: save URL, load `about:blank`. If that is not enough, destroy their WebViews and keep URL, cookies, and storage. |

Pages are stopped only at the critical level. Below that the app does not interrupt them, because the user asked for pages to run continuously. At the critical level the alternative is the system killing the whole app, which would stop every page and lose every session.

A hibernated tab MUST show a "sleeping" indicator in the tab strip and in the grid. Selecting it MUST create a WebView if needed and reload its saved URL. Cookies and storage come from memory, so logins survive.

The RAM indicator (FR-03) MUST use `ActivityManager.MemoryInfo` and `Debug.MemoryInfo`. It MUST assume at least 45 MiB per tab in Lite mode and 70 MiB in normal mode until M2 supplies more values. It MUST cap the tab count so that free memory stays above 15% of total RAM.

M0 measured 10 text-only tabs at 459,778 KB total PSS (app 327,369 KB + renderer 132,409 KB), which is 449 MiB. Graphics was 185,566 KB of the app PSS. The total passes the 450 MiB KPI-2 target with almost no margin, so Lite mode MUST default on above 6 tabs and the tab cap must leave headroom on 4 GB devices (PRD R-2).

### SRS-16 Grid of live pages (new in v3.2; implements FR-17)

The Browser screen MUST have two modes: **full-screen**, which shows one tab, and **grid**, which shows every open tab.

In grid mode:

- Every open tab MUST be shown as its real WebView. It MUST NOT be a picture or a snapshot.
- Each page MUST keep running and MUST accept touch input inside its cell.
- The default number of columns MUST be 2 on screens narrower than 600 dp and 3 on wider screens. The user MAY choose 2 to 4 columns.
- The grid MUST scroll vertically when the pages do not fit.
- Every cell MUST show the tab number, the exit IP or the connection state, and a state indicator. This label is the cell's header.
- Touches on the page area of a cell MUST go to the page, so the page can be scrolled and tapped inside its cell.
- Tapping a cell's label MUST switch to full-screen view on that tab.
- A long-press on a cell's label MUST offer Shuffle IP, Reload, and Close.

Switching between full-screen and grid mode MUST NOT reload, re-create, or navigate any WebView, and MUST NOT change its layout size. The pages keep their scroll position and form entries. The switch MUST complete within 300 ms.

To keep the layout size constant, the design draws each WebView at full-screen size and scales the drawing into its cell. **[M0]** M0 measured touch in both layouts: 10/10 cells received exactly one tap in scaled and cell-sized grids, and a real `adb shell input tap` hit exactly one scaled cell. Memory was 450.4 MiB for the scaled grid and 397 MiB for the cell-sized grid, so the fallback saves only 53 MiB (12%) and makes pages reflow. Keep the scaled layout; the fallback is not worth losing FR-17's constant layout.

### SRS-17 Running while the app is in the background (new in v3.2; implements FR-18)

The user has confirmed that a permanent notification is acceptable, so keeping the app alive is a P0 requirement. This requirement still has a hard limit: Android and WebView decide what a page may do while the app is not on screen, and the app cannot override that.

**Keeping the app alive**

- While a session is open, the app MUST run a foreground service. It MUST start when the first tab is created and stop when the last tab is closed.
- The service MUST show a permanent notification with the text "LiteTunnel is running, N tabs open" and a **Close all tabs** action. The action MUST call `TabSessionManager.terminateAll()`.
- The notification channel MUST have low importance, so it makes no sound.
- On Android 13 and later the app MUST request the notification permission when the user first launches tabs.
- On Android 14 and later the service MUST declare the `specialUse` type. Android describes this type as covering "valid foreground service use cases that aren't covered by the other foreground service types". The service MUST include the required `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` property with a short explanation. The `dataSync` type MUST NOT be used, because it is for transfer jobs and Android 15 limits it to 6 hours in 24.
- If the user distributes through Google Play, the service type MUST be declared in Play Console. This is outside the app.

**What pages do in the background**

- While LiteTunnel is on screen, every tab MUST run as specified in SRS-10.
- When the user switches to another app or turns the screen off, the app MUST NOT pause or stop any WebView itself. Tunnels MUST stay open.
- WebView treats a page as hidden when the app is not on screen. **[M0 measured on WebView 158, Android 16]** With the screen on and the app behind the launcher, a 250 ms `setInterval` fell to about 1 tick/s for the first 60 s, then stopped completely at about 90 s; `requestAnimationFrame` stopped by 30 s. The counters did not move again through 7.5 minutes. The process and the `specialUse` service stayed alive. Screen-off behaviour was not measured because the reference phone needs its lock screen; expect the same freeze or stronger. The app MUST describe this as "pages pause in the background", not "pages keep running".
- Android may cut network access while the device is idle with the screen off. The app MUST offer a **Battery saving exemption** setting that opens the Android battery settings for this app. The app MUST NOT request the exemption automatically.
- The first time the user leaves the app with tabs open, the app SHOULD explain in one sentence that pages pause in the background and resume when the user returns.
- When the user returns, every tab MUST continue without being reloaded.

The app MUST document the background limit honestly. It MUST NOT promise full-speed background execution.

### SRS-18 Website automation agents (planned; implements FR-19)

This requirement is built after the first release. It lets the user test their own website from many locations and sessions. The user gives a website address and a task in plain words.

**Agents.** Every tab that runs a task MUST have two agents:

| Agent | Job | Runs |
| --- | --- | --- |
| Planner | Looks at the page and decides the next action | Calls a language model |
| Executor | Carries out one action on the page | On the device. No model call. |

Only the planner calls a language model. With 20 tabs this means 20 planners, not 40 model callers.

**Actions.** The executor MUST support these actions and no others:

| Action | What the executor does |
| --- | --- |
| `scroll` | Sends a touch swipe of a given distance and duration to the WebView |
| `tap` | Sends a touch press and release at a point on the page |
| `type` | Sends keystrokes one character at a time to the focused input |
| `wait` | Does nothing for a given time |
| `done` | Ends the task |

The actions are sent as real touch and key input, so the page handles them the way it handles a person's input. Scroll and typing use a natural pace, so that the site's scroll handlers, lazy loading, and form validation are exercised the way they are for a visitor.

**Looking at the page.** Before each step the app MUST take a snapshot of the page: the visible buttons, links, inputs, and short text labels, each with a short ID and its position. Only the named website's own content is included. Content inside frames from other sites is not included, so the agents cannot act on it.

**Scope.** The agents MUST act only on pages of the website the user named:

- The executor MUST refuse to tap a link that leads to another website.
- If a tab lands on another website, the task MUST stop and the tab MUST show "Left the website".
- Third-party advertising and third-party frames MUST NOT be included in the snapshot.

**Control for the user.**

- Every tab MUST show its task status: not started, running, finished, stuck, stopped, or left the website.
- A **Stop agents** button MUST stop all tasks immediately.
- When the user touches a tab that is running a task, the task MUST pause for that tab.
- Every task MUST stop after a step limit. Default: 40 steps per tab.

**Model calls.** The planner's calls MUST use the user's own API key, stored with Keystore encryption. By default the calls MUST go out without a tab tunnel, so that the model provider sees the device's own connection. The app MUST tell the user that page text from the named website is sent to the model provider.

---

## 6. Data schemas

### 6.1 Persistent storage (Room, field-level encryption)

```kotlin
enum class Protocol { WIREGUARD, SOCKS5, HTTP }

@Entity(
    tableName = "server_configs",
    indices = [Index(value = ["uniqueKey"], unique = true)]
)
data class ServerConfigEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val label: String,
    val protocol: Protocol,
    val uniqueKey: String,             // SHA-256 of protocol, host, port, and identity. Used for dedupe.
    val outboundCiphertext: ByteArray, // sing-box outbound JSON, AES-GCM, key in Android Keystore
    val tunnelDns: String?,            // resolver reached through the tunnel (WireGuard only)
    val lastLatencyMs: Int = -1,
    val exitIp: String? = null,
    val isHealthy: Boolean = false,
    val checkedAt: Long = 0,
    val createdAt: Long = System.currentTimeMillis()
)
```

- `outboundCiphertext` MUST be encrypted with AES-GCM using a key generated in Android Keystore. The key never leaves the Keystore. SQLCipher MUST NOT be used.
- The database MUST be excluded from Android backup and auto-backup (`android:allowBackup="false"` and data extraction rules).
- `uniqueKey` MUST NOT contain the password or private key. It MUST be a hash of a normalised string that includes a hash of the credential.

### 6.2 Runtime session model (in memory only)

```kotlin
enum class ConnectionState { INITIALIZING, CONNECTED, FAILED_CLOSED }

class TunnelHandle(
    val port: Int,                  // 10001 … 10020
    val serverId: Long,
    val server: CommandServer       // io.nekohasekai.libbox.CommandServer
)

class TabSession(
    val tabIndex: Int,              // 1 … 20
    val port: Int,                  // 10001 … 10020
    val liteMode: Boolean,
    val cookieJar: MemoryCookieJar,
    val storage: MemoryStorage,
    val okHttpClient: OkHttpClient,
    var tunnel: TunnelHandle?,
    var serverId: Long?,
    var currentUrl: String,
    var exitIp: String? = null,
    val tokenGate: BridgeTokenGate,
    @Volatile var connectionState: ConnectionState = ConnectionState.INITIALIZING,
    @Volatile var hibernated: Boolean = false
)
```

The full class, including the WebView reference, is in System Design §5.2.

`TabSession` holds the server ID, not the decrypted `ServerConfigEntity`. Decrypted outbound JSON MUST be used to build the tunnel configuration and then dropped.

### 6.3 sing-box configuration template (WireGuard tab)

```json
{
  "log": { "level": "warn" },
  "experimental": { "cache_file": { "enabled": false } },
  "dns": {
    "servers": [
      { "type": "udp", "tag": "dns-tunnel", "server": "<DNS from .conf>", "detour": "out-tab-3" },
      { "type": "local", "tag": "dns-local" }
    ],
    "rules": [
      { "inbound": ["in-tab-3"], "action": "route", "server": "dns-tunnel" }
    ]
  },
  "inbounds": [
    { "type": "socks", "tag": "in-tab-3", "listen": "127.0.0.1", "listen_port": 10003 }
  ],
  "endpoints": [
    { "type": "wireguard", "tag": "out-tab-3",
      "address": ["<Address>/32"], "private_key": "<PrivateKey>",
      "peers": [
        { "address": "<endpoint IP or host>", "port": 51820,
          "public_key": "<PublicKey>", "pre_shared_key": "<PresharedKey>",
          "allowed_ips": ["0.0.0.0/0", "::/0"] }
      ],
      "mtu": 1280 }
  ],
  "outbounds": [
    { "type": "block", "tag": "block-all" }
  ],
  "route": {
    "rules": [
      { "inbound": ["in-tab-3"], "action": "route", "outbound": "out-tab-3" }
    ],
    "final": "block-all"
  }
}
```

`dns-local` exists only so the WireGuard server's hostname can be resolved when the peer address is not an IP address. It MUST NOT be the resolver for destination hostnames. For SOCKS5 and HTTP outbounds, the `dns` section is omitted: the destination hostname travels unresolved to the remote proxy.

The template uses the sing-box 1.14.8 schema: WireGuard is an `endpoint`, not an outbound, and `peers` carries the server address and keys. The v3.3 template used the removed outbound form and failed `sing-box check` with `unknown field "server"`. The corrected template passes `sing-box check` and starts on the host libbox build with `with_gvisor`; the arm64 device check is still pending. **[M0: host pass]**

---

## 7. Security and error handling

### SEC-01 Loopback-only listeners (unchanged)

Every local port MUST bind to `127.0.0.1`. `0.0.0.0`, `::`, and empty listen addresses MUST be rejected by the configuration generator. A unit test MUST scan every generated configuration for this.

### SEC-02 Fail-closed error handling (revised)

- `SocketTimeoutException`, `ConnectException`, `IOException` from the proxy, or SOCKS authentication failure in a tab's client MUST set that tab to `FAILED_CLOSED`.
- A `FAILED_CLOSED` tab MUST refuse every later request without any network call. This lasts until the user taps Retry or Re-roll.
- A failed request MUST return a local error page (`ERR_TUNNEL_CONNECTION_FAILED`) with **Retry** and **Re-roll IP** buttons. The page MUST be an in-memory resource. It MUST NOT be loaded from the network.
- No code path MAY create a direct connection for a tab. No retry MAY bypass the proxy.
- DNS errors for the proxy's own address MUST be treated the same way.

### SEC-03 Teardown (revised)

`TabSessionManager.terminateAll()` MUST run these steps in order:

| Step | Action | Budget |
| --- | --- | --- |
| 1 | Set every tab to `FAILED_CLOSED`. | Immediate |
| 2 | `stopLoading()` and `removeJavascriptInterface()` on every WebView. | 100 ms |
| 3 | Clear every `MemoryCookieJar` and `MemoryStorage`. | 100 ms |
| 4 | Close every tunnel (`CommandServer.closeService()` then `close()`). | 300 ms |
| 5 | `connectionPool.evictAll()` and shut down the OkHttp dispatcher executors. | With step 4 |
| 6 | `webView.destroy()` on the main thread. | 2 s |
| 7 | `CookieManager.removeAllCookies`, `WebStorage.deleteAllData`, `WebView.clearCache(true)`. | With step 6 |

Steps 1 to 5 complete the 500 ms "network and cookies dead" requirement. Steps 6 and 7 complete the 2 s "WebViews destroyed" requirement.

### SEC-04 Bridge security

See SRS-14.

### SEC-05 Cleartext traffic

The network security configuration MUST allow cleartext traffic, because plain HTTP sites must load through tunnels. The app's own clients only ever connect to `127.0.0.1`.

### SEC-06 Component exposure

No activity, service, receiver, or provider other than the launcher activity MAY be exported.

### SEC-07 Secrets in logs

Private keys, passwords, preshared keys, full outbound JSON, and cookie values MUST NOT appear in logs, crash reports, or error messages. The logger MUST redact them, and a unit test MUST check the redaction.

### Error taxonomy

| Code | Trigger | Shown to user |
| --- | --- | --- |
| `ERR_TUNNEL_CONNECTION_FAILED` | Timeout or connection failure through the tunnel | Error page with Retry and Re-roll IP |
| `ERR_TUNNEL_DNS_FAILED` | The proxy server's address could not be resolved | Error page with Retry |
| `ERR_BLOCKED_LITE_MODE` | Resource type blocked by Lite mode | None. Empty response. |
| `ERR_BLOCKED_CHANNEL` | Request used a disabled channel (SRS-15) | In-page notice naming the channel |
| `ERR_BLOCKED_BODY` | Body could not be forwarded (SRS-06) | In-page notice pointing at L-1 to L-3 |
| `ERR_PORT_UNAVAILABLE` | Local port already in use | Retry on next free port |

---

## 8. Threading model

| Work | Thread |
| --- | --- |
| WebView creation, lifecycle, JavaScript injection calls | Main |
| `shouldInterceptRequest` and OkHttp execution | WebView's intercept threads. Never the main thread. |
| `CommandServer` start and close | Single-thread "tunnel" executor |
| Health checks | Bounded pool of 6 |
| Room and Keystore operations | `Dispatchers.IO` |

Bridge methods called synchronously from JavaScript run on WebView's bridge thread. They MUST NOT block on the main thread.

---

## 9. Verification plan

| ID | Acceptance test | Procedure | Pass criteria |
| --- | --- | --- | --- |
| AC-1 | Multi-IP | Launch 10 tabs on `https://api.ipify.org` with 10 servers that have different exit IPs. | 10 different addresses, each matching its assigned server's recorded exit IP. |
| AC-2 | Health check | Import a pool with live servers, servers with wrong credentials, and two servers sharing an exit IP. Run Ping All. | Wrong-credential servers marked dead. Shared exit IP flagged. |
| AC-3 | Kill switch | Load a page in tab 3. Block its remote server. Reload. | `ERR_TUNNEL_CONNECTION_FAILED` page. A packet capture on the Wi‑Fi access point shows no connection from the phone to the test site's address. |
| AC-4 | Cookie isolation | Log in to account A in tab 1 and account B in tab 2 on the same site. Reload both. | Each tab stays on its own account. `document.cookie` in each tab shows only that account's session. |
| AC-5 | Memory stress | 10 tabs in Lite mode on the reference device for 15 minutes. | Peak PSS (app plus renderer processes) below the KPI-2 target. No crash or ANR. |
| AC-6 | Memory pressure | Open 10 tabs. Run `adb shell am send-trim-memory <package> RUNNING_LOW`. Then run it with `RUNNING_CRITICAL`. Select each tab. | After `RUNNING_LOW`, no page was stopped. After `RUNNING_CRITICAL`, no crash. Each stopped tab reloads its URL when selected. Logins from AC-4 survive. |
| AC-7 | Nothing on disk | Browse, log in, and browse some more. Close the app. Inspect `app_webview/` and the app's databases. | No cookies, local storage, cache entries, or service-worker files. Server table contains only ciphertext. |
| AC-8 | Channel lockdown | In a tab, call `new WebSocket(...)`, `new RTCPeerConnection()`, submit a POST form, and call `navigator.sendBeacon(...)` against a test server. | WebSocket and WebRTC throw. Form POST and beacon arrive at the test server from the tunnel's exit IP, never from the real IP. |
| AC-9 | Panic wipe | With 10 active tabs, tap Panic. Record timings with `dumpsys meminfo` and logs. | Steps 1–5 of SEC-03 within 500 ms. All WebViews destroyed within 2 s. |
| AC-10 | DNS leak | Browse in each tab while a DNS-logging resolver is the access point's only DNS server. | Zero queries from the phone for any visited hostname. Only proxy server hostnames may appear. |
| AC-11 | Continuous background execution | Load a test page that counts `setInterval` ticks every 250 ms in tab 1 and tab 2. Keep tab 1 on screen for 2 minutes. Then read both counters. | The two counts differ by less than 5%. Neither page was reloaded. |
| AC-12 | Grid of live pages | Open 6 tabs with a test page that animates and shows a counter. Switch to the grid. Tap and scroll inside a cell. Switch back to full screen on another tab. | Every cell shows its page moving and counting. The touch works inside the cell. No page was reloaded: counters did not reset, and scroll position and form text are unchanged. The mode switch took under 300 ms. |
| AC-13 | Running in the background | Open 4 tabs with a page that counts timer ticks. Press Home. Wait 10 minutes with the screen on. Return to the app. Repeat once with the screen off. | The app was not killed. The notification was shown when the notification permission was granted. No page was reloaded. The measured tick rate in each period is recorded in the M0 notes: about 1 tick/s for 60 s, then 0 from about 90 s. Tapping **Close all tabs** in the notification ends the session. |
| AC-14 | Automation agents (planned) | Enter the address of a test website and the task "add the first item to the cart, open Contact us, type Hello in the help box". Launch 4 tabs. | In every tab the task finishes. The cart has one item, the contact page is open, and the help box contains "Hello". When a task reaches a link to another website, the tab shows "Left the website". **Stop agents** ends every task within 1 s. |

AC-3, AC-8, and AC-10 MUST be run together on every release build. The packet capture is the definitive leak test, because it catches paths that in-page leak tests cannot see.

---

## 10. Dependencies and build

| Component | Choice | Note |
| --- | --- | --- |
| Language | Kotlin 2.x | |
| UI | Jetpack Compose (current stable BOM) | Edge-to-edge is enforced on Android 15+. |
| WebView helpers | androidx.webkit 1.9.0 or later | `DOCUMENT_START_SCRIPT` needs 1.9.0. |
| HTTP | OkHttp 5.x | Latest stable at implementation time. |
| Database | Room | No SQLCipher. |
| QR decode | ZXing core, or equivalent under 1 MB | Camera permission requested only when the user opens the scanner. |
| Native core | `libbox.aar` built as in SRS-01 | Stored in `app/libs/`. |

WebView features MUST be checked with `WebViewFeature.isFeatureSupported`. On older Android versions the WebView provider stops receiving updates, so feature support cannot be assumed from the OS version.

---

## 11. Known limitations

See SRS-06 for L-1 to L-5. Additional:

| ID | Limitation |
| --- | --- |
| L-6 | Java cannot guarantee that cleared secrets are overwritten in memory. Erasure is best-effort. |
| L-7 | `CommandServer.closeService()` has no internal timeout. A hung close blocks the tunnel executor; the app applies its own timeout. It did not exit the process in M0. |
| L-8 | The proxy server's hostname is resolved by the local network when the server address is a domain. |

---

## Appendix A. Research findings behind v3.1 to v3.5

| Finding | Source | Effect |
| --- | --- | --- |
| `WebView.pauseTimers()` pauses "all layout, parsing, and JavaScript timers for all WebViews". | Android `WebView` reference | SRS-10 rewritten in v3.1, then replaced in v3.2. |
| Reports that WebView stops running page scripts after about 5 minutes with the app in the background. | Stack Overflow question 76497087 | SRS-17. M0 measured a freeze at about 90 s, earlier than the report. |
| A foreground service on Android 14 and later must declare a type, and the type must be declared in Play Console. `specialUse` covers valid use cases that no other type covers and has no runtime prerequisites. `dataSync` is for transfer operations. | Android "Foreground service types" documentation | SRS-17 uses `specialUse`. M0 confirmed it on Android 16. |
| Chromium limits a hidden page to one timer wake-up per second, and may reduce it further. | Chromium source comments in `third_party/blink/common/features.cc`; Chromium blink-dev announcement | SRS-17. M0 measured ~1 tick/s for 60 s, then 0 from 90 s, and animation frames stopping by 30 s. |
| OkHttp builds an unresolved address for SOCKS routes, so the proxy resolves the hostname. Custom `Dns` is not consulted. | OkHttp `RouteSelector.kt`; AOSP OkHttp patch "Don't resolve DNS addresses when connecting through a SOCKS proxy" | SRS-04 rewritten. |
| `shouldInterceptRequest` provides no POST body; POST navigations are not intercepted. | Android issue tracker 36918490; Chromium issue 40951670 | SRS-06 and SRS-15. |
| Service-worker requests bypass `WebViewClient.shouldInterceptRequest`. | Android `ServiceWorkerController` reference; Stack Overflow reports | SRS-07 and SRS-15. |
| `WebViewCompat.addDocumentStartJavaScript` runs before page scripts, in frames matching origin rules (androidx.webkit 1.9.0). | Android `WebViewCompat` reference | ADR-004. |
| `WebViewCompat.addWebMessageListener` reports the caller's origin and frame. | Android `WebViewCompat` reference | SRS-14. |
| `libbox.NewCommandServer(handler, platform)` creates a per-tab instance. `startOrReloadService(config string, override)` starts it from a string, `closeService()` stops it, `close()` releases the server. The full config is written to `BasePath/configuration.json` first, even if the start fails. | sing-box `experimental/libbox/command_server.go`, `log.go`; M0 harness | SRS-01, SRS-02, SRS-12. |
| sing-box enables `cache.db` whenever `PlatformLogWriter` is set; libbox always sets it. A second instance in the same process waits ~9.5 s for the bbolt lock and then fails with `initialize cache-file: timeout`. | M0 host harness against libbox 1.14.8 | SRS-01 cache-file patch; ADR-003. |
| WireGuard is an `endpoint` in 1.14.8, not an outbound, and needs `with_gvisor`. Without gVisor the endpoint fails with `gVisor is not included in this build`. | sing-box `option/wireguard.go`, `docs/configuration/endpoint/wireguard.md`; `sing-box check` | SRS-01, SRS-03, §6.3. |
| OkHttp 5.5.1 requires compileSdk 37 and 5.4.0 requires 36. With the fixed compileSdk 35, the newest usable release is 5.3.2. | Maven `aar-metadata.properties` for okhttp-android | §10 dependency pin. |
| Selector outbounds "can only be controlled through the Clash API". | sing-box Selector documentation | SRS-12 fallback. |
| Upstream `libbox` builds use tags `with_gvisor`, `with_quic`, `with_wireguard`, `with_utls`, `with_clash_api`, `with_tailscale`, and others. v3.3 said `with_gvisor` is required only for TUN stacks; M0 showed WireGuard endpoints need it too. | sing-box `cmd/internal/build_libbox/main.go`; "Build from source" documentation; M0 check | SRS-01. |
| Official `SFA-1.14.8-arm64-v8a.apk` is 37.1 MB. Community `libbox.aar` builds with all targets are 85–97 MB. | sing-box GitHub releases; `singbox-android/libbox` and `pub.dev` package notes | KPI-1 revised. |
| sing-box DNS rules can match on `inbound`; DNS servers accept `detour`; 1.12+ uses `type`-based servers and `action`-based rules. | sing-box DNS, DNS rule, DNS server, and listen documentation | §6.3 template. |
| Google Play requires 16 KB page-size support for new apps and updates targeting Android 15+. | Android Developers Blog, May 2025 | SRS-01. |
| sing-box 1.14.8 is the current stable release (published 2026-12-06). | sing-box GitHub releases | SRS-01 baseline. |
| `PlatformInterface.findConnectionOwner` is dereferenced without a nil check. Returning `null` crashed the process on the first SOCKS connection. | M0 device crash, `experimental/libbox/service.go` | SRS-02 platform contract. |
| 10 text-only WebViews on Android 16 used 459,778 KB total PSS (449 MiB), with 185,566 KB of Graphics. | M0 device run, `dumpsys meminfo` | KPI-2; SRS-11; PRD R-2. |
| A covered WebView keeps full-speed timers and animation. A backgrounded app's pages freeze at about 90 s. | M0 device run | ADR-008; SRS-10; SRS-17. |
| Safe Browsing on and off produced the same single proxy `CONNECT` for the test page; no app-visible extra request. | M0 device run, logging proxy | SRS-14; keep Safe Browsing off. |
