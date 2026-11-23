package com.example.proxyclient.util;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;

public final class DnsTcpVerifier {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private DnsTcpVerifier() {
    }

    public static boolean verify(String resolver, int timeoutMs) {
        HostPort endpoint = HostPort.parse(resolver);
        if (endpoint == null) {
            return false;
        }

        int queryId = SECURE_RANDOM.nextInt(0xFFFF);
        byte[] query = buildARecordQuery(queryId, "example.com");

        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(endpoint.host, endpoint.port), timeoutMs);
            socket.setSoTimeout(timeoutMs);

            DataOutputStream output = new DataOutputStream(socket.getOutputStream());
            output.writeShort(query.length);
            output.write(query);
            output.flush();

            DataInputStream input = new DataInputStream(socket.getInputStream());
            int responseLength = input.readUnsignedShort();
            if (responseLength < 12) {
                return false;
            }

            byte[] response = new byte[responseLength];
            input.readFully(response);

            int responseId = ((response[0] & 0xFF) << 8) | (response[1] & 0xFF);
            int flags = ((response[2] & 0xFF) << 8) | (response[3] & 0xFF);
            int rCode = flags & 0x000F;
            boolean isResponse = (flags & 0x8000) != 0;

            return isResponse && responseId == queryId && (rCode == 0 || rCode == 3);
        } catch (Exception ignored) {
            return false;
        }
    }

    private static byte[] buildARecordQuery(int id, String host) {
        java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
        buffer.write((id >> 8) & 0xFF);
        buffer.write(id & 0xFF);
        buffer.write(0x01);
        buffer.write(0x00);
        buffer.write(0x00);
        buffer.write(0x01);
        buffer.write(0x00);
        buffer.write(0x00);
        buffer.write(0x00);
        buffer.write(0x00);
        buffer.write(0x00);
        buffer.write(0x00);

        String[] labels = host.split("\\.");
        for (String label : labels) {
            byte[] bytes = label.getBytes(StandardCharsets.US_ASCII);
            buffer.write(bytes.length);
            buffer.write(bytes, 0, bytes.length);
        }
        buffer.write(0x00);
        buffer.write(0x00);
        buffer.write(0x01);
        buffer.write(0x00);
        buffer.write(0x01);
        return buffer.toByteArray();
    }

    private static final class HostPort {
        final String host;
        final int port;

        HostPort(String host, int port) {
            this.host = host;
            this.port = port;
        }

        static HostPort parse(String raw) {
            if (raw == null) {
                return null;
            }
            String candidate = raw.trim();
            if (candidate.isEmpty()) {
                return null;
            }
            if (candidate.startsWith("[")) {
                int endBracket = candidate.indexOf(']');
                if (endBracket <= 0) {
                    return null;
                }
                String host = candidate.substring(1, endBracket);
                int port = 53;
                if (candidate.length() > endBracket + 1) {
                    if (candidate.charAt(endBracket + 1) != ':') {
                        return null;
                    }
                    port = parsePort(candidate.substring(endBracket + 2));
                }
                return new HostPort(host, port);
            }

            int colonCount = 0;
            for (int i = 0; i < candidate.length(); i++) {
                if (candidate.charAt(i) == ':') {
                    colonCount++;
                }
            }
            if (colonCount == 1) {
                int separator = candidate.lastIndexOf(':');
                String portPart = candidate.substring(separator + 1);
                if (portPart.matches("\\d+")) {
                    return new HostPort(candidate.substring(0, separator), parsePort(portPart));
                }
            }
            return new HostPort(candidate, 53);
        }

        private static int parsePort(String rawPort) {
            try {
                int parsed = Integer.parseInt(rawPort.trim());
                return parsed >= 1 && parsed <= 65535 ? parsed : 53;
            } catch (Exception ignored) {
                return 53;
            }
        }
    }
}
