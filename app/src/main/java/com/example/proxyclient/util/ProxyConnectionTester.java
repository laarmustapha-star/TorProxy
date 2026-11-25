package com.example.proxyclient.util;

import androidx.annotation.NonNull;
import com.example.proxyclient.ui.ProfileDraft;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

public final class ProxyConnectionTester {
    private static final String TEST_HOST = "example.com";
    private ProxyConnectionTester() { }

    @NonNull
    public static Result test(@NonNull ProfileDraft draft, int timeoutMs) {
        return test(draft, timeoutMs, new Cancellation());
    }

    public static Result verifyEditorDraft(ProfileDraft draft, int timeoutMs) {
        return test(draft, timeoutMs, new Cancellation(), true);
    }

    public static Result test(ProfileDraft draft, int timeoutMs, Cancellation cancellation) {
        return test(draft, timeoutMs, cancellation, false);
    }

    private static Result test(ProfileDraft draft, int timeoutMs, Cancellation cancellation, boolean strictAuth) {
        try (Socket socket = new Socket()) {
            cancellation.attach(socket);
            socket.connect(new InetSocketAddress(draft.host.trim(), draft.getPortOrDefault()), timeoutMs);
            socket.setSoTimeout(timeoutMs);
            if (strictAuth && draft.authEnabled && !"HTTP".equalsIgnoreCase(draft.proxyType)) {
                openSocksTunnel(socket, draft, TEST_HOST, 443, true);
            } else openTunnel(socket, draft, TEST_HOST, 443);
            // Verify traffic through the tunnel, including certificate and hostname.
            // A SOCKS greeting or CONNECT 200 alone cannot establish readiness.
            try (SSLSocket tls = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault())
                    .createSocket(socket, TEST_HOST, 443, true)) {
                tls.setSoTimeout(timeoutMs);
                SSLParameters parameters = tls.getSSLParameters();
                parameters.setEndpointIdentificationAlgorithm("HTTPS");
                tls.setSSLParameters(parameters);
                tls.startHandshake();
                tls.getOutputStream().write(("HEAD / HTTP/1.1\r\nHost: " + TEST_HOST
                        + "\r\nUser-Agent: TorProxy/1.6\r\nConnection: close\r\n\r\n")
                        .getBytes(StandardCharsets.US_ASCII));
                tls.getOutputStream().flush();
                int status = readHttpHeaders(tls.getInputStream());
                if (status < 200 || status >= 400) throw error("HTTPS probe returned " + status + ".");
            }
            return Result.success("Proxy CONNECT and verified HTTPS passed. VPN browsing and UDP were not tested.");
        } catch (SocketTimeoutException e) {
            return Result.failure("Proxy or HTTPS test timed out.");
        } catch (Exception e) {
            // Do not echo provider text or credential-bearing exceptions.
            return Result.failure(e instanceof IOException && e.getMessage() != null
                    && e.getMessage().startsWith("TorProxy: ")
                    ? e.getMessage().substring(10)
                    : "Unable to complete verified HTTPS through this proxy.");
        }
    }

    /** Cancellation closes the transport; interrupt alone does not unblock socket reads. */
    public static final class Cancellation {
        private Socket socket;
        private boolean cancelled;
        public synchronized void attach(Socket value) throws IOException {
            if (cancelled) { value.close(); throw new IOException("Cancelled"); }
            socket = value;
        }
        public synchronized void cancel() {
            cancelled = true;
            if (socket != null) try { socket.close(); } catch (IOException ignored) { }
        }
    }

    // Package-visible for loopback protocol tests.
    static void openTunnel(Socket socket, ProfileDraft draft, String host, int port) throws IOException {
        if (com.example.proxyclient.engine.ProxyType.fromRaw(draft.proxyType) == com.example.proxyclient.engine.ProxyType.HTTP) openHttpTunnel(socket, draft, host, port);
        else openSocksTunnel(socket, draft, host, port, false);
    }

    private static void openHttpTunnel(Socket socket, ProfileDraft draft, String host, int port) throws IOException {
        String authority = host + ":" + port;
        StringBuilder request = new StringBuilder("CONNECT ").append(authority)
                .append(" HTTP/1.1\r\nHost: ").append(authority).append("\r\n");
        if (draft.authEnabled) {
            String raw = safe(draft.username) + ":" + safe(draft.password);
            request.append("Proxy-Authorization: Basic ")
                    .append(Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8)))
                    .append("\r\n");
        }
        request.append("\r\n");
        socket.getOutputStream().write(request.toString().getBytes(StandardCharsets.US_ASCII));
        socket.getOutputStream().flush();
        int status = readHttpHeaders(socket.getInputStream());
        if (status == 407 || status == 401) {
            throw error(draft.authEnabled ? "HTTP proxy rejected authentication." : "HTTP proxy requires authentication.");
        }
        if (status < 200 || status >= 300) throw error("HTTP proxy rejected CONNECT (status " + status + ").");
    }

    private static void openSocksTunnel(Socket socket, ProfileDraft draft, String host, int port, boolean strictAuth) throws IOException {
        InputStream input = socket.getInputStream();
        OutputStream output = socket.getOutputStream();
        output.write(draft.authEnabled ? (strictAuth ? new byte[]{5, 1, 2} : new byte[]{5, 2, 0, 2}) : new byte[]{5, 1, 0});
        output.flush();
        byte[] reply = readFully(input, 2);
        if (reply[0] != 5) throw error("Invalid SOCKS version.");
        int method = reply[1] & 255;
        if (method == 2 && draft.authEnabled) {
            byte[] user = safe(draft.username).getBytes(StandardCharsets.UTF_8);
            byte[] pass = safe(draft.password).getBytes(StandardCharsets.UTF_8);
            if (user.length == 0 || pass.length == 0 || user.length > 255 || pass.length > 255) {
                throw error("SOCKS5 credentials must each contain 1–255 UTF-8 bytes.");
            }
            output.write(1); output.write(user.length); output.write(user);
            output.write(pass.length); output.write(pass); output.flush();
            reply = readFully(input, 2);
            if (reply[0] != 1 || reply[1] != 0) throw error("SOCKS proxy rejected authentication.");
        } else if (method != 0 || strictAuth) {
            throw error("SOCKS proxy rejected the authentication method.");
        }
        byte[] domain = host.getBytes(StandardCharsets.US_ASCII);
        if (domain.length == 0 || domain.length > 255) throw error("Invalid SOCKS target hostname.");
        output.write(new byte[]{5, 1, 0, 3, (byte) domain.length});
        output.write(domain); output.write(port >>> 8); output.write(port & 255); output.flush();
        reply = readFully(input, 4);
        if (reply[0] != 5 || reply[2] != 0) throw error("Malformed SOCKS CONNECT response.");
        if (reply[1] != 0) throw error("SOCKS proxy rejected CONNECT (code " + (reply[1] & 255) + ").");
        switch (reply[3] & 255) {
            case 1: readFully(input, 4); break;
            case 3: readFully(input, readFully(input, 1)[0] & 255); break;
            case 4: readFully(input, 16); break;
            default: throw error("Invalid SOCKS address type.");
        }
        readFully(input, 2);
    }

    // Read through CRLF CRLF without consuming any following tunnel bytes.
    private static int readHttpHeaders(InputStream input) throws IOException {
        ByteArrayOutputStream header = new ByteArrayOutputStream();
        int tail = 0;
        while (header.size() < 65536) {
            int next = input.read();
            if (next < 0) throw error("Incomplete HTTP response.");
            header.write(next);
            tail = (tail << 8) | next;
            if (tail == 0x0d0a0d0a) {
                String first = new String(header.toByteArray(), StandardCharsets.US_ASCII).split("\r\n", 2)[0];
                String[] parts = first.trim().split("\\s+", 3);
                if (parts.length < 2 || !parts[0].matches("HTTP/1\\.[01]") || !parts[1].matches("[0-9]{3}")) {
                    throw error("Malformed HTTP response.");
                }
                return Integer.parseInt(parts[1]);
            }
        }
        throw error("HTTP response headers exceed 64 KiB.");
    }

    private static byte[] readFully(InputStream input, int length) throws IOException {
        byte[] bytes = new byte[length];
        int offset = 0;
        while (offset < length) {
            int count = input.read(bytes, offset, length - offset);
            if (count < 0) throw error("Unexpected end of proxy response.");
            offset += count;
        }
        return bytes;
    }
    private static IOException error(String message) { return new IOException("TorProxy: " + message); }
    private static String safe(String value) { return value == null ? "" : value; }

    public static final class Result {
        public final boolean available;
        public final String message;
        private Result(boolean available, String message) { this.available = available; this.message = message; }
        @NonNull public static Result success(String message) { return new Result(true, message); }
        @NonNull public static Result failure(String message) { return new Result(false, message); }
    }
}
