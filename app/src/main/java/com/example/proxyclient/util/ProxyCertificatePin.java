package com.example.proxyclient.util;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Locale;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

public final class ProxyCertificatePin {
    private ProxyCertificatePin() {}

    public static String normalize(String value) {
        if (value == null || value.trim().isEmpty()) return "";
        String hex = value.trim().replace(":", "").toLowerCase(Locale.ROOT);
        return hex.isEmpty() ? "invalid" : hex;
    }

    public static boolean valid(String value) {
        return value == null || value.trim().isEmpty() || normalize(value).matches("[0-9a-f]{64}");
    }

    public static SSLSocketFactory factory(String value) throws IOException {
        if (!valid(value)) throw new IOException("Invalid proxy certificate fingerprint.");
        String hex = normalize(value);
        if (hex.isEmpty()) return (SSLSocketFactory) SSLSocketFactory.getDefault();
        byte[] expected = new byte[32];
        for (int i = 0; i < expected.length; i++) {
            expected[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        try {
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, new TrustManager[]{new X509TrustManager() {
                @Override public void checkServerTrusted(X509Certificate[] chain, String authType)
                        throws CertificateException {
                    if (chain != null && chain.length != 0) {
                        try {
                            byte[] actual = MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded());
                            if (MessageDigest.isEqual(expected, actual)) return;
                        } catch (GeneralSecurityException e) {
                            throw new CertificateException("Unable to verify proxy certificate fingerprint.", e);
                        }
                    }
                    throw new PinMismatch();
                }

                @Override public void checkClientTrusted(X509Certificate[] chain, String authType)
                        throws CertificateException {
                    throw new CertificateException("Client certificates are unsupported.");
                }

                @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            }}, null);
            return context.getSocketFactory();
        } catch (GeneralSecurityException e) {
            throw new IOException("Unable to initialize proxy TLS.", e);
        }
    }

    static final class PinMismatch extends CertificateException {}
}
