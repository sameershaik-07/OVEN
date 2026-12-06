#!/usr/bin/env bash
# Start the M0 host rig: HTTP test server + ten SOCKS5 stand-in proxies.
set -euo pipefail

cd "$(dirname "$0")"

HTTP_PORT="${HTTP_PORT:-8080}"
PROXY_LOGGER_PORT="${PROXY_LOGGER_PORT:-8888}"
FIRST_PROXY_PORT="${FIRST_PROXY_PORT:-11001}"
COUNT="${COUNT:-10}"

pids=()
cleanup() {
  for pid in "${pids[@]:-}"; do
    kill "$pid" 2>/dev/null || true
  done
}
trap cleanup EXIT INT TERM

python3 http_server.py --port "$HTTP_PORT" &
pids+=($!)

python3 proxy_logger.py --port "$PROXY_LOGGER_PORT" &
pids+=($!)

python3 socks_proxy.py --first-port "$FIRST_PROXY_PORT" --count "$COUNT" &
pids+=($!)

cat <<EOF
host rig running
  HTTP test server    0.0.0.0:$HTTP_PORT
  proxy logger        127.0.0.1:$PROXY_LOGGER_PORT   (WebView Safe Browsing test)
  SOCKS5 stand-ins    127.0.0.1:$FIRST_PROXY_PORT..$((FIRST_PROXY_PORT + COUNT - 1))
                      source addresses 127.0.0.2..127.0.0.$((COUNT + 1))

device setup (USB, debugging enabled):
  adb reverse tcp:$HTTP_PORT tcp:$HTTP_PORT
  adb reverse tcp:$PROXY_LOGGER_PORT tcp:$PROXY_LOGGER_PORT
  for i in \$(seq 1 $COUNT); do adb reverse tcp:\$((11000 + i)) tcp:\$((11000 + i)); done

Open http://127.0.0.1:$HTTP_PORT/test.html on the device to check the rig.
Press Ctrl-C to stop.
EOF

wait
