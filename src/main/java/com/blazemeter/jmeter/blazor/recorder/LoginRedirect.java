package com.blazemeter.jmeter.blazor.recorder;

import com.blazemeter.jmeter.blazor.protocol.Urls;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Finds the URL a recorded Connect has to start from when the Blazor page
 * was reached through a sign-in shortcut such as
 * {@code GET /FakeLogin -> 302 Set-Cookie -> GET / -> Blazor page}.
 *
 * <p>Only top-level document navigations are followed; resources, fetch/XHR
 * calls and enhanced navigation are ignored, and no HTTP request becomes a
 * sampler. The chain start is used only when every hop is a GET on the
 * page's origin and at least one redirect set a cookie. Anything else, for
 * example an identity provider on another host or a form post callback,
 * leaves Connect on the page itself.
 */
final class LoginRedirect {

    private String start;
    private String expected;
    private boolean replayable;
    private final List<String> cookies = new ArrayList<>();
    private String page;
    private String entry;
    private List<String> entryCookies = List.of();

    /**
     * Called for every completed request the proxy forwards.
     *
     * @param url        absolute URL as the browser sent it
     * @param blazorPage whether the response is a full Blazor Server page
     */
    synchronized void observe(String method, String url, List<String> requestHeaders, String status,
            List<String> responseHeaders, boolean blazorPage) {
        if (!isNavigation(requestHeaders)) {
            return;
        }
        if (expected == null || !sameUrl(url, expected)) {
            start = url;
            replayable = true;
            cookies.clear();
        }
        expected = null;
        if (!"GET".equalsIgnoreCase(method) || !sameOrigin(url, start)) {
            replayable = false;
        }
        int code = statusCode(status);
        String location = header(responseHeaders, "Location");
        if (code >= 300 && code < 400 && location != null) {
            cookies.addAll(cookieNames(responseHeaders));
            expected = resolve(url, location);
            return;
        }
        if (code == 200 && blazorPage) {
            page = url;
            boolean redirected = !sameUrl(start, url);
            entry = replayable && redirected && !cookies.isEmpty() ? start : null;
            entryCookies = List.copyOf(cookies);
        }
    }

    /** Where Connect for {@code pageUrl} starts, or {@code pageUrl} when it needs no redirect. */
    synchronized String entryFor(String pageUrl) {
        return entry != null && sameUrl(page, pageUrl) ? entry : pageUrl;
    }

    /** Names of the cookies the redirects to {@code pageUrl} set. */
    synchronized List<String> cookiesFor(String pageUrl) {
        return entry != null && sameUrl(page, pageUrl) ? entryCookies : List.of();
    }

    /**
     * {@code Sec-Fetch-Mode: navigate} marks a top-level or frame navigation.
     * Clients without fetch metadata are judged by an HTML Accept header.
     */
    static boolean isNavigation(List<String> requestHeaders) {
        if (header(requestHeaders, "Upgrade") != null) {
            return false;
        }
        String mode = header(requestHeaders, "Sec-Fetch-Mode");
        if (mode != null) {
            String dest = header(requestHeaders, "Sec-Fetch-Dest");
            return "navigate".equalsIgnoreCase(mode) && (dest == null || "document".equalsIgnoreCase(dest));
        }
        String accept = header(requestHeaders, "Accept");
        return accept != null && accept.contains("text/html") && !accept.contains("blazor-enhanced-nav");
    }

    private static List<String> cookieNames(List<String> responseHeaders) {
        List<String> names = new ArrayList<>();
        String prefix = "set-cookie:";
        for (String header : responseHeaders) {
            if (!header.toLowerCase(Locale.ROOT).startsWith(prefix)) {
                continue;
            }
            String pair = header.substring(prefix.length()).trim();
            int equals = pair.indexOf('=');
            if (equals > 0) {
                names.add(pair.substring(0, equals).trim());
            }
        }
        return names;
    }

    private static int statusCode(String status) {
        if (status == null) {
            return -1;
        }
        String[] parts = status.split(" ", 3);
        try {
            return parts.length > 1 ? Integer.parseInt(parts[1]) : -1;
        } catch (NumberFormatException ex) {
            return -1;
        }
    }

    private static String resolve(String base, String location) {
        try {
            return Urls.parse(base).resolve(Urls.parse(location)).toString();
        } catch (IllegalArgumentException ex) {
            return location;
        }
    }

    private static boolean sameOrigin(String left, String right) {
        try {
            URI a = Urls.parse(left);
            URI b = Urls.parse(right);
            return a.getScheme() != null && a.getScheme().equalsIgnoreCase(b.getScheme())
                    && a.getRawAuthority() != null && a.getRawAuthority().equalsIgnoreCase(b.getRawAuthority());
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private static boolean sameUrl(String left, String right) {
        if (left == null || right == null) {
            return false;
        }
        try {
            URI a = Urls.parse(left);
            URI b = Urls.parse(right);
            return sameOrigin(left, right) && path(a).equals(path(b))
                    && String.valueOf(a.getRawQuery()).equals(String.valueOf(b.getRawQuery()));
        } catch (IllegalArgumentException ex) {
            return left.equals(right);
        }
    }

    private static String path(URI uri) {
        String path = uri.getRawPath();
        return path == null || path.isEmpty() ? "/" : path;
    }

    private static String header(List<String> headers, String name) {
        String prefix = name.toLowerCase(Locale.ROOT) + ":";
        for (String header : headers) {
            if (header.toLowerCase(Locale.ROOT).startsWith(prefix)) {
                return header.substring(prefix.length()).trim();
            }
        }
        return null;
    }
}
