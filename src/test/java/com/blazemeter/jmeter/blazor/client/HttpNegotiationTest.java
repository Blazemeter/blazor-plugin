package com.blazemeter.jmeter.blazor.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import org.eclipse.jetty.client.HttpClient;
import org.eclipse.jetty.client.Origin;
import org.eclipse.jetty.client.Request;
import org.eclipse.jetty.http.HttpVersion;
import org.junit.jupiter.api.Test;

/**
 * TLS offers HTTP/2 and HTTP/1.1. Clear-text starts on h2c; a failed
 * attempt is retried as HTTP/1.1 by the session. On TLS only an HTTP/2
 * protocol error is retried, since that is how an HTTP/1.1-only server
 * that ignores ALPN shows up.
 */
class HttpNegotiationTest {

    private static final HttpClient CLIENT = new HttpClient();

    @Test
    void tlsOffersHttp2ThenHttp1() throws Exception {
        Origin.Protocol protocol = BlazorSession.originFor("https://app.example/").getProtocol();
        assertTrue(protocol.isNegotiate(), protocol.toString());
        assertEquals(List.of("h2", "http/1.1"), protocol.getProtocols());
    }

    @Test
    void secureWebSocketOffersTheSameNegotiation() throws Exception {
        Origin.Protocol protocol = BlazorSession.originFor("wss://app.example/_blazor").getProtocol();
        assertTrue(protocol.isNegotiate(), protocol.toString());
        assertEquals(List.of("h2", "http/1.1"), protocol.getProtocols());
    }

    @Test
    void clearTextStartsOnHttp2() throws Exception {
        Origin.Protocol page = BlazorSession.originFor("http://app.example/").getProtocol();
        assertFalse(page.isNegotiate(), page.toString());
        assertEquals(List.of("h2c"), page.getProtocols());

        Origin.Protocol socket = BlazorSession.originFor("ws://app.example/_blazor").getProtocol();
        assertFalse(socket.isNegotiate(), socket.toString());
        assertEquals(List.of("h2c"), socket.getProtocols());
    }

    @Test
    void tlsFallsBackWhenHttp1ReplyBreaksHttp2Framing() {
        Request https = CLIENT.newRequest("https://localhost:7121/");
        assertTrue(BlazorSession.canFallback(https, new IOException("frame_size_error/invalid_frame_length")));
        assertTrue(BlazorSession.canFallback(https,
                new ExecutionException(new IOException("protocol_error/invalid_preface"))));
    }

    @Test
    void tlsKeepsHttp2WhenTheFailureIsNotAProtocolMismatch() {
        Request https = CLIENT.newRequest("https://localhost:7121/");
        assertFalse(BlazorSession.canFallback(https, new TimeoutException()));
        assertFalse(BlazorSession.canFallback(https, new ConnectException("Connection refused")));
    }

    @Test
    void clearTextFallsBackOnAnyFailure() {
        Request http = CLIENT.newRequest("http://localhost:5019/");
        assertTrue(BlazorSession.canFallback(http, new IOException("Connection reset")));
    }

    @Test
    void untrustedSiteIsRememberedOncePerAuthority() {
        URI page = URI.create("https://untrusted.example/");
        assertFalse(BlazorSession.untrusted(page));
        assertTrue(BlazorSession.rememberUntrusted(page));
        assertFalse(BlazorSession.rememberUntrusted(URI.create("https://untrusted.example:443/other")));
        assertTrue(BlazorSession.untrusted(URI.create("wss://untrusted.example/_blazor")));
        assertFalse(BlazorSession.untrusted(URI.create("https://untrusted.example:8443/")));
    }

    @Test
    void explicitHttp1IsNotRetried() {
        Request http1 = CLIENT.newRequest("https://localhost:7121/").version(HttpVersion.HTTP_1_1);
        assertFalse(BlazorSession.canFallback(http1, new IOException("frame_size_error/invalid_frame_length")));
    }
}
