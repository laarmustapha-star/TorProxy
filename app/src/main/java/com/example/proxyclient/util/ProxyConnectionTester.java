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
        com.example.proxyclient.engine.ProxyType type = com.example.proxyclient.engine.ProxyType.fromRaw(draft.proxyType);
        try (Socket socket = new Socket()) {
            cancellation.attach(socket);
            String host = draft.host.trim();
            if (host.startsWith("[") && host.endsWith("]")) {
                host = host.substring(1, host.length() - 1);
            }
            int port = draft.getPortOrDefault();
            socket.connect(new InetSocketAddress(host, port), timeoutMs);
            socket.setSoTimeout(timeoutMs);
            if (type.tls) {
                SSLSocket checked;
                try {
                    checked = verifiedTls(socket, Validators.tlsIdentity(host, draft.tlsServerName),
                            port, timeoutMs, true, draft.tlsFingerprint);
                } catch (javax.net.ssl.SSLException e) {
                    return Result.failure(proxyTlsFailure(e));
                } catch (SocketTimeoutException e) {
                    return Result.failure("TLS handshake with the proxy timed out.");
                }
                try (SSLSocket proxy = checked) {
                    String certificate = certificateDetails(proxy);
                    verifyDestination(proxy, draft, timeoutMs, strictAuth);
                    return new Result(true, "TLS to the proxy and HTTPS through it verified. TCP only.",
                            certificate);
                }
            }
            verifyDestination(socket, draft, timeoutMs, strictAuth);
            return Result.success("HTTPS through the proxy verified. The connection to the proxy was not encrypted.");
        } catch (javax.net.ssl.SSLException e) {
            return Result.failure("TLS verification failed at the HTTPS test site.");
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

    // Fetch the certificate without sending proxy credentials or opening a destination tunnel.
    public static Result inspectProxyCertificate(ProfileDraft draft, int timeoutMs) {
        if (!com.example.proxyclient.engine.ProxyType.fromRaw(draft.proxyType).tls) {
            return Result.failure("Select a TLS proxy protocol first.");
        }
        String host = draft.host == null ? "" : draft.host.trim();
        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }
        if (host.isEmpty()) return Result.failure("Enter the TLS proxy hostname.");
        int port = draft.getPortOrDefault();
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), timeoutMs);
            try (SSLSocket tls = verifiedTls(socket, Validators.tlsIdentity(host, draft.tlsServerName),
                    port, timeoutMs, true, draft.tlsFingerprint)) {
                String details = certificateDetails(tls);
                return details == null ? Result.failure("Unable to read the verified proxy certificate.")
                        : new Result(true, "Proxy certificate verified.", details);
            }
        } catch (javax.net.ssl.SSLException e) {
            return Result.failure(proxyTlsFailure(e));
        } catch (SocketTimeoutException e) {
            return Result.failure("Connection to the TLS proxy timed out.");
        } catch (IOException | IllegalArgumentException e) {
            return Result.failure("Cannot reach the TLS proxy. Check the hostname and port.");
        }
    }

    public static Result reviewProxyCertificate(ProfileDraft draft, int timeoutMs) {
        if (!com.example.proxyclient.engine.ProxyType.fromRaw(draft.proxyType).tls) {
            return Result.failure("Select a TLS proxy protocol first.");
        }
        String host = draft.host == null ? "" : draft.host.trim();
        if (host.startsWith("[") && host.endsWith("]")) host = host.substring(1, host.length() - 1);
        if (host.isEmpty()) return Result.failure("Enter the TLS proxy host.");
        int port = draft.getPortOrDefault();
        String identity = Validators.tlsIdentity(host, draft.tlsServerName);
        java.util.concurrent.atomic.AtomicReference<java.security.cert.X509Certificate> presented =
                new java.util.concurrent.atomic.AtomicReference<>();
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), timeoutMs);
            javax.net.ssl.SSLContext context = javax.net.ssl.SSLContext.getInstance("TLS");
            context.init(null, new javax.net.ssl.TrustManager[]{new javax.net.ssl.X509TrustManager() {
                @Override public void checkServerTrusted(java.security.cert.X509Certificate[] chain, String type)
                        throws java.security.cert.CertificateException {
                    if (chain != null && chain.length > 0) presented.set(chain[0]);
                    throw new java.security.cert.CertificateException("Inspection only");
                }
                @Override public void checkClientTrusted(java.security.cert.X509Certificate[] chain, String type)
                        throws java.security.cert.CertificateException {
                    throw new java.security.cert.CertificateException("Inspection only");
                }
                @Override public java.security.cert.X509Certificate[] getAcceptedIssuers() {
                    return new java.security.cert.X509Certificate[0];
                }
            }}, null);
            try (SSLSocket tls = (SSLSocket) context.getSocketFactory().createSocket(socket, identity, port, true)) {
                tls.setSoTimeout(timeoutMs);
                configureTls(tls, null);
                tls.startHandshake();
            } catch (javax.net.ssl.SSLException failure) {
                if (presented.get() == null) return Result.failure(proxyTlsFailure(failure));
                String details = certificateDetails(presented.get());
                if (details != null) return new Result(false, "Unverified proxy certificate", details);
            }
            return Result.failure("The proxy did not present a readable certificate.");
        } catch (SocketTimeoutException e) {
            return Result.failure("Connection to the TLS proxy timed out.");
        } catch (IOException | java.security.GeneralSecurityException | IllegalArgumentException e) {
            return Result.failure("Unable to inspect the proxy certificate. Check the endpoint and port.");
        }
    }

    private static String proxyTlsFailure(javax.net.ssl.SSLException error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof ProxyCertificatePin.PinMismatch) {
                return "Proxy certificate fingerprint differs. Verify the new certificate before updating the profile.";
            }
            if (cause instanceof java.security.cert.CertificateExpiredException) {
                return "The proxy certificate has expired.";
            }
            if (cause instanceof java.security.cert.CertificateNotYetValidException) {
                return "The proxy certificate is not yet valid.";
            }
            if (cause instanceof java.security.cert.CertPathValidatorException) {
                java.security.cert.CertPathValidatorException.Reason reason =
                        ((java.security.cert.CertPathValidatorException) cause).getReason();
                if (reason == java.security.cert.PKIXReason.NO_TRUST_ANCHOR) {
                    return "The proxy certificate chain is not trusted.";
                }
            }
        }
        return "Proxy TLS verification failed. Check the TLS port, hostname, and certificate.";
    }

    private static String certificateDetails(SSLSocket socket) {
        try {
            java.security.cert.X509Certificate cert =
                    (java.security.cert.X509Certificate) socket.getSession().getPeerCertificates()[0];
            return certificateDetails(cert);
        } catch (javax.net.ssl.SSLPeerUnverifiedException e) {
            return null;
        }
    }

    private static String certificateDetails(java.security.cert.X509Certificate cert) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest(cert.getEncoded());
            StringBuilder fingerprint = new StringBuilder();
            for (byte value : digest) {
                if (fingerprint.length() > 0) fingerprint.append(':');
                fingerprint.append(String.format(java.util.Locale.ROOT, "%02X", value & 0xff));
            }
            return "Issued to: " + cert.getSubjectX500Principal().getName()
                    + "\nIssued by: " + cert.getIssuerX500Principal().getName()
                    + "\nValid from: " + cert.getNotBefore()
                    + "\nExpires: " + cert.getNotAfter()
                    + "\nSHA-256: " + fingerprint;
        } catch (java.security.GeneralSecurityException e) {
            return null;
        }
    }

    private static SSLSocket verifiedTls(Socket socket, String host, int port, int timeoutMs, boolean autoClose, String pin)
            throws IOException {
        SSLSocket tls = (SSLSocket) ProxyCertificatePin.factory(pin)
                .createSocket(socket, host, port, autoClose);
        try {
            tls.setSoTimeout(timeoutMs);
            configureTls(tls, ProxyCertificatePin.normalize(pin).isEmpty() ? "HTTPS" : null);
            tls.startHandshake();
            return tls;
        } catch (IOException | RuntimeException e) {
            try { tls.close(); } catch (IOException closeError) { e.addSuppressed(closeError); }
            throw e;
        }
    }

    private static void configureTls(SSLSocket tls, String endpointAlgorithm) throws IOException {
        SSLParameters parameters = tls.getSSLParameters();
        parameters.setEndpointIdentificationAlgorithm(endpointAlgorithm);
        java.util.List<String> enabled = new java.util.ArrayList<>();
        for (String version : tls.getEnabledProtocols()) {
            if ("TLSv1.2".equals(version) || "TLSv1.3".equals(version)) enabled.add(version);
        }
        if (enabled.isEmpty()) throw new javax.net.ssl.SSLException("TLS 1.2 or 1.3 required");
        parameters.setProtocols(enabled.toArray(new String[0]));
        tls.setSSLParameters(parameters);
    }

    private static void verifyDestination(Socket proxy, ProfileDraft draft, int timeoutMs,
                                          boolean strictAuth) throws IOException {
        if (strictAuth && draft.authEnabled && !com.example.proxyclient.engine.ProxyType.fromRaw(draft.proxyType).http) {
            openSocksTunnel(proxy, draft, TEST_HOST, 443, true);
        } else {
            openTunnel(proxy, draft, TEST_HOST, 443);
        }
        try (SSLSocket tls = verifiedTls(proxy, TEST_HOST, 443, timeoutMs, false, "")) {
            tls.getOutputStream().write(("HEAD / HTTP/1.1\r\nHost: " + TEST_HOST
                    + "\r\nUser-Agent: TorProxy/1.6\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            tls.getOutputStream().flush();
            int status = readHttpHeaders(tls.getInputStream());
            if (status < 200 || status >= 400) throw error("HTTPS probe returned " + status + ".");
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
        if (com.example.proxyclient.engine.ProxyType.fromRaw(draft.proxyType).http) openHttpTunnel(socket, draft, host, port);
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
        public final String certificate;
        private Result(boolean available, String message, String certificate) {
            this.available = available;
            this.message = message;
            this.certificate = certificate;
        }
        @NonNull public static Result success(String message) { return new Result(true, message, null); }
        @NonNull public static Result failure(String message) { return new Result(false, message, null); }
    }
}
