package com.blazemeter.jmeter.blazor.recorder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A sign-in shortcut that redirects with a cookie, recorded through the proxy
 * with the raw {@code |} browsers leave in the query.
 */
class RecordingLoginRedirectTest {

    @TempDir
    Path temp;

    @Test
    void connectIsRecordedAtTheLoginUrlThatLedToTheBlazorPage() throws Exception {
        ServerSocket origin = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        origin.setSoTimeout(15_000);
        List<String> served = new CopyOnWriteArrayList<>();
        Thread server = new Thread(() -> answer(origin, served), "blazor-login-origin");
        server.setDaemon(true);
        server.start();

        RecordingProxy proxy = new RecordingProxy();
        proxy.setCertificateDirectory(temp);
        List<RecordedStep> live = new CopyOnWriteArrayList<>();
        proxy.setStepListener(live::add);
        proxy.start(0);
        String app = "http://127.0.0.1:" + origin.getLocalPort();
        String fakeLogin = app + "/FakeLogin?additionalClaims=roles|App.Admin";
        try {
            String login = exchange(proxy, "GET " + fakeLogin + " HTTP/1.1\r\nHost: 127.0.0.1\r\n"
                    + "Sec-Fetch-Mode: navigate\r\nSec-Fetch-Dest: document\r\n\r\n");
            assertTrue(login.startsWith("HTTP/1.1 302"), login);
            String page = exchange(proxy, "GET " + app + "/ HTTP/1.1\r\nHost: 127.0.0.1\r\n"
                    + "Sec-Fetch-Mode: navigate\r\nSec-Fetch-Dest: document\r\nCookie: auth=1\r\n\r\n");
            assertTrue(page.startsWith("HTTP/1.1 200"), page);
            try (Socket circuit = new Socket("127.0.0.1", proxy.port())) {
                circuit.setSoTimeout(15_000);
                OutputStream out = circuit.getOutputStream();
                out.write(("GET " + app + "/_blazor?id=abc HTTP/1.1\r\nHost: 127.0.0.1\r\n"
                        + "Upgrade: websocket\r\nConnection: Upgrade\r\n"
                        + "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\n\r\n")
                        .getBytes(StandardCharsets.US_ASCII));
                out.flush();
                assertTrue(readHeaders(circuit.getInputStream()).contains(" 101 "));
                long deadline = System.currentTimeMillis() + 4000;
                while (System.currentTimeMillis() < deadline && live.isEmpty()) {
                    Thread.sleep(50);
                }
            }
            RecordedStep connect = live.get(0);
            assertEquals(RecordedStep.Kind.CONNECT, connect.kind());
            assertEquals(fakeLogin, connect.value());
            assertTrue(served.get(0).startsWith("GET /FakeLogin?additionalClaims=roles%7CApp.Admin "), served.toString());
            assertTrue(proxy.seenRequests().stream().anyMatch(line -> line.startsWith("Connect starts at " + fakeLogin)),
                    proxy.seenRequests().toString());
        } finally {
            proxy.stop();
            origin.close();
        }
    }

    private static String exchange(RecordingProxy proxy, String request) throws Exception {
        try (Socket socket = new Socket("127.0.0.1", proxy.port())) {
            socket.setSoTimeout(15_000);
            socket.getOutputStream().write(request.getBytes(StandardCharsets.UTF_8));
            socket.getOutputStream().flush();
            return new String(socket.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1);
        }
    }

    private static void answer(ServerSocket origin, List<String> served) {
        while (!origin.isClosed()) {
            try (Socket socket = origin.accept()) {
                socket.setSoTimeout(15_000);
                String request = readHeaders(socket.getInputStream());
                served.add(request);
                OutputStream out = socket.getOutputStream();
                if (request.contains("Upgrade: websocket")) {
                    out.write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n\r\n"
                            .getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                    Thread.sleep(1500);
                    continue;
                }
                if (request.startsWith("GET /FakeLogin")) {
                    out.write(("HTTP/1.1 302 Found\r\nLocation: /\r\nSet-Cookie: auth=1; path=/; httponly\r\n"
                            + "Content-Length: 0\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                    continue;
                }
                byte[] body = "<html><!--Blazor:{}--></html>".getBytes(StandardCharsets.UTF_8);
                out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: " + body.length
                        + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                out.write(body);
                out.flush();
            } catch (Exception ignored) {
                // Accept timed out or the test closed the socket.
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
