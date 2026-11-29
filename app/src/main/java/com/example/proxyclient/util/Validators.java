package com.example.proxyclient.util;

import android.util.Patterns;

public final class Validators {

    private Validators() {
    }

    public static String validateProfileName(String value) {
        if (value == null || value.trim().isEmpty()) {
            return "Choose a unique profile name";
        }
        return null;
    }

    public static String validateHost(String value) {
        if (value == null || value.trim().isEmpty()) {
            return "Enter a valid proxy host";
        }
        if (!looksLikeHostOrIpLiteral(value.trim())) {
            return "Enter a valid proxy host";
        }
        return null;
    }

    public static String validateOptionalTlsServerName(String value) {
        if (value == null || value.trim().isEmpty()) return null;
        try {
            String dnsName = java.net.IDN.toASCII(value.trim(), java.net.IDN.USE_STD3_ASCII_RULES);
            if (!dnsName.endsWith(".") && dnsName.length() <= 253 && dnsName.contains(".")
                    && !dnsName.matches("[0-9.]+")) return null;
        } catch (IllegalArgumentException ignored) {
        }
        return "Enter the provider’s TLS hostname without a scheme, wildcard, or port.";
    }

    public static String tlsIdentity(String endpoint, String override) {
        if (override == null || override.trim().isEmpty()) return endpoint;
        if (validateOptionalTlsServerName(override) != null) {
            throw new IllegalArgumentException("Invalid TLS server name");
        }
        return java.net.IDN.toASCII(override.trim(), java.net.IDN.USE_STD3_ASCII_RULES);
    }

    public static String validatePort(String value) {
        if (value == null || value.trim().isEmpty()) {
            return "Enter a valid port (1–65535)";
        }
        try {
            int port = Integer.parseInt(value.trim());
            if (port < 1 || port > 65535) {
                return "Enter a valid port (1–65535)";
            }
            return null;
        } catch (NumberFormatException e) {
            return "Enter a valid port (1–65535)";
        }
    }

    public static String validateRequired(String value, String error) {
        if (value == null || value.trim().isEmpty()) {
            return error;
        }
        return null;
    }

    public static String validateOptionalIpv4(String value) {
        if (value == null || value.trim().isEmpty()) {
            return null;
        }
        if (!looksLikeResolver(value.trim())) {
            return "Enter a valid DNS resolver or leave blank";
        }
        return null;
    }

    public static boolean looksLikeHost(String value) {
        return validateHost(value) == null;
    }

    public static boolean looksLikePort(String value) {
        return validatePort(value) == null;
    }

    public static boolean looksLikeIpv4(String value) {
        return validateOptionalIpv4(value) == null;
    }

    private static boolean looksLikeResolver(String value) {
        HostPort hostPort = splitHostAndOptionalPort(value);
        if (hostPort == null) return false;
        if (value.startsWith("[")) {
            int closing = value.indexOf(']');
            String suffix = value.substring(closing + 1);
            if (!suffix.isEmpty() && !":53".equals(suffix)) return false;
        } else if (value.indexOf(':') == value.lastIndexOf(':') && value.contains(":")) {
            if (!value.endsWith(":53")) return false;
        }
        String host = hostPort.host;
        if (host.matches("^((25[0-5]|2[0-4]\\d|1?\\d?\\d)\\.){3}(25[0-5]|2[0-4]\\d|1?\\d?\\d)$")) return true;
        if (!host.contains(":") || !host.matches("[0-9a-fA-F:]+")) return false;
        try {
            return java.net.InetAddress.getByName(host) instanceof java.net.Inet6Address;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean looksLikeHostOrIpLiteral(String value) {
        String trimmed = stripBrackets(value);
        boolean matchesDomain = Patterns.DOMAIN_NAME.matcher(trimmed).matches();
        boolean matchesSingleLabelHost = trimmed.matches("^[a-zA-Z0-9-]+$");
        boolean matchesIpv4 = trimmed.matches("^((25[0-5]|2[0-4]\\d|1?\\d?\\d)\\.){3}(25[0-5]|2[0-4]\\d|1?\\d?\\d)$");
        boolean matchesIpv6 = trimmed.matches("^(?i)([0-9a-f]{0,4}:){2,7}[0-9a-f]{0,4}$") || trimmed.contains("::");
        return matchesDomain || matchesSingleLabelHost || matchesIpv4 || matchesIpv6;
    }

    private static HostPort splitHostAndOptionalPort(String raw) {
        String candidate = raw == null ? "" : raw.trim();
        if (candidate.isEmpty()) {
            return null;
        }
        if (candidate.startsWith("[")) {
            int endBracket = candidate.indexOf(']');
            if (endBracket <= 0) {
                return null;
            }
            String host = candidate.substring(1, endBracket);
            if (candidate.length() > endBracket + 1) {
                if (candidate.charAt(endBracket + 1) != ':') {
                    return null;
                }
                String portPart = candidate.substring(endBracket + 2);
                if (!portPart.isEmpty() && validatePort(portPart) != null) {
                    return null;
                }
            }
            return new HostPort(host);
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
                if (validatePort(portPart) != null) {
                    return null;
                }
                return new HostPort(candidate.substring(0, separator));
            }
        }
        return new HostPort(candidate);
    }

    private static String stripBrackets(String value) {
        if (value == null) {
            return "";
        }
        String trimmed = value.trim();
        if (trimmed.startsWith("[") && trimmed.endsWith("]") && trimmed.length() > 2) {
            return trimmed.substring(1, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static final class HostPort {
        final String host;

        HostPort(String host) {
            this.host = host == null ? "" : host.trim();
        }
    }
}
