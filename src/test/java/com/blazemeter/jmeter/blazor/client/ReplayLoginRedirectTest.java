package com.blazemeter.jmeter.blazor.client;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

/**
 * Connect at a sign-in shortcut: the cookie set on its redirect must reach
 * the page, negotiate and the WebSocket upgrade. The server refuses the
 * upgrade so the test ends right after it sees the cookie there.
 */
class ReplayLoginRedirectTest {

    private static final String COOKIE = "Cookie: .AspNetCore.Cookies=signed-in";

    @Test
    void cookieFromTheLoginRedirectIsSentOnEveryLaterRequest() throws Exception {
        ServerSocket server = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        server.setSoTimeout(15_000);
        List<String> served = new CopyOnWriteArrayList<>();
        Thread thread = new Thread(() -> serve(server, served), "blazor-login-replay");
        thread.setDaemon(true);
        thread.start();
        BlazorSession session = new BlazorSession(8_000);
        try {
            String url = "http://127.0.0.1:" + server.getLocalPort() + "/FakeLogin?additionalClaims=roles|App.Admin";
            BlazorException failure = assertThrows(BlazorException.class, () -> session.open(url));
            String transcript = failure.transcript();
            assertTrue(transcript.contains("-> 302 http://127.0.0.1:" + server.getLocalPort()
                    + "/, sets cookie .AspNetCore.Cookies"), failure.report());
            assertTrue(transcript.contains("WebSocket ws://"), failure.report());
            assertTrue(served.stream().anyMatch(r -> r.startsWith("GET /FakeLogin?additionalClaims=roles%7CApp.Admin ")),
                    served.toString());
            assertTrue(served.stream().anyMatch(r -> r.startsWith("GET /_blazor?id=") && r.contains(COOKIE)),
                    served.toString());
        } finally {
            session.close();
            server.close();
        }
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
                boolean signedIn = request.contains(COOKIE);
                int status;
                String extra = "";
                String type = "text/plain";
                byte[] body = new byte[0];
                if (request.startsWith("GET /FakeLogin")) {
                    status = 302;
                    extra = "Location: /\r\nSet-Cookie: .AspNetCore.Cookies=signed-in; path=/; samesite=lax; httponly\r\n";
                } else if (!signedIn) {
                    status = 401;
                } else if (request.startsWith("GET / ")) {
                    status = 200;
                    type = "text/html";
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
