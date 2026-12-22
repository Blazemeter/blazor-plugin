package com.blazemeter.jmeter.blazor.recorder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class LoginRedirectTest {

    private static final String APP = "https://localhost:7121";
    private static final String FAKE_LOGIN = APP + "/FakeLogin?additionalClaims=roles|App.Admin";
    private static final List<String> NAVIGATE = List.of("Sec-Fetch-Mode: navigate", "Sec-Fetch-Dest: document");
    private static final List<String> FETCH = List.of("Sec-Fetch-Mode: cors", "Sec-Fetch-Dest: empty");
    private static final List<String> BLAZOR_HTML = List.of("Content-Type: text/html");

    private final LoginRedirect login = new LoginRedirect();

    @Test
    void cookieSettingRedirectToTheBlazorPageStartsConnectAtTheLoginUrl() {
        login.observe("GET", FAKE_LOGIN, NAVIGATE, "HTTP/1.1 302 Found",
                List.of("Location: /", "Set-Cookie: .AspNetCore.Cookies=chunks-2; path=/; secure; httponly"), false);
        login.observe("GET", APP + "/", NAVIGATE, "HTTP/1.1 200 OK", BLAZOR_HTML, true);

        assertEquals(FAKE_LOGIN, login.entryFor(APP + "/"));
        assertEquals(List.of(".AspNetCore.Cookies"), login.cookiesFor(APP + "/"));
    }

    @Test
    void redirectWithoutCookieKeepsConnectOnThePage() {
        login.observe("GET", APP + "/", NAVIGATE, "HTTP/1.1 302 Found", List.of("Location: /home"), false);
        login.observe("GET", APP + "/home", NAVIGATE, "HTTP/1.1 200 OK",
                List.of("Content-Type: text/html", "Set-Cookie: .AspNetCore.Antiforgery.x=y; path=/"), true);

        assertEquals(APP + "/home", login.entryFor(APP + "/home"));
    }

    @Test
    void identityProviderOnAnotherHostKeepsConnectOnThePage() {
        login.observe("GET", APP + "/", NAVIGATE, "HTTP/1.1 302 Found",
                List.of("Location: https://login.microsoftonline.com/tenant/authorize?x=1",
                        "Set-Cookie: .AspNetCore.Correlation.abc=N; path=/signin-oidc"), false);
        login.observe("GET", "https://login.microsoftonline.com/tenant/authorize?x=1", NAVIGATE,
                "HTTP/1.1 302 Found", List.of("Location: " + APP + "/", "Set-Cookie: ESTSAUTH=t"), false);
        login.observe("GET", APP + "/", NAVIGATE, "HTTP/1.1 200 OK", BLAZOR_HTML, true);

        assertEquals(APP + "/", login.entryFor(APP + "/"));
    }

    @Test
    void formPostCallbackKeepsConnectOnThePage() {
        login.observe("POST", APP + "/signin-oidc", NAVIGATE, "HTTP/1.1 302 Found",
                List.of("Location: /", "Set-Cookie: .AspNetCore.Cookies=t; path=/"), false);
        login.observe("GET", APP + "/", NAVIGATE, "HTTP/1.1 200 OK", BLAZOR_HTML, true);

        assertEquals(APP + "/", login.entryFor(APP + "/"));
    }

    @Test
    void fetchAndXhrRedirectsAreIgnored() {
        login.observe("GET", APP + "/api/session", FETCH, "HTTP/1.1 302 Found",
                List.of("Location: /", "Set-Cookie: s=1"), false);
        login.observe("GET", APP + "/", NAVIGATE, "HTTP/1.1 200 OK", BLAZOR_HTML, true);

        assertEquals(APP + "/", login.entryFor(APP + "/"));
    }

    @Test
    void resourcesBetweenHopsDoNotBreakTheChainButAnotherNavigationDoes() {
        login.observe("GET", FAKE_LOGIN, NAVIGATE, "HTTP/1.1 302 Found",
                List.of("Location: /", "Set-Cookie: auth=1"), false);
        login.observe("GET", APP + "/favicon.ico", List.of("Sec-Fetch-Mode: no-cors", "Sec-Fetch-Dest: image"),
                "HTTP/1.1 200 OK", List.of("Content-Type: image/x-icon"), false);
        login.observe("GET", APP + "/", NAVIGATE, "HTTP/1.1 200 OK", BLAZOR_HTML, true);
        assertEquals(FAKE_LOGIN, login.entryFor(APP + "/"));

        login.observe("GET", APP + "/reports", NAVIGATE, "HTTP/1.1 200 OK", BLAZOR_HTML, true);
        assertEquals(APP + "/reports", login.entryFor(APP + "/reports"));
        assertEquals(APP + "/", login.entryFor(APP + "/"));
    }

    @Test
    void navigationIsDetectedWithOrWithoutFetchMetadata() {
        assertTrue(LoginRedirect.isNavigation(NAVIGATE));
        assertTrue(LoginRedirect.isNavigation(List.of("Accept: text/html,application/xhtml+xml")));
        assertFalse(LoginRedirect.isNavigation(List.of("Sec-Fetch-Mode: navigate", "Sec-Fetch-Dest: iframe")));
        assertFalse(LoginRedirect.isNavigation(List.of("Accept: text/html; blazor-enhanced-nav=on")));
        assertFalse(LoginRedirect.isNavigation(List.of("Upgrade: websocket", "Accept: text/html")));
    }
}
