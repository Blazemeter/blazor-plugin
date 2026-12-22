package com.blazemeter.jmeter.blazor;

import com.blazemeter.jmeter.blazor.client.CookieJar;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import org.apache.jmeter.protocol.http.control.CookieManager;

/**
 * Backs a Blazor session with the thread's HTTP Cookie Manager, so domain,
 * path, secure and expiry rules are JMeter's own.
 */
final class JMeterCookieJar implements CookieJar {

    private final CookieManager manager;

    JMeterCookieJar(CookieManager manager) {
        this.manager = manager;
    }

    @Override
    public String header(URI uri) {
        URL url = url(uri);
        if (url == null) {
            return "";
        }
        String header = manager.getCookieHeaderForURL(url);
        return header == null ? "" : header;
    }

    @Override
    public void store(URI uri, String setCookie) {
        URL url = url(uri);
        if (url != null) {
            manager.addCookieFromHeader(setCookie, url);
        }
    }

    /** {@link URL} has no handler for {@code ws}/{@code wss}; their cookies are the http/https ones. */
    private static URL url(URI uri) {
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(java.util.Locale.ROOT);
        String http = switch (scheme) {
            case "ws" -> "http";
            case "wss" -> "https";
            default -> scheme;
        };
        String path = uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
        try {
            return URI.create(http + "://" + uri.getRawAuthority() + path).toURL();
        } catch (MalformedURLException | IllegalArgumentException ex) {
            return null;
        }
    }
}
