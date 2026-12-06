// M0 host harness. Runs the real libbox core on linux/amd64, outside Android.
//
// It answers, without a phone:
//   - can ten CommandServer instances run in one process? (ADR-003)
//   - does a request through each instance reach the test server from ten
//     different source addresses? (tunnel isolation)
//   - does a dead proxy fail closed, with no fallback? (SEC-02)
//   - does StartOrReloadService write the full config to disk? (SEC-03/AC-7)
//
// Run from a sing-box v1.14.8 checkout with the same tags:
//   cp -r spike/m0/host/libboxcheck ./m0check
//   go run -tags "with_wireguard,with_gvisor,badlinkname,tfogo_checklinkname0" \
//     -ldflags "-checklinkname=0" ./m0check
package main

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"strings"
	"time"

	"github.com/sagernet/sing-box/experimental/libbox"
	xproxy "golang.org/x/net/proxy"
)

type handler struct{}

func (handler) ServiceStop() error                       { return nil }
func (handler) ServiceReload() error                     { return nil }
func (handler) GetSystemProxyStatus() (*libbox.SystemProxyStatus, error) {
	return &libbox.SystemProxyStatus{}, nil
}
func (handler) SetSystemProxyEnabled(bool) error { return nil }
func (handler) TriggerNativeCrash() error        { return nil }
func (handler) WriteDebugMessage(string)         {}
func (handler) ConnectSSHAgent() (int32, error)  { return -1, nil }

// Embedding the interface keeps the stub small; only the methods the SOCKS
// path can call are overridden.
type platform struct{ libbox.PlatformInterface }

func (platform) LocalDNSTransport() libbox.LocalDNSTransport           { return nil }
func (platform) UsePlatformAutoDetectInterfaceControl() bool           { return false }
func (platform) AutoDetectInterfaceControl(int32) error                { return nil }
func (platform) OpenTun(libbox.TunOptions) (int32, error)              { return 0, fmt.Errorf("no tun") }
func (platform) UnderNetworkExtension() bool                           { return false }
func (platform) IncludeAllNetworks() bool                              { return false }
func (platform) ReadWIFIState() *libbox.WIFIState                      { return nil }
func (platform) ClearDNSCache()                                        {}
func (platform) SendNotification(*libbox.Notification) error           { return nil }
func (platform) CancelNotification(string, int32) error                { return nil }
func (platform) RegisterMyInterface(string)                            {}
func (platform) UsePlatformShell() bool                                { return false }
func (platform) CheckPlatformShell() error                             { return nil }
func (platform) LookupSFTPServer() (string, error)                     { return "", nil }
func (platform) ReadSystemSSHHostKey() (string, error)                 { return "", nil }
func (platform) TailscaleHostname() string                             { return "m0" }
func (platform) UsePlatformBridge() bool                               { return false }
func (platform) StartDefaultInterfaceMonitor(libbox.InterfaceUpdateListener) error { return nil }
func (platform) CloseDefaultInterfaceMonitor(libbox.InterfaceUpdateListener) error { return nil }
func (platform) StartNeighborMonitor(libbox.NeighborUpdateListener) error          { return nil }
func (platform) CloseNeighborMonitor(libbox.NeighborUpdateListener) error          { return nil }
func (platform) GetInterfaces() (libbox.NetworkInterfaceIterator, error)           { return nil, nil }
func (platform) FindConnectionOwner(int32, string, int32, string, int32) (*libbox.ConnectionOwner, error) {
	return nil, nil
}

func emit(key string, value any) {
	line, _ := json.Marshal(map[string]any{"key": key, "value": value})
	fmt.Println(string(line))
}

func socksConfig(index, proxyPort int) string {
	return fmt.Sprintf(`{
  "log": {"level": "warn"},
  "experimental": {"cache_file": {"enabled": false}},
  "inbounds": [{"type":"socks","tag":"in-tab-%d","listen":"127.0.0.1","listen_port":%d}],
  "outbounds": [
    {"type":"socks","tag":"out-tab-%d","server":"127.0.0.1","server_port":%d,"version":"5"},
    {"type":"block","tag":"block-all"}
  ],
  "route": {"rules":[{"inbound":["in-tab-%d"],"action":"route","outbound":"out-tab-%d"}],"final":"block-all"}
}`, index, 10000+index, index, proxyPort, index, index)
}

