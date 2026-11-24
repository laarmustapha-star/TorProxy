package com.example.proxyclient.util;

import com.example.proxyclient.engine.EngineConfig;
import com.example.proxyclient.engine.ProxyType;
import com.example.proxyclient.ui.ProfileDraft;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.*;
import org.json.JSONObject;

public final class TorProxyHostTests {
    private static int passed;
    private static SSLContext tlsContext;
    private interface Handler { void run(Socket socket, ProfileDraft draft) throws Exception; }
    private interface Client { void run(Socket socket, ProfileDraft draft) throws Exception; }
    private static void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
    private static byte[] bytes(String value) { return value.getBytes(StandardCharsets.UTF_8); }
    private static String header(InputStream input) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream(); int tail = 0;
        while (b.size() < 65536) {
            int n = input.read(); if (n < 0) throw new EOFException();
            b.write(n); tail = (tail << 8) | n; if (tail == 0x0d0a0d0a) return b.toString(StandardCharsets.UTF_8);
        }
        throw new IOException();
    }
    private static byte[] read(InputStream input, int n) throws Exception {
        byte[] b = input.readNBytes(n); check(b.length == n, "short mock request"); return b;
    }
    private static void withProxy(String type, Handler handler, Client client) throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try (ServerSocket listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ProfileDraft draft = new ProfileDraft(); draft.proxyType = type; draft.port = String.valueOf(listener.getLocalPort());
            Future<?> server = executor.submit(() -> {
                try (Socket socket = listener.accept()) { socket.setSoTimeout(2000); handler.run(socket, draft); }
                catch (Exception e) { throw new RuntimeException(e); }
            });
            try (Socket socket = new Socket("127.0.0.1", listener.getLocalPort())) {
                socket.setSoTimeout(1000); client.run(socket, draft);
            }
            server.get(3, TimeUnit.SECONDS);
            passed++;
        } finally { executor.shutdownNow(); }
    }
    private static void httpHandshake(Socket socket, ProfileDraft draft) throws Exception {
        String request = header(socket.getInputStream());
        check(request.startsWith("CONNECT example.com:443 HTTP/1.1\r\n"), "must test CONNECT");
        String expected = Base64.getEncoder().encodeToString(bytes(draft.username + ":" + draft.password));
        check(request.contains("Proxy-Authorization: Basic " + expected + "\r\n"), "raw credentials");
        check(request.split("Proxy-Authorization:", -1).length == 2, "exactly one auth header");
        socket.getOutputStream().write(bytes("HTTP/1.1 200 OK\r\n\r\n")); socket.getOutputStream().flush();
    }
    private static void socksHandshake(Socket socket, ProfileDraft draft, int replyCode) throws Exception {
        InputStream input = socket.getInputStream(); OutputStream output = socket.getOutputStream();
        check(Arrays.equals(read(input, 4), new byte[]{5, 2, 0, 2}), "SOCKS greeting");
        output.write(new byte[]{5, 2}); output.flush();
        check(input.read() == 1, "auth version");
        check(Arrays.equals(read(input, input.read()), bytes(draft.username)), "username bytes");
        check(Arrays.equals(read(input, input.read()), bytes(draft.password)), "password bytes");
        output.write(new byte[]{1, 0}); output.flush();
        check(Arrays.equals(read(input, 4), new byte[]{5, 1, 0, 3}), "CONNECT command");
        check(new String(read(input, input.read()), StandardCharsets.US_ASCII).equals("example.com"), "remote DNS hostname");
        check(Arrays.equals(read(input, 2), new byte[]{1, (byte)187}), "HTTPS port 443");
        output.write(new byte[]{5, (byte) replyCode, 0, 1, 127, 0, 0, 1, 0, 0}); output.flush();
    }
    private static void serveTls(Socket socket) throws Exception {
        try (SSLSocket tls = (SSLSocket) tlsContext.getSocketFactory().createSocket(socket, "example.com", 443, false)) {
            tls.setUseClientMode(false); tls.setSoTimeout(2000); tls.startHandshake();
            check(header(tls.getInputStream()).startsWith("HEAD / HTTP/1.1\r\n"), "HTTPS data probe");
            tls.getOutputStream().write(bytes("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n"));
            tls.getOutputStream().flush();
        }
    }
    private static void publicProbe(String type) throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try (ServerSocket listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ProfileDraft draft = new ProfileDraft(); draft.proxyType = type; draft.port = String.valueOf(listener.getLocalPort());
            Future<?> server = executor.submit(() -> {
                try (Socket socket = listener.accept()) {
                    socket.setSoTimeout(2000);
                    if (type.equals("HTTP")) httpHandshake(socket, draft); else socksHandshake(socket, draft, 0);
                    serveTls(socket);
                } catch (Exception e) { throw new RuntimeException(e); }
            });
            check(ProxyConnectionTester.test(draft, 1500).available, type + " actual HTTPS probe");
            server.get(3, TimeUnit.SECONDS); passed++;
        } finally { executor.shutdownNow(); }
    }
    public static void main(String[] args) throws Exception {
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (InputStream input = new FileInputStream(args[0])) { store.load(input, "test-only-password".toCharArray()); }
        KeyManagerFactory km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        km.init(store, "test-only-password".toCharArray());
        TrustManagerFactory tm = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()); tm.init(store);
        tlsContext = SSLContext.getInstance("TLS"); tlsContext.init(km.getKeyManagers(), tm.getTrustManagers(), null);
        SSLContext.setDefault(tlsContext);
        for (ProxyType type : ProxyType.values()) {
            EngineConfig config = new EngineConfig(type, "::1", 1080, true, " u@_ ", " p/雪 ", "2606:4700:4700::1111", "", 1500, 8000, 240000, "info");
            JSONObject wire = new JSONObject(config.toJson());
            check(!config.buildProxyUrl().contains("@"), "no URL credentials");
            check(wire.getString("proxyPassword").equals(" p/雪 "), "raw JSON credentials");
            check(config.vpnDnsServer().equals("198.18.0.1"), "IPv4 DNS stub");
            check(wire.getString("dnsResolver").equals("2606:4700:4700::1111"), "unambiguous IPv6 DNS");
            check(config.resolvedDnsMode().equals(type == ProxyType.HTTP ? "virtual" : "over-tcp"), "DNS strategy");
            passed++;
        }
        for (String host : new String[]{"geo.iproyal.com", "PROXY.IPROYAL.COM", "geo.iproyal.com."}) {
            for (String relay : new String[]{"", "relay:7300"}) {
                EngineConfig c = new EngineConfig(ProxyType.SOCKS5, host, 1080, true, "u", "p", "1.1.1.1", relay, 1500, 8000, 240000, "info", true);
                JSONObject j = new JSONObject(c.toJson());
                check(c.usesVirtualDns() && !c.ipv6Enabled, "IPRoyal local DNS and IPv4");
                check(j.getString("udpPolicy").equals(relay.isEmpty() ? "drop" : "udpgw"), "IPRoyal UDP fallback");
                check(j.getString("proxyScheme").equals("socks5"), "compatibility retains SOCKS protocol");
                passed++;
            }
        }
        for (String host : new String[]{"iproyal.com.example.org", "notiproyal.com", "192.0.2.1"}) {
            EngineConfig c = new EngineConfig(ProxyType.SOCKS5, host, 12321, true, "u", "_country-us", "1.1.1.1", "", 1500, 8000, 240000, "info", true);
            check(!c.usesVirtualDns() && c.ipv6Enabled && c.requestedUdpPolicy().equals("proxy"), "unrelated SOCKS provider preserved"); passed++;
        }
        withProxy(" HTTP ", (socket, draft) -> httpHandshake(socket, draft),
                (socket, draft) -> ProxyConnectionTester.openTunnel(socket, draft, "example.com", 443));
        EngineConfig off = new EngineConfig(ProxyType.HTTP, "127.0.0.1", 12321, false, "stale", "secret", "1.1.1.1:53", "relay:7300", 1500, 8000, 240000, "info");
        JSONObject wire = new JSONObject(off.toJson());
        check(wire.getString("proxyUsername").isEmpty() && wire.getString("proxyPassword").isEmpty(), "auth OFF");
        check(wire.getString("udpgwServer").isEmpty() && wire.getString("udpPolicy").equals("drop"), "HTTP relay disabled");
        check(wire.getString("dnsResolver").equals("1.1.1.1"), "legacy DNS port normalized"); passed++;
        for (String valid : new String[]{"1.1.1.1", "1.1.1.1:53", "::1", "[2606:4700:4700::1111]:53", ""}) {
            check(Validators.validateOptionalIpv4(valid) == null, "valid resolver " + valid); passed++;
        }
        for (String invalid : new String[]{"example.com", "1.1.1.1:5353", "999.1.1.1", "[::1]:5353", ":::"}) {
            check(Validators.validateOptionalIpv4(invalid) != null, "invalid resolver " + invalid); passed++;
        }
        withProxy("HTTP", (socket, draft) -> { httpHandshake(socket, draft); socket.getOutputStream().write(bytes("XYZ")); },
                (socket, draft) -> { ProxyConnectionTester.openTunnel(socket, draft, "example.com", 443); check(Arrays.equals(read(socket.getInputStream(), 3), bytes("XYZ")), "retain tunnel bytes"); });
        withProxy("HTTP", (socket, draft) -> { header(socket.getInputStream()); socket.getOutputStream().write(bytes("HTTP/1.1 407 Rejected\r\n\r\n")); },
                (socket, draft) -> { try { ProxyConnectionTester.openTunnel(socket, draft, "example.com", 443); throw new AssertionError("407 accepted"); } catch (IOException expected) {} });
        withProxy("SOCKS5", (socket, draft) -> socksHandshake(socket, draft, 5),
                (socket, draft) -> { try { ProxyConnectionTester.openTunnel(socket, draft, "example.com", 443); throw new AssertionError("failed CONNECT accepted"); } catch (IOException expected) {} });
        publicProbe("HTTP");
        publicProbe("SOCKS5");
        System.out.println("TorProxy Java host tests: PASS (" + passed + " checks; real loopback proxy and TLS)");
    }
}
