package com.blazemeter.jmeter.blazor;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.apache.jmeter.protocol.http.control.CookieManager;
import org.apache.jmeter.samplers.SampleResult;
import org.junit.jupiter.api.Test;

/**
 * A login done by HTTP samplers leaves its cookie in the HTTP Cookie Manager.
 * Connect must send it on the page, negotiate and the WebSocket upgrade, and
 * cookies the app sets during Connect must land back in the manager.
 */
class CookieManagerTest {

    private static final String AUTH = ".AspNetCore.Cookies=from-http-login";

    @Test
    void connectUsesAndUpdatesTheCookieManagerInScope() throws Exception {
        ServerSocket server = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        server.setSoTimeout(15_000);
        List<String> served = new CopyOnWriteArrayList<>();
        Thread thread = new Thread(() -> serve(server, served), "blazor-cookie-manager");
        thread.setDaemon(true);
        thread.start();
        String app = "http://127.0.0.1:" + server.getLocalPort();
        CookieManager manager = new CookieManager();
        manager.testStarted();
        manager.addCookieFromHeader(AUTH + "; path=/; httponly", URI.create(app + "/Account/Login").toURL());

        BlazorSampler sampler = new BlazorSampler();
        sampler.setAction(BlazorSampler.CONNECT);
        sampler.setServerUrl(app + "/");
        sampler.setTimeout("8000");
        sampler.addTestElement(manager);
        try {
            SampleResult result = sampler.sample(null);
            String transcript = new String(result.getResponseData(), StandardCharsets.UTF_8);
            assertFalse(result.isSuccessful(), "the stub refuses the upgrade");
            assertTrue(transcript.contains("Cookies from the HTTP Cookie Manager: .AspNetCore.Cookies"), transcript);
            assertTrue(served.stream().anyMatch(r -> r.startsWith("GET / ") && r.contains(AUTH)), served.toString());
            assertTrue(served.stream().anyMatch(r -> r.startsWith("POST /_blazor/negotiate") && r.contains(AUTH)),
                    served.toString());
            assertTrue(served.stream().anyMatch(r -> r.startsWith("GET /_blazor?id=") && r.contains(AUTH)),
                    served.toString());
            String later = manager.getCookieHeaderForURL(URI.create(app + "/api/orders").toURL());
            assertTrue(later.contains("ui-theme=dark") && later.contains(AUTH), later);
        } finally {
            server.close();
        }
    }

    @Test
    void managerIsDroppedWhenJMeterClearsTheSamplerChildren() {
        BlazorSampler sampler = new BlazorSampler();
        CookieManager manager = new CookieManager();
        sampler.addTestElement(manager);
        assertSame(manager, sampler.cookieManager());
        sampler.clearTestElementChildren();
        assertNull(sampler.cookieManager());
    }

    @Test
    void webSocketUrlsUseTheHttpCookies() throws Exception {
        CookieManager manager = new CookieManager();
        manager.testStarted();
        manager.addCookieFromHeader("a=1; path=/; secure", URI.create("https://app.example/").toURL());
        JMeterCookieJar jar = new JMeterCookieJar(manager);
        assertTrue(jar.header(URI.create("wss://app.example/_blazor?id=x")).contains("a=1"));
        assertFalse(jar.header(URI.create("ws://app.example/_blazor?id=x")).contains("a=1"));
    }

    private static void serve(ServerSocket server, List<String> served) {
        while (!server.isClosed()) {
            try (Socket socket = server.accept()) {
                socket.setSoTimeout(8_000);
                String request = readHeaders(socket.getInputStream());
                if (request.startsWith("PRI ")) {
                    continue;
                }
                served.add(request);
                int status;
                String extra = "";
                String type = "text/plain";
                byte[] body = new byte[0];
                if (!request.contains(AUTH)) {
                    status = 401;
                } else if (request.startsWith("GET / ")) {
                    status = 200;
                    type = "text/html";
                    extra = "Set-Cookie: ui-theme=dark; path=/\r\n";
                    body = "<html><head><base href=\"/\"></head><body></body></html>".getBytes(StandardCharsets.UTF_8);
                } else if (request.startsWith("POST /_blazor/negotiate")) {
                    status = 200;
                    type = "application/json";
                    body = "{\"connectionToken\":\"abc\",\"availableTransports\":[{\"transport\":\"WebSockets\"}]}"
                            .getBytes(StandardCharsets.UTF_8);
                } else {
                    status = request.startsWith("GET /_blazor?id=") ? 400 : 404;
                }
                OutputStream out = socket.getOutputStream();
                out.write(("HTTP/1.1 " + status + " X\r\n" + extra + "Content-Type: " + type + "\r\nContent-Length: "
                        + body.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                out.write(body);
                out.flush();
            } catch (Exception ignored) {
                // Accept timed out or the session hung up.
            }
        }
    }

    private static String readHeaders(InputStream in) throws Exception {
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        int matched = 0;
        while (matched < 4) {
            int bite = in.read();
            if (bite < 0) {
                break;
            }
            raw.write(bite);
            if ((matched == 0 || matched == 2) && bite == '\r') {
                matched++;
            } else if ((matched == 1 || matched == 3) && bite == '\n') {
                matched++;
            } else {
                matched = bite == '\r' ? 1 : 0;
            }
        }
        return raw.toString(StandardCharsets.US_ASCII);
    }
}