func wireGuardConfig(index int) string {
	return fmt.Sprintf(`{
  "log": {"level": "warn"},
  "experimental": {"cache_file": {"enabled": false}},
  "inbounds": [{"type":"socks","tag":"in-tab-%d","listen":"127.0.0.1","listen_port":%d}],
  "endpoints": [{"type":"wireguard","tag":"out-tab-%d",
    "address": ["10.0.0.2/32"],
    "private_key": "ow0fU5wCYIcnRVKsbCp7JlWH9V1g0TbbAnHB3aNRN6A=",
    "peers": [{"address":"192.0.2.1","port":51820,
      "public_key":"k6Qra4cp5yU96cJ++WFnQhmL+sWz3TSNzdRcKKQVCqk=",
      "allowed_ips":["0.0.0.0/0","::/0"]}],
    "mtu": 1280}],
  "outbounds": [{"type":"block","tag":"block-all"}],
  "route": {"rules":[{"inbound":["in-tab-%d"],"action":"route","outbound":"out-tab-%d"}],"final":"block-all"}
}`, index, 10000+index, index, index, index)
}

func get(port int, url string) (string, error) {
	dialer, err := xproxy.SOCKS5("tcp", fmt.Sprintf("127.0.0.1:%d", port), nil, xproxy.Direct)
	if err != nil {
		return "", err
	}
	client := &http.Client{
		Timeout: 10 * time.Second,
		Transport: &http.Transport{
			DialContext: func(ctx context.Context, network, address string) (net.Conn, error) {
				return dialer.Dial(network, address)
			},
			DisableKeepAlives: true,
		},
	}
	response, err := client.Get(url)
	if err != nil {
		return "", err
	}
	defer response.Body.Close()
	body, err := io.ReadAll(response.Body)
	return string(body), err
}

func main() {
	base, err := os.MkdirTemp("", "m0base")
	if err != nil {
		panic(err)
	}
	work, err := os.MkdirTemp("", "m0work")
	if err != nil {
		panic(err)
	}
	libbox.Setup(&libbox.SetupOptions{
		BasePath:         base,
		WorkingPath:      work,
		TempPath:         work,
		LogMaxLines:      200,
		Debug:            false,
		OomKillerEnabled: false,
	})
	emit("go.version", libbox.GoVersion())
	emit("core.version", libbox.Version())

	var servers []*libbox.CommandServer
	for index := 1; index <= 10; index++ {
		server, err := libbox.NewCommandServer(handler{}, platform{})
		if err != nil {
			emit(fmt.Sprintf("instance.%d.new_error", index), err.Error())
			continue
		}
		start := time.Now()
		err = server.StartOrReloadService(socksConfig(index, 11000+index), &libbox.OverrideOptions{})
		emit(fmt.Sprintf("instance.%d.start_ms", index), time.Since(start).Milliseconds())
		if err != nil {
			emit(fmt.Sprintf("instance.%d.start_error", index), err.Error())
			continue
		}
		servers = append(servers, server)
	}
	emit("instances.started", len(servers))

	distinct := map[string]bool{}
	for index, server := range servers {
		_ = server
		body, err := get(10001+index, "http://127.0.0.1:8080/ip")
		if err != nil {
			emit(fmt.Sprintf("probe.%d.error", index+1), err.Error())
			continue
		}
		emit(fmt.Sprintf("probe.%d.body", index+1), body)
		var parsed struct {
			Client string `json:"client"`
		}
		if json.Unmarshal([]byte(body), &parsed) == nil {
			distinct[parsed.Client] = true
		}
	}
	emit("distinct_source_addresses", len(distinct))

	if info, statErr := os.Stat(base + "/cache.db"); statErr == nil {
		emit("cachefile.exists", true)
		emit("cachefile.bytes", info.Size())
	} else {
		emit("cachefile.exists", false)
	}

	// Fail closed: the outbound points at a port with no listener.
	dead, err := libbox.NewCommandServer(handler{}, platform{})
	if err == nil {
		err = dead.StartOrReloadService(socksConfig(11, 11999), &libbox.OverrideOptions{})
		emit("dead.start", fmt.Sprint(err))
		if err == nil {
			_, probeErr := get(10011, "http://127.0.0.1:8080/ip")
			emit("dead.probe_error", fmt.Sprint(probeErr))
			_ = dead.CloseService()
		}
		dead.Close()
	}

	// Prove that StartOrReloadService writes credentials to BasePath.
	wg, err := libbox.NewCommandServer(handler{}, platform{})
	if err == nil {
		err = wg.StartOrReloadService(wireGuardConfig(20), &libbox.OverrideOptions{})
		emit("wireguard.start", fmt.Sprint(err))
		content, readErr := os.ReadFile(base + "/configuration.json")
		if readErr == nil {
			emit("snapshot.bytes", len(content))
			emit("snapshot.has_private_key", strings.Contains(string(content), "private_key"))
		} else {
			emit("snapshot.read_error", readErr.Error())
		}
		_ = wg.CloseService()
		wg.Close()
	}

	start := time.Now()
	for _, server := range servers {
		_ = server.CloseService()
		server.Close()
	}
	emit("instances.close_ms", time.Since(start).Milliseconds())
	emit("done", true)
}
