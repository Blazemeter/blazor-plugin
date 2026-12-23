package com.blazemeter.jmeter.blazor.client;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Replay has no sign-in cookie, so a site behind single sign-on redirects
 * Connect to its identity provider. Connect stops there instead of
 * negotiating with the identity provider.
 */
class SignInRedirectTest {

    private final List<HttpServer> servers = new CopyOnWriteArrayList<>();
    private final List<String> otherHostRequests = new CopyOnWriteArrayList<>();

    @AfterEach
    void stop() {
        servers.forEach(server -> server.stop(0));
    }

    @Test
    void redirectToSignInOnAnotherHostFailsConnect() throws Exception {
        HttpServer identity = start(exchange -> {
            otherHostRequests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI());
            if (exchange.getRequestURI().getPath().startsWith("/tenant/")) {
                respond(exchange, 200, "<html><head><title>Sign in to your account</title></head><body></body></html>");
            } else {
                respond(exchange, 404, "");
            }
        });
        String authorize = origin(identity) + "/tenant/oauth2/v2.0/authorize";
        HttpServer app = start(exchange -> redirect(exchange, authorize + "?client_id=app&state=" + "s".repeat(600)));

        BlazorSession session = new BlazorSession(5_000);
        try {
            BlazorException failure = assertThrows(BlazorException.class, () -> session.open(origin(app) + "/"));
            assertTrue(failure.getMessage().startsWith("Connect was redirected to sign-in at " + authorize + "."),
                    failure.getMessage());
            assertFalse(failure.getMessage().contains("state="), failure.getMessage());
            assertTrue(failure.getMessage().length() < 200, failure.getMessage());
            assertTrue(failure.transcript().contains("server roots 0"), failure.report());
            assertFalse(otherHostRequests.stream().anyMatch(request -> request.contains("_blazor")),
                    otherHostRequests.toString());
        } finally {
            session.close();
        }
    }

    @Test
    void redirectToBlazorOnAnotherOriginIsFollowed() throws Exception {
        HttpServer secure = start(exchange -> {
            otherHostRequests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI());
            if ("/".equals(exchange.getRequestURI().getPath())) {
                respond(exchange, 200, "<html><head><base href=\"/\"></head><body>"
                        + "<!--Blazor:{\"type\":\"server\",\"sequence\":0,\"descriptor\":\"d\"}--></body></html>");
            } else {
                respond(exchange, 404, "");
            }
        });
        HttpServer app = start(exchange -> redirect(exchange, origin(secure) + "/"));

        BlazorSession session = new BlazorSession(5_000);
        try {
            BlazorException failure = assertThrows(BlazorException.class, () -> session.open(origin(app) + "/"));
            assertTrue(failure.getMessage().startsWith("negotiate request returned HTTP 404"), failure.getMessage());
            assertTrue(otherHostRequests.contains("POST /_blazor/negotiate?negotiateVersion=1"),
                    otherHostRequests.toString());
        } finally {
            session.close();
        }
    }

    @Test
    void loginFormOnTheSameHostFailsConnectAtNegotiate() throws Exception {
        HttpServer app = start(exchange -> {
            String path = exchange.getRequestURI().getPath();
            if ("/Account/Login".equals(path)) {
                respond(exchange, 200, "<html><head><base href=\"/\"></head><body><form method=\"post\"></form></body></html>");
            } else {
                redirect(exchange, "/Account/Login?ReturnUrl=" + path);
            }
        });

        BlazorSession session = new BlazorSession(5_000);
        try {
            BlazorException failure = assertThrows(BlazorException.class, () -> session.open(origin(app) + "/users"));
            assertTrue(failure.getMessage().startsWith(
                    "Connect was redirected to sign-in at " + origin(app) + "/Account/Login."), failure.getMessage());
            assertTrue(failure.getMessage().contains("HTTP Cookie Manager"), failure.getMessage());
        } finally {
            session.close();
        }
    }

    @Test
    void hubThatRefusesTheConnectionAsksForSignIn() throws Exception {
        HttpServer app = start(exchange -> {
            if (exchange.getRequestURI().getPath().endsWith("/_blazor/negotiate")) {
                exchange.getResponseHeaders().add("WWW-Authenticate", "Bearer");
                respond(exchange, 401, "");
            } else {
                respond(exchange, 200, "<html><head><base href=\"/\"></head><body>"
                        + "<!--Blazor:{\"type\":\"server\",\"sequence\":0,\"descriptor\":\"d\"}--></body></html>");
            }
        });

        BlazorSession session = new BlazorSession(5_000);
        try {
            BlazorException failure = assertThrows(BlazorException.class, () -> session.open(origin(app) + "/"));
            assertTrue(failure.getMessage().startsWith("Connect needs sign-in: the Blazor hub answered HTTP 401."),
                    failure.getMessage());
        } finally {
            session.close();
        }
    }

    private HttpServer start(Handler handler) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                handler.handle(exchange);
            }
        });
        server.start();
        servers.add(server);
        return server;
    }

    private static String origin(HttpServer server) {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static void redirect(HttpExchange exchange, String location) throws IOException {
        exchange.getResponseHeaders().add("Location", location);
        exchange.getResponseHeaders().add("Connection", "close");
        exchange.sendResponseHeaders(302, -1);
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "text/html");
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        }
    }

    private interface Handler {
        void handle(HttpExchange exchange) throws IOException;
    }
}
