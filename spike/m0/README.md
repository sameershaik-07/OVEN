# M0 spike — run book

Throwaway app that answers the twelve questions in `currentversion.md` §3.2.
Not production code. See `AGENTS.md` §3.

## What is in here

| Path | Purpose |
| --- | --- |
| `app/src/main/java/com/litetunnel/spike/` | The spike app (plain Java + Views) |
| `host/http_server.py` | `/ip`, `/test.html`, `/health` |
| `host/socks_proxy.py` | Ten SOCKS5 stand-ins, each with a different source address |
| `host/proxy_logger.py` | Logging HTTP proxy for the Safe Browsing question |
| `host/run.sh` | Starts all three host servers |
| `host/device.sh` | `adb reverse`, install, clear old results |
| `host/battery.sh` | Battery and thermal snapshot before/after the 15-minute run |
| `host/summarize.py` | Prints a JSONL result file as a table |
| `host/libboxcheck/` | Host harness that runs the real libbox core on linux/amd64 |
| `patches/cache-file.patch` | Required core patch; see SRS-01 |
| `app/libs/libbox.aar` | Built core, not committed (see SRS-01) |

The host SOCKS proxies are a functional stand-in. Each one connects from
`127.0.0.2` … `127.0.0.11`, so the test server sees ten distinct client
addresses. They are not remote exit IPs; a real multi-server test still needs
about ten real proxy or WireGuard servers.

## Build

```bash
export JAVA_HOME="$HOME/tools/jdk17"
export ANDROID_HOME="$HOME/tools/android-sdk"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"

cd spike/m0
./gradlew :app:assembleDebug        # or the cached gradle binary, see below
```

If `./gradlew` is missing, the wrapper task failed against
`services.gradle.org`; use the cached distribution directly:

```bash
GRADLE_BIN=$(find ~/.gradle/wrapper/dists/gradle-8.14.6-bin -type f -path '*/bin/gradle' | head -1)
"$GRADLE_BIN" :app:assembleDebug
```

The APK is `app/build/outputs/apk/debug/app-debug.apk`.

## Device setup

```bash
spike/m0/host/run.sh          # terminal 1
spike/m0/host/device.sh       # terminal 2, phone on USB
adb shell am start -n com.litetunnel.spike/.MainActivity
```

Keep terminal 1 open: it prints every proxy connection and every request the
WebView proxy sees.

## Test order and what to read

| Step | Button / intent | Question | What success looks like |
| --- | --- | --- | --- |
| 1 | `Config` | 2, 5 | `config.socks ok`, `config.wireguard ok`, `config.no_direct ok`, `config.loopback ok` |
| 2 | `Tunnels` | 4 | Ten `tunnel.N.ready_ms`, ten `tunnel.N.http 200`, ten different `client` values |
| 3 | `WebViews` | 6 | `pss.baseline` then `webview.create.*`, `pss_kb` at 3/10/30 s |
| 4 | `Covered` | 7 | `covered.15s.N.ticks` keeps increasing for the covered tab |
| 5 | `Grid`, then `Touch` | 8, 9 | `touch.N.result` shows `taps:1` only for cell N, with `lastTap` near the cell centre |
| 6 | `GridCells`, then `Touch` | 8 | Same touch result; compare `pss_kb` with step 5 |
| 7 | `Background` | 10 | Press Home. `background.<epoch>.N.ticks` keeps rising. Record the last timestamp before it stops, screen on and screen off |
| 8 | `Service` | 11 | Permanent notification; `dumpsys activity services com.litetunnel.spike` shows `isForeground=true` and type `specialUse` |
| 9 | `SB on`, then `SB off` | 12 | The proxy logger shows extra requests when Safe Browsing is on |
| 10 | `Tunnels` + `WebViews`, wait 15 min | KPI-9 | `adb shell dumpsys battery`, `adb shell dumpsys thermalservice` before and after |

For the grid memory comparison, run `Grid` and `GridCells` from a fresh launch
so the baseline is the same.

## Pull results

The app appends JSON lines to its internal `files/m0-results.jsonl`.

```bash
adb exec-out run-as com.litetunnel.spike cat files/m0-results.jsonl \
  > spike/m0/results/device.jsonl
```

`host/device.sh` deletes the old file before each run.

## Notes and findings so far

- The cache-file patch is required. libbox always sets `PlatformLogWriter`, which
  makes sing-box open `BasePath/cache.db`. Only the first instance in a process
  starts; later ones fail after ~9.5 s with `initialize cache-file: timeout`.
  Apply `patches/cache-file.patch` before building.
- `libbox.aar` is 19 MB with gVisor and the patch (14 MB without gVisor); the
  arm64 `libbox.so` is 58,081,224 bytes on disk. Whether KPI-1 is met depends on
  native-library packaging: measured release sizes are in `currentversion.md` §6.
- The ELF `LOAD` segments are aligned to `0x4000` (16 KB).
- WireGuard is an `endpoint` in 1.14.8, not an outbound, and needs `with_gvisor`.
  Without gVisor it fails with `gVisor is not included in this build`.
- libbox 1.14.8 has no `BoxService` Java class. `CommandServer` is the per-tunnel
  service API: `newCommandServer`, `startOrReloadService`, `closeService`.
- `startOrReloadService` writes the full config to
  `BasePath/configuration.json` before starting, even if the start fails. The
  spike redirects that path, plus the crash log and platform metadata paths, to
  `/dev/null`. The production app needs the same guard or an upstream change.
- OkHttp 5.5.1 requires compileSdk 37; 5.4.0 requires 36. With compileSdk 35,
  pin OkHttp 5.3.2.

## Host harness (no phone required)

`host/libboxcheck` compiles against a sing-box v1.14.8 checkout and answers
questions 4 and 5, the fail-closed check, and the config-write check:

```bash
cd ~/src/sing-box-1.14.8          # patched checkout, see SRS-01
rm -rf m0check && cp -r "$REPO/spike/m0/host/libboxcheck" m0check
go run -tags "with_wireguard,with_gvisor,badlinkname,tfogo_checklinkname0" \
  -ldflags "-checklinkname=0" ./m0check
```

The harness starts the ten host SOCKS stand-ins from `run.sh`, so start that
first. It prints JSON lines with the same shape as the app.
