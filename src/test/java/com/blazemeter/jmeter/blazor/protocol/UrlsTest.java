package com.blazemeter.jmeter.blazor.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.net.URI;
import org.junit.jupiter.api.Test;

class UrlsTest {

    @Test
    void pipeInQueryIsEncoded() {
        URI uri = Urls.parse("https://localhost:7121/FakeLogin?additionalClaims=roles|App.Admin");
        assertEquals("additionalClaims=roles%7CApp.Admin", uri.getRawQuery());
        assertEquals("additionalClaims=roles|App.Admin", uri.getQuery());
        assertEquals("/FakeLogin", uri.getRawPath());
    }

    @Test
    void validEscapesAreKept() {
        assertEquals("https://app/a%20b?x=%7C", Urls.parse("https://app/a%20b?x=%7C").toString());
    }

    @Test
    void strayPercentSpaceAndUnicodeAreEncoded() {
        assertEquals("https://app/x?q=100%25%20off&n=%C3%B1", Urls.parse("https://app/x?q=100% off&n=ñ").toString());
    }

    @Test
    void legalUrlIsUnchanged() {
        String url = "https://app.example:8443/users/7?tab=roles&a=b#top";
        assertEquals(url, Urls.parse(url).toString());
    }

    @Test
    void bracketsAreKeptOnlyAroundAnIpv6Host() {
        assertEquals("http://[::1]:5000/x?ids=%5B1%5D", Urls.parse("http://[::1]:5000/x?ids=[1]").toString());
    }
}
