package com.litetunnel.spike;

import io.nekohasekai.libbox.Libbox;

/**
 * Validates the two configuration shapes from SRS §6.3 with the on-device
 * sing-box core. This answers M0 questions 2 and 5 on the real arm64 build.
 */
final class ConfigCheck {
    private ConfigCheck() {
    }

    static void run(WebHarness.Sink sink) {
        String socks = TunnelRunner.socksConfig(1, 11001);
        try {
            Libbox.checkConfig(socks);
            sink.result("config.socks", "ok");
        } catch (Throwable error) {
            sink.result("config.socks", "error: " + error);
        }

        try {
            Libbox.checkConfig(wireGuardTemplate());
            sink.result("config.wireguard", "ok");
        } catch (Throwable error) {
            sink.result("config.wireguard", "error: " + error);
        }

        if (socks.contains("\"direct\"")) {
            sink.result("config.no_direct", "FAIL: direct outbound present");
        } else {
            sink.result("config.no_direct", "ok");
        }
        if (socks.contains("\"listen\":\"127.0.0.1\"")) {
            sink.result("config.loopback", "ok");
        } else {
            sink.result("config.loopback", "FAIL: listen is not 127.0.0.1");
        }
    }

    /** SRS §6.3 with placeholder credentials (all-zero test keys); never a real server. */
    private static String wireGuardTemplate() {
        return "{"
                + "\"log\":{\"level\":\"warn\"},"
                + "\"experimental\":{\"cache_file\":{\"enabled\":false}},"
                + "\"dns\":{\"servers\":["
                + "{\"type\":\"udp\",\"tag\":\"dns-tunnel\",\"server\":\"1.1.1.1\","
                + "\"detour\":\"out-tab-3\"},"
                + "{\"type\":\"local\",\"tag\":\"dns-local\"}],"
                + "\"rules\":[{\"inbound\":[\"in-tab-3\"],\"action\":\"route\","
                + "\"server\":\"dns-tunnel\"}]},"
                + "\"inbounds\":[{\"type\":\"socks\",\"tag\":\"in-tab-3\","
                + "\"listen\":\"127.0.0.1\",\"listen_port\":10003}],"
                + "\"endpoints\":["
                + "{\"type\":\"wireguard\",\"tag\":\"out-tab-3\","
                + "\"address\":[\"10.0.0.2/32\"],"
                + "\"private_key\":\"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=\","
                + "\"peers\":[{\"address\":\"192.0.2.1\",\"port\":51820,"
                + "\"public_key\":\"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=\","
                + "\"pre_shared_key\":\"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=\","
                + "\"allowed_ips\":[\"0.0.0.0/0\",\"::/0\"]}],"
                + "\"mtu\":1280}],"
                + "\"outbounds\":[{\"type\":\"block\",\"tag\":\"block-all\"}],"
                + "\"route\":{\"rules\":[{\"inbound\":[\"in-tab-3\"],"
                + "\"action\":\"route\",\"outbound\":\"out-tab-3\"}],"
                + "\"final\":\"block-all\"}"
                + "}";
    }
}
