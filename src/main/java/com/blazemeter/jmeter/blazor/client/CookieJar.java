package com.blazemeter.jmeter.blazor.client;

import java.net.URI;

/**
 * Cookies a session shares with the rest of the test, such as JMeter's HTTP
 * Cookie Manager. A login done by HTTP samplers is then sent with the page,
 * negotiate and the circuit WebSocket, and cookies the app sets during the
 * circuit are visible to later HTTP samplers.
 */
public interface CookieJar {

    /** {@code Cookie} header value for {@code uri}, or empty. */
    String header(URI uri);

    /** Stores one {@code Set-Cookie} value received from {@code uri}. */
    void store(URI uri, String setCookie);
}
