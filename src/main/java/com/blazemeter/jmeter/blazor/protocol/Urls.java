package com.blazemeter.jmeter.blazor.protocol;

import java.net.URI;
import java.nio.charset.StandardCharsets;

/**
 * Browsers send characters such as {@code |}, {@code ^} or a space in a query
 * without encoding them ({@code ?additionalClaims=roles|App.Admin}), and
 * {@link URI#create} rejects them. They are percent-encoded here; escapes
 * that are already valid are kept as they are.
 */
public final class Urls {

    private static final String HEX = "0123456789ABCDEF";
    private static final String ALLOWED = "-._~:/?#@!$&'()*+,;=";

    private Urls() {
    }

    public static URI parse(String url) {
        return URI.create(encodeIllegal(url.trim()));
    }

    static String encodeIllegal(String url) {
        StringBuilder out = null;
        int hostEnd = hostEnd(url);
        for (int i = 0; i < url.length(); i++) {
            char c = url.charAt(i);
            boolean keep = isAllowed(c) || (c == '%' && isEscape(url, i))
                    || (i < hostEnd && (c == '[' || c == ']'));
            if (keep) {
                if (out != null) {
                    out.append(c);
                }
                continue;
            }
            if (out == null) {
                out = new StringBuilder(url.length() + 16).append(url, 0, i);
            }
            int end = Character.isHighSurrogate(c) && i + 1 < url.length() ? i + 2 : i + 1;
            for (byte b : url.substring(i, end).getBytes(StandardCharsets.UTF_8)) {
                out.append('%').append(HEX.charAt((b >> 4) & 0xF)).append(HEX.charAt(b & 0xF));
            }
            i = end - 1;
        }
        return out == null ? url : out.toString();
    }

    /** Brackets are legal only around an IPv6 host, so they are kept up to the end of the authority. */
    private static int hostEnd(String url) {
        int scheme = url.indexOf("://");
        if (scheme < 0) {
            return 0;
        }
        int end = url.length();
        for (char stop : new char[] {'/', '?', '#'}) {
            int at = url.indexOf(stop, scheme + 3);
            if (at >= 0 && at < end) {
                end = at;
            }
        }
        return end;
    }

    private static boolean isAllowed(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                || ALLOWED.indexOf(c) >= 0;
    }

    private static boolean isEscape(String url, int at) {
        return at + 2 < url.length() && HEX.indexOf(Character.toUpperCase(url.charAt(at + 1))) >= 0
                && HEX.indexOf(Character.toUpperCase(url.charAt(at + 2))) >= 0;
    }
}
