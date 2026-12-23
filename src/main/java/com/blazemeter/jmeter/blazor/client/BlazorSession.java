package com.blazemeter.jmeter.blazor.client;

import com.blazemeter.jmeter.blazor.protocol.BlazorPack;
import com.blazemeter.jmeter.blazor.protocol.Json;
import com.blazemeter.jmeter.blazor.protocol.PageDocument;
import com.blazemeter.jmeter.blazor.protocol.PageDocument.Marker;
import com.blazemeter.jmeter.blazor.protocol.Urls;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.zip.GZIPInputStream;
import org.eclipse.jetty.client.BytesRequestContent;
import org.eclipse.jetty.client.CompletableResponseListener;
import org.eclipse.jetty.client.ContentResponse;
import org.eclipse.jetty.client.HttpClient;
import org.eclipse.jetty.client.HttpProxy;
import org.eclipse.jetty.client.Origin;
import org.eclipse.jetty.client.Request;
import org.eclipse.jetty.client.transport.HttpClientConnectionFactory;
import org.eclipse.jetty.client.transport.HttpClientTransportDynamic;
import org.eclipse.jetty.client.transport.HttpRequest;
import org.eclipse.jetty.http.HttpCookieStore;
import org.eclipse.jetty.http.HttpField;
import org.eclipse.jetty.http.HttpFields;
import org.eclipse.jetty.http.HttpHeader;
import org.eclipse.jetty.http.HttpMethod;
import org.eclipse.jetty.http.HttpScheme;
import org.eclipse.jetty.http.HttpVersion;
import org.eclipse.jetty.http2.client.HTTP2Client;
import org.eclipse.jetty.http2.client.transport.ClientConnectionFactoryOverHTTP2;
import org.eclipse.jetty.io.ClientConnector;
import org.eclipse.jetty.util.ssl.SslContextFactory;
import org.eclipse.jetty.websocket.api.Callback;
import org.eclipse.jetty.util.thread.QueuedThreadPool;
import org.eclipse.jetty.util.thread.ScheduledExecutorScheduler;
import org.eclipse.jetty.websocket.api.Session;
import org.eclipse.jetty.websocket.api.StatusCode;
import org.eclipse.jetty.websocket.client.ClientUpgradeRequest;
import org.eclipse.jetty.websocket.client.WebSocketClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One Blazor Server circuit. The browser sequence this follows is:
 * load the page, negotiate, open the websocket, handshake blazorpack,
 * {@code StartCircuit}, then {@code UpdateRootComponents} from the markers
 * in the HTML. Later navigations send {@code OnLocationChanged} and a fresh
 * root-component batch parsed from the enhanced-navigation response.
 * Render batches and JS calls are acknowledged so the circuit stays open.
 * HTTP and the WebSocket are Jetty 12. HTTP/2 is offered first. TLS
 * negotiates with ALPN and falls back to HTTP/1.1, including the socket
 * when the server does not allow a WebSocket on HTTP/2. A certificate that
 * is not in the Java trust store is accepted, which is how a local
 * development site replays; later circuits to that site skip the failed
 * handshake and share one trust-all client. Clear-text has no ALPN, so a failed
 * HTTP/2 attempt is retried once as HTTP/1.1 and that authority stays on
 * HTTP/1.1. TLS does the same when the server ignores ALPN and answers the
 * HTTP/2 attempt in HTTP/1.1. One shared client serves every direct
 * circuit; a session opened through a proxy gets its own client so other
 * threads are not sent through that proxy. Cookies stay on the session, so
 * virtual users do not share a jar.
 */
public final class BlazorSession {

    static final String USER_AGENT = "bzm-blazor-plugin/0.2.0";
    private static final long SETTLE_MS = 600;
    private static final int MAX_BODY = 16 * 1024 * 1024;
    private static final Logger LOG = LoggerFactory.getLogger(BlazorSession.class);
    private static final Object CLIENTS = new Object();
    private static volatile JettyStack sharedStack;
    /** Shared by direct circuits to sites whose certificate Java does not trust. */
    private static volatile JettyStack sharedTrustingStack;
    /** Authorities whose HTTP/2 attempt failed. */
    private static final ConcurrentHashMap<String, Boolean> HTTP1_ONLY = new ConcurrentHashMap<>();
    /** Authorities whose certificate is not in the Java trust store. */
    private static final ConcurrentHashMap<String, Boolean> UNTRUSTED = new ConcurrentHashMap<>();
    /** Authorities whose page load was redirected to a sign-in page on another host. */
    private static final ConcurrentHashMap<String, Boolean> SIGN_IN = new ConcurrentHashMap<>();
    private static final List<String> HTTP2_MISMATCH_CODES = List.of(
            "frame_size_error", "protocol_error", "compression_error",
            "http_1_1_required_error", "inadequate_security_error");
    private static final ConcurrentHashMap<String, String> SPOKEN = new ConcurrentHashMap<>();
    private static final int MAX_REDIRECTS = 10;

    private final int timeoutMs;
    private final InetSocketAddress proxy;
    private final StringBuilder transcript = new StringBuilder();
    /** Cookies by host, in the order the server set them. */
    private final Map<String, LinkedHashMap<String, String>> cookies = new HashMap<>();
    private volatile CookieJar sharedCookies;
    private final LinkedBlockingQueue<Incoming> incoming = new LinkedBlockingQueue<>();
    private final AtomicReference<CircuitEndpoint> currentSocket = new AtomicReference<>();
    private final LinkedHashMap<String, ActiveRoot> roots = new LinkedHashMap<>();

    private JettyStack transport;
    private Session webSocket;
    private ScheduledExecutorService pings;
    private String baseUri = "";
    private String pageUri = "";
    private int nextSsrId = 1;
    private int nextUniqueId;
    private int nextBatchId = 1;
    private int mark;

    public BlazorSession(int timeoutMs) {
        this(timeoutMs, null);
    }

    public BlazorSession(int timeoutMs, InetSocketAddress proxy) {
        this.timeoutMs = Math.max(1000, timeoutMs);
        this.proxy = proxy;
    }

    /**
     * Uses {@code jar} instead of the session's own cookies from now on, or
     * the session's own cookies again when {@code jar} is null.
     */
    public void useCookies(CookieJar jar) {
        this.sharedCookies = jar;
    }

    public synchronized String open(String pageUrl) throws BlazorException {
        beginCall();
        try {
            URI requested = Urls.parse(pageUrl);
            if (sharedCookies != null) {
                log("Cookies from the HTTP Cookie Manager: " + cookieNames(cookieHeader(requested)));
            }
            boolean untrusted = untrusted(requested);
            if (untrusted) {
                noteUntrusted(requested);
            }
            this.transport = JettyStack.open(proxy, untrusted);
            HttpResult home = get(requested, null);
            requireHttp(home, "page");
            PageDocument document = PageDocument.parse(home.finalUri, home.body);
            baseUri = document.baseUri();
            pageUri = document.location();
            log("GET " + home.finalUri + " -> " + home.status + " " + home.version
                    + ", server roots " + document.serverMarkers().size());
            requireBlazorPage(requested, home.finalUri, document);
            try {
                get(URI.create(baseUri).resolve("_blazor/initializers"), null);
            } catch (Exception ex) {
                log("initializers skipped: " + ex.getMessage());
            }
            HttpResult negotiate = negotiate(requested);
            requireHubAccess(requested, negotiate);
            requireHttp(negotiate, "negotiate");
            String token = connectionToken(negotiate.body);
            connectSocket(token);
            sendText(BlazorPack.HANDSHAKE);
            log("-> blazorpack handshake");
            awaitHandshake();
            sendRaw(BlazorPack.ping());
            log("-> ping");
            sendInvocation("1", "StartCircuit", List.of(baseUri, pageUri, "[]", document.applicationState()));
            log("-> StartCircuit");
            awaitCompletion("1");
            publishRoots(document.serverMarkers(), document.applicationState());
            startPings();
            return callText();
        } catch (BlazorException ex) {
            closeQuietly();
            throw ex;
        } catch (Exception ex) {
            closeQuietly();
            throw failure(ex);
        }
    }

    public synchronized String navigate(String location) throws BlazorException {
        beginCall();
        ensureOpen();
        try {
            URI target = resolve(location);
            sendInvocation(null, "OnLocationChanged", Arrays.asList(target.toString(), null, false));
            log("-> OnLocationChanged " + target);
            HttpResult page = get(target, "text/html; blazor-enhanced-nav=on");
            requireHttp(page, "navigation");
            PageDocument document = PageDocument.parse(page.finalUri, unframe(page));
            pageUri = document.location();
            log("GET " + page.finalUri + " -> " + page.status + " " + page.version
                    + ", server roots " + document.serverMarkers().size());
            publishRoots(document.serverMarkers(), document.applicationState());
            return callText();
        } catch (BlazorException ex) {
            throw ex;
        } catch (Exception ex) {
            throw failure(ex);
        }
    }

    public synchronized String invoke(String target, List<Object> arguments) throws BlazorException {
        beginCall();
        ensureOpen();
        try {
            List<Object> args = arguments == null ? List.of() : arguments;
            sendInvocation(null, target, args);
            log("-> " + target + " " + BlazorPack.describe(args));
            settle();
            return callText();
        } catch (BlazorException ex) {
            throw ex;
        } catch (Exception ex) {
            throw failure(ex);
        }
    }

    public synchronized String close() {
        beginCall();
        closeQuietly();
        log("disconnected");
        return callText();
    }

    private void publishRoots(List<Marker> markers, String state) throws BlazorException {
        List<Object> operations = diff(markers);
        if (operations.isEmpty()) {
            log("no root-component changes");
            settle();
            return;
        }
        int batchId = nextBatchId++;
        Map<String, Object> batch = new LinkedHashMap<>();
        batch.put("batchId", batchId);
        batch.put("operations", operations);
        String json = Json.write(batch);
        sendInvocation(null, "UpdateRootComponents", List.of(json, state == null ? "" : state));
        log("-> UpdateRootComponents batch " + batchId + " (" + operations.size() + " operations)");
        settle();
    }

    private List<Object> diff(List<Marker> markers) {
        List<String> seen = new ArrayList<>();
        for (Marker marker : markers) {
            seen.add(marker.identity());
        }
        List<Object> operations = new ArrayList<>();
        List<String> removed = new ArrayList<>();
        for (ActiveRoot active : roots.values()) {
            if (!seen.contains(active.identity)) {
                Map<String, Object> operation = new LinkedHashMap<>();
                operation.put("type", "remove");
                operation.put("ssrComponentId", active.ssrComponentId);
                operations.add(operation);
                removed.add(active.identity);
            }
        }
        for (String identity : removed) {
            roots.remove(identity);
        }
        for (Marker marker : markers) {
            ActiveRoot existing = roots.get(marker.identity());
            if (existing == null) {
                int ssrId = nextSsrId++;
                int uniqueId = nextUniqueId++;
                operations.add(addOperation(ssrId, uniqueId, marker));
                roots.put(marker.identity(), new ActiveRoot(marker.identity(), ssrId, uniqueId, marker.descriptor()));
            } else if (!existing.descriptor.equals(marker.descriptor())) {
                operations.add(updateOperation(existing, marker));
                existing.descriptor = marker.descriptor();
            }
        }
        return operations;
    }

    private static Map<String, Object> addOperation(int ssrId, int uniqueId, Marker marker) {
        Map<String, Object> operation = new LinkedHashMap<>();
        operation.put("type", "add");
        operation.put("ssrComponentId", ssrId);
        operation.put("marker", markerWithId(marker, uniqueId));
        return operation;
    }

    private static Map<String, Object> updateOperation(ActiveRoot existing, Marker marker) {
        Map<String, Object> operation = new LinkedHashMap<>();
        operation.put("type", "update");
        operation.put("ssrComponentId", existing.ssrComponentId);
        operation.put("marker", markerWithId(marker, existing.uniqueId));
        return operation;
    }

    private static Map<String, Object> markerWithId(Marker marker, int uniqueId) {
        Map<String, Object> copy = new LinkedHashMap<>(marker.raw());
        copy.put("uniqueId", uniqueId);
        return copy;
    }

    private void connectSocket(String token) throws Exception {
        URI http = URI.create(baseUri).resolve("_blazor?id=" + URLEncoder.encode(token, StandardCharsets.UTF_8));
        String scheme = "https".equalsIgnoreCase(http.getScheme()) ? "wss" : "ws";
        URI webSocketUri = new URI(scheme, http.getRawUserInfo(), http.getHost(), http.getPort(),
                http.getRawPath(), http.getRawQuery(), null);
        boolean http1 = http1Only(webSocketUri);
        log("WebSocket " + webSocketUri + " " + (http1 ? HttpVersion.HTTP_1_1 : HttpVersion.HTTP_2));
        try {
            this.webSocket = openSocket(webSocketUri, http1);
        } catch (Exception ex) {
            if (http1 || interrupted(ex)) {
                throw ex;
            }
            // Kestrel accepts the page on HTTP/2 and then resets a WebSocket
            // on that session. The circuit socket is opened again as HTTP/1.1.
            noteHttp1Fallback(webSocketUri, ex);
            this.webSocket = openSocket(webSocketUri, true);
        }
    }

    private Session openSocket(URI webSocketUri, boolean http1) throws Exception {
        ClientUpgradeRequest upgrade = new ClientUpgradeRequest(webSocketUri);
        upgrade.setHeader("User-Agent", USER_AGENT);
        if (http1) {
            upgrade.setHttpVersion(HttpVersion.HTTP_1_1.asString());
        }
        String cookie = cookieHeader(webSocketUri);
        if (!cookie.isEmpty()) {
            upgrade.setHeader("Cookie", cookie);
        }
        CircuitEndpoint endpoint = new CircuitEndpoint(incoming, currentSocket);
        currentSocket.set(endpoint);
        incoming.clear();
        return transport.sockets.connect(endpoint, upgrade).get(timeoutMs, TimeUnit.MILLISECONDS);
    }

    private void awaitHandshake() throws BlazorException {
        long deadline = deadline();
        while (System.nanoTime() < deadline) {
            Incoming message = poll(deadline);
            if (message == null) {
                continue;
            }
            if (message.data != null && message.data.length > 0 && message.data[0] == '{') {
                log("<- handshake");
                return;
            }
            consume(message, null);
        }
        throw failure("Timed out waiting for the blazorpack handshake");
    }

    private void awaitCompletion(String invocationId) throws BlazorException {
        long deadline = deadline();
        while (System.nanoTime() < deadline) {
            Incoming message = poll(deadline);
            if (message == null) {
                continue;
            }
            if (consume(message, invocationId)) {
                log("StartCircuit completed");
                return;
            }
        }
        throw failure("Timed out waiting for StartCircuit to complete");
    }

    private void settle() throws BlazorException {
        long deadline = deadline();
        while (System.nanoTime() < deadline) {
            long slice = Math.min(SETTLE_MS, Math.max(1, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())));
            Incoming message;
            try {
                message = incoming.poll(slice, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw failure("Interrupted while reading the circuit");
            }
            if (message == null) {
                return;
            }
            consume(message, null);
        }
    }

    private boolean consume(Incoming message, String completionId) throws BlazorException {
        if (message.error != null) {
            throw failure(message.error);
        }
        if (message.data == null) {
            return false;
        }
        List<List<Object>> messages;
        try {
            messages = BlazorPack.decode(message.data);
        } catch (IllegalArgumentException ex) {
            // A 123-byte message starts with the length prefix 0x7B ('{'), so only what does not decode is JSON.
            if (message.data.length > 0 && message.data[0] == '{') {
                log("<- " + new String(message.data, StandardCharsets.UTF_8).replace('\u001e', ' ').trim());
                return false;
            }
            throw ex;
        }
        boolean completed = false;
        for (List<Object> hub : messages) {
            log(BlazorPack.summarize(hub));
            int type = BlazorPack.type(hub);
            if (type == BlazorPack.CLOSE) {
                Object reason = hub.size() > 1 ? hub.get(1) : null;
                throw failure("Server closed the circuit" + (reason == null ? "" : ": " + reason));
            }
            if (type == BlazorPack.COMPLETION && completionId != null && completionId.equals(BlazorPack.invocationId(hub))) {
                int kind = hub.size() > 3 && hub.get(3) instanceof Number number ? number.intValue() : -1;
                if (kind == BlazorPack.ERROR_RESULT) {
                    throw failure("StartCircuit failed: " + (hub.size() > 4 ? hub.get(4) : ""));
                }
                completed = true;
                continue;
            }
            acknowledge(hub);
        }
        return completed;
    }

    private void acknowledge(List<Object> hub) throws BlazorException {
        if (BlazorPack.type(hub) != BlazorPack.INVOCATION) {
            return;
        }
        String target = BlazorPack.target(hub);
        List<Object> arguments = BlazorPack.arguments(hub);
        if ("JS.Error".equals(target)) {
            throw failure(errorText(arguments));
        }
        if ("JS.EndInvokeDotNet".equals(target) && arguments.size() > 1 && Boolean.FALSE.equals(arguments.get(1))) {
            throw failure("Server could not run the dispatched call: " + (arguments.size() > 2 ? arguments.get(2) : ""));
        }
        if ("JS.RenderBatch".equals(target) && !arguments.isEmpty() && arguments.get(0) instanceof Number number) {
            long renderId = number.longValue();
            sendInvocation(null, "OnRenderCompleted", Arrays.asList(renderId, null));
            log("-> OnRenderCompleted " + renderId);
        } else if ("JS.BeginInvokeJS".equals(target) && !arguments.isEmpty()
                && arguments.get(0) instanceof Number number && number.longValue() != 0) {
            long handle = number.longValue();
            String identifier = arguments.size() > 1 && arguments.get(1) instanceof String name ? name : "";
            // Completing localStorage.hasOwnProperty with null ends the circuit, and
            // completing it with false makes a signed-out nav render again forever.
            // The form is already on the page, so this one call stays pending.
            if ("localStorage.hasOwnProperty".equals(identifier)) {
                log("-> pending " + identifier);
            } else {
                sendInvocation(null, "EndInvokeJSFromDotNet",
                        List.of(handle, true, "[" + handle + ",true,null]"));
                log("-> EndInvokeJSFromDotNet " + handle);
            }
        }
    }

    private static String errorText(List<Object> arguments) {
        StringBuilder text = new StringBuilder("Server reported JS.Error");
        for (Object argument : arguments) {
            if (argument instanceof String string && !string.isBlank()) {
                text.append(": ").append(string.length() > 2000 ? string.substring(0, 2000) : string);
                break;
            }
        }
        return text.toString();
    }

    private void sendInvocation(String invocationId, String target, List<Object> arguments) throws BlazorException {
        sendRaw(BlazorPack.invocation(invocationId, target, arguments));
    }

    private void sendRaw(byte[] data) throws BlazorException {
        Session socket = this.webSocket;
        if (socket == null) {
            throw failure("The circuit is not connected");
        }
        awaitSend(callback -> socket.sendBinary(ByteBuffer.wrap(data), callback), "Failed to send on the circuit");
    }

    private void sendText(String text) throws BlazorException {
        Session socket = this.webSocket;
        if (socket == null) {
            throw failure("The circuit is not connected");
        }
        awaitSend(callback -> socket.sendText(text, callback), "Failed to send the handshake");
    }

    private void awaitSend(Consumer<Callback> send, String failure) throws BlazorException {
        CompletableFuture<Void> sent = new CompletableFuture<>();
        send.accept(Callback.from(() -> sent.complete(null), sent::completeExceptionally));
        try {
            sent.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw failure("Interrupted while sending");
        } catch (ExecutionException | TimeoutException ex) {
            throw failure(failure + ": " + ex.getMessage());
        }
    }

    /**
     * Redirects are followed here rather than by Jetty, so a cookie set on a
     * redirect (a sign-in shortcut such as {@code /FakeLogin -> 302 /}) is
     * sent on the next hop.
     */
    private HttpResult get(URI uri, String accept) throws Exception {
        URI target = uri;
        for (int hop = 0; ; hop++) {
            URI current = target;
            HttpResult result = exchange(() -> {
                Request request = request(current).method(HttpMethod.GET).followRedirects(false);
                if (accept != null) {
                    request.headers(headers -> headers.put(HttpHeader.ACCEPT, accept));
                }
                return request;
            });
            if (!result.isRedirect() || hop >= MAX_REDIRECTS) {
                return result;
            }
            target = current.resolve(Urls.parse(result.location));
            log("GET " + current + " -> " + result.status + " " + target
                    + (result.setCookies.isEmpty() ? "" : ", sets cookie " + String.join(", ", result.setCookies)));
        }
    }

    private HttpResult post(URI uri) throws Exception {
        return exchange(() -> request(uri).method(HttpMethod.POST).body(new BytesRequestContent(new byte[0])));
    }

    private HttpResult exchange(Supplier<Request> requests) throws Exception {
        Request request = requests.get();
        try {
            return send(request);
        } catch (Exception ex) {
            if (untrustedCertificate(ex) && !transport.trustsServer()) {
                noteUntrusted(request.getURI());
                JettyStack previous = transport;
                transport = JettyStack.open(proxy, true);
                previous.closeIfOwned();
                return exchange(requests);
            }
            if (!canFallback(request, ex)) {
                throw ex;
            }
            noteHttp1Fallback(request.getURI(), ex);
            return send(requests.get().version(HttpVersion.HTTP_1_1));
        }
    }

    private HttpResult send(Request request) throws Exception {
        AtomicReference<URI> landed = new AtomicReference<>(request.getURI());
        request.onResponseBegin(response -> landed.set(response.getRequest().getURI()));
        ContentResponse response = new CompletableResponseListener(request, MAX_BODY).send()
                .get(timeoutMs, TimeUnit.MILLISECONDS);
        List<String> setCookies = remember(response.getRequest().getURI(), response.getHeaders());
        URI finalUri = landed.get() == null ? response.getRequest().getURI() : landed.get();
        byte[] content = response.getContent() == null ? new byte[0] : response.getContent();
        if (header(response.getHeaders(), HttpHeader.CONTENT_ENCODING).toLowerCase(Locale.ROOT).contains("gzip")) {
            content = gunzip(content);
        }
        String version = response.getVersion() == null ? "" : response.getVersion().asString();
        if (SPOKEN.putIfAbsent(authority(finalUri), version) == null) {
            LOG.info("{} responded {}", authority(finalUri), version);
        }
        return new HttpResult(response.getStatus(), finalUri, new String(content, StandardCharsets.UTF_8),
                header(response.getHeaders(), "ssr-framing"), version, header(response.getHeaders(), HttpHeader.LOCATION),
                setCookies);
    }

    private void noteUntrusted(URI uri) {
        String line = "The certificate for " + uri + " is not in the Java trust store; continuing anyway";
        log(line);
        if (rememberUntrusted(uri)) {
            LOG.info(line);
        }
    }

    /** True the first time an authority is recorded. */
    static boolean rememberUntrusted(URI uri) {
        return UNTRUSTED.putIfAbsent(authority(uri), Boolean.TRUE) == null;
    }

    static boolean untrusted(URI uri) {
        return UNTRUSTED.containsKey(authority(uri));
    }

    private static boolean untrustedCertificate(Throwable failure) {
        for (Throwable cursor = failure; cursor != null && cursor != cursor.getCause(); cursor = cursor.getCause()) {
            String message = cursor.getMessage() == null ? "" : cursor.getMessage();
            if (message.contains("PKIX") || message.contains("certification path")
                    || cursor.getClass().getSimpleName().contains("CertPath")) {
                return true;
            }
        }
        return false;
    }

    private void noteHttp1Fallback(URI uri, Exception failure) {
        HTTP1_ONLY.put(authority(uri), Boolean.TRUE);
        String line = "HTTP/2 failed for " + uri + " (" + rootMessage(failure) + "); retrying HTTP/1.1";
        log(line);
        LOG.info(line);
    }

    static boolean canFallback(Request request, Exception failure) {
        if (interrupted(failure)) {
            return false;
        }
        if (request instanceof HttpRequest http
                && http.isVersionExplicit()
                && http.getVersion() == HttpVersion.HTTP_1_1) {
            return false;
        }
        return !HttpScheme.isSecure(request.getScheme()) || http2Mismatch(failure);
    }

    /**
     * Without an ALPN answer Jetty speaks HTTP/2, and an HTTP/1.1 reply is
     * then read as a broken frame. Timeouts and refused connections are
     * not a protocol mismatch, so they do not move the authority to HTTP/1.1.
     */
    private static boolean http2Mismatch(Throwable failure) {
        for (Throwable cursor = failure; cursor != null && cursor != cursor.getCause(); cursor = cursor.getCause()) {
            String message = cursor.getMessage() == null ? "" : cursor.getMessage().toLowerCase(Locale.ROOT);
            for (String code : HTTP2_MISMATCH_CODES) {
                if (message.startsWith(code)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean interrupted(Throwable failure) {
        for (Throwable cursor = failure; cursor != null; cursor = cursor.getCause()) {
            if (cursor instanceof InterruptedException) {
                return true;
            }
        }
        return false;
    }

    private static String rootMessage(Throwable failure) {
        Throwable cursor = failure;
        while (cursor.getCause() != null && cursor.getCause() != cursor) {
            cursor = cursor.getCause();
        }
        String message = cursor.getMessage();
        return message == null || message.isBlank() ? cursor.getClass().getSimpleName() : message;
    }

    static boolean http1Only(URI uri) {
        return HTTP1_ONLY.containsKey(authority(uri));
    }

    private static String authority(URI uri) {
        int port = uri.getPort();
        if (port < 0) {
            String scheme = uri.getScheme() == null ? "" : uri.getScheme();
            port = "https".equalsIgnoreCase(scheme) || "wss".equalsIgnoreCase(scheme) ? 443 : 80;
        }
        return uri.getHost() + ":" + port;
    }

    private Request request(URI uri) {
        Request request = transport.http.newRequest(uri)
                .timeout(timeoutMs, TimeUnit.MILLISECONDS)
                .followRedirects(true)
                .headers(headers -> headers.put(HttpHeader.ACCEPT_ENCODING, "identity"));
        String cookie = cookieHeader(uri);
        if (!cookie.isEmpty()) {
            request.headers(headers -> headers.put(HttpHeader.COOKIE, cookie));
        }
        return request;
    }

    private List<String> remember(URI uri, HttpFields headers) {
        List<String> names = new ArrayList<>();
        CookieJar shared = sharedCookies;
        LinkedHashMap<String, String> jar = cookies.computeIfAbsent(cookieHost(uri), host -> new LinkedHashMap<>());
        for (HttpField field : headers) {
            if (field.getHeader() != HttpHeader.SET_COOKIE) {
                continue;
            }
            if (shared != null) {
                shared.store(uri, field.getValue());
                names.add(field.getValue().split("=", 2)[0].trim());
                continue;
            }
            String[] parts = field.getValue().split(";", 2);
            String pair = parts[0].trim();
            int equals = pair.indexOf('=');
            if (equals <= 0) {
                continue;
            }
            String name = pair.substring(0, equals).trim();
            String value = pair.substring(equals + 1).trim();
            boolean expired = parts.length > 1 && parts[1].toLowerCase(Locale.ROOT).replace(" ", "").contains("max-age=0");
            if (value.isEmpty() || expired) {
                jar.remove(name);
            } else {
                jar.put(name, value);
            }
            names.add(name);
        }
        return names;
    }

    private static String header(HttpFields headers, HttpHeader name) {
        for (HttpField field : headers) {
            if (field.getHeader() == name) {
                return field.getValue() == null ? "" : field.getValue();
            }
        }
        return "";
    }

    private static String header(HttpFields headers, String name) {
        for (HttpField field : headers) {
            if (name.equalsIgnoreCase(field.getName())) {
                return field.getValue() == null ? "" : field.getValue();
            }
        }
        return "";
    }

    private static byte[] gunzip(byte[] content) throws IOException {
        try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(content))) {
            return in.readAllBytes();
        }
    }

    private String cookieHeader(URI uri) {
        CookieJar shared = sharedCookies;
        if (shared != null) {
            return shared.header(uri);
        }
        LinkedHashMap<String, String> jar = cookies.get(cookieHost(uri));
        if (jar == null || jar.isEmpty()) {
            return "";
        }
        List<String> pairs = new ArrayList<>();
        jar.forEach((name, value) -> pairs.add(name + "=" + value));
        return String.join("; ", pairs);
    }

    private static String cookieNames(String header) {
        List<String> names = new ArrayList<>();
        for (String pair : header.split(";")) {
            String name = pair.split("=", 2)[0].trim();
            if (!name.isEmpty()) {
                names.add(name);
            }
        }
        return names.isEmpty() ? "none" : String.join(", ", names);
    }

    private static String cookieHost(URI uri) {
        return uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
    }

    private String connectionToken(String body) throws BlazorException {
        Object parsed = Json.parse(body);
        if (!(parsed instanceof Map<?, ?> map)) {
            throw failure("Negotiate response was not a JSON object");
        }
        Object transports = map.get("availableTransports");
        if (transports instanceof List<?> list && !list.isEmpty()) {
            boolean sockets = false;
            for (Object transport : list) {
                if (transport instanceof Map<?, ?> item && "WebSockets".equals(String.valueOf(item.get("transport")))) {
                    sockets = true;
                }
            }
            if (!sockets) {
                throw failure("The server negotiate response did not offer WebSockets");
            }
        }
        Object token = map.get("connectionToken");
        if (token == null) {
            token = map.get("connectionId");
        }
        if (token == null || String.valueOf(token).isBlank()) {
            throw failure("Negotiate response did not include a connection token");
        }
        return String.valueOf(token);
    }

    private URI resolve(String location) {
        URI target = Urls.parse(location);
        if (target.isAbsolute()) {
            return target;
        }
        String base = pageUri.isEmpty() ? baseUri : pageUri;
        return URI.create(base).resolve(target);
    }

    private static String unframe(HttpResult page) {
        String boundary = page.framing;
        if (boundary.isEmpty() || !page.body.contains(boundary)) {
            return page.body;
        }
        String[] parts = page.body.split(java.util.regex.Pattern.quote(boundary));
        for (int i = parts.length - 1; i >= 0; i--) {
            if (parts[i].contains("<")) {
                return parts[i];
            }
        }
        return page.body;
    }

    /**
     * A site behind single sign-on answers a page load without its cookie by
     * redirecting to the identity provider, whose page has no Blazor roots.
     * A redirect to another origin that still serves Blazor, such as HTTP to
     * HTTPS, is followed.
     */
    private void requireBlazorPage(URI requested, URI landed, PageDocument document) throws BlazorException {
        if (!document.serverMarkers().isEmpty() || authority(landed).equals(authority(requested))) {
            return;
        }
        String signIn = landed.getScheme() + "://" + landed.getRawAuthority()
                + (landed.getRawPath() == null ? "" : landed.getRawPath());
        throw signInFailure(requested, "Connect was redirected to sign-in at " + signIn + ".");
    }

    /**
     * A login form on the app's own host can look like any page without Blazor
     * roots; the protected negotiate endpoint is what tells, by redirecting
     * elsewhere or answering 401/403.
     */
    private void requireHubAccess(URI requested, HttpResult negotiate) throws BlazorException {
        String path = negotiate.finalUri.getRawPath();
        if (path == null || !path.endsWith("/_blazor/negotiate")) {
            URI landed = negotiate.finalUri;
            throw signInFailure(requested, "Connect was redirected to sign-in at " + landed.getScheme() + "://"
                    + landed.getRawAuthority() + (path == null ? "" : path) + ".");
        }
        if (negotiate.status == 401 || negotiate.status == 403) {
            throw signInFailure(requested, "Connect needs sign-in: the Blazor hub answered HTTP " + negotiate.status + ".");
        }
    }

    /** Jetty rejects a 401 or 403 without {@code WWW-Authenticate} as a protocol violation before it is a result. */
    private HttpResult negotiate(URI requested) throws Exception {
        try {
            return post(URI.create(baseUri).resolve("_blazor/negotiate?negotiateVersion=1"));
        } catch (Exception ex) {
            for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
                if (cause instanceof org.eclipse.jetty.client.HttpResponseException refused
                        && (refused.getResponse().getStatus() == 401 || refused.getResponse().getStatus() == 403)) {
                    throw signInFailure(requested,
                            "Connect needs sign-in: the Blazor hub answered HTTP " + refused.getResponse().getStatus() + ".");
                }
            }
            throw ex;
        }
    }

    private BlazorException signInFailure(URI requested, String reason) {
        String message = reason
                + " Start Connect at a login URL, or log in with HTTP samplers and an HTTP Cookie Manager.";
        if (SIGN_IN.putIfAbsent(authority(requested), Boolean.TRUE) == null) {
            LOG.warn("{} (requested {})", message, requested);
        }
        return failure(message);
    }

    private void requireHttp(HttpResult result, String what) throws BlazorException {
        if (result.status >= 400) {
            String snippet = result.body.length() > 300 ? result.body.substring(0, 300) : result.body;
            throw failure(what + " request returned HTTP " + result.status + " " + snippet);
        }
    }

    private void ensureOpen() throws BlazorException {
        if (webSocket == null) {
            throw failure("No open Blazor circuit. Run a Connect sampler on this thread first.");
        }
    }

    private void startPings() {
        pings = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "blazor-ping");
            thread.setDaemon(true);
            return thread;
        });
        pings.scheduleAtFixedRate(this::safePing, 15, 15, TimeUnit.SECONDS);
    }

    private void safePing() {
        try {
            synchronized (this) {
                if (webSocket != null) {
                    sendRaw(BlazorPack.ping());
                }
            }
        } catch (Exception ex) {
            LOG.debug("Blazor ping failed: {}", ex.toString());
        }
    }

    private void closeQuietly() {
        if (pings != null) {
            pings.shutdownNow();
            pings = null;
        }
        Session socket = this.webSocket;
        this.webSocket = null;
        JettyStack stack = this.transport;
        this.transport = null;
        if (socket != null) {
            try {
                CompletableFuture<Void> sent = new CompletableFuture<>();
                socket.sendBinary(ByteBuffer.wrap(BlazorPack.close()),
                        Callback.from(() -> sent.complete(null), sent::completeExceptionally));
                sent.get(2, TimeUnit.SECONDS);
            } catch (Exception ignored) {
                // The circuit may already be gone.
            }
            try {
                CompletableFuture<Void> closed = new CompletableFuture<>();
                socket.close(StatusCode.NORMAL, "",
                        Callback.from(() -> closed.complete(null), closed::completeExceptionally));
                closed.get(2, TimeUnit.SECONDS);
            } catch (Exception ignored) {
                socket.disconnect();
            }
        }
        if (stack != null) {
            stack.closeIfOwned();
        }
    }

    private Incoming poll(long deadline) throws BlazorException {
        try {
            long wait = Math.max(1, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()));
            return incoming.poll(wait, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw failure("Interrupted while reading the circuit");
        }
    }

    private long deadline() {
        return System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
    }

    private void beginCall() {
        mark = transcript.length();
    }

    private String callText() {
        return transcript.substring(mark);
    }

    private void log(String line) {
        transcript.append(line).append('\n');
        LOG.debug(line);
    }

    private BlazorException failure(String message) {
        return new BlazorException(message, callText());
    }

    private BlazorException failure(Exception ex) {
        if (ex instanceof BlazorException blazor) {
            return blazor;
        }
        String message = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
        return new BlazorException(message, callText(), ex);
    }

    /**
     * Public so Jetty can deliver events. Messages are copied out of Jetty's
     * buffer and queued; the sampler thread is the one that interprets them.
     */
    public static final class CircuitEndpoint implements Session.Listener.AutoDemanding {
        private final LinkedBlockingQueue<Incoming> incoming;
        private final AtomicReference<CircuitEndpoint> current;

        CircuitEndpoint(LinkedBlockingQueue<Incoming> incoming, AtomicReference<CircuitEndpoint> current) {
            this.incoming = incoming;
            this.current = current;
        }

        @Override
        public void onWebSocketText(String message) {
            if (current.get() != this) {
                return;
            }
            incoming.offer(Incoming.data(message.getBytes(StandardCharsets.UTF_8)));
        }

        @Override
        public void onWebSocketBinary(ByteBuffer payload, Callback callback) {
            byte[] copy = new byte[payload.remaining()];
            payload.get(copy);
            callback.succeed();
            if (current.get() != this) {
                return;
            }
            incoming.offer(Incoming.data(copy));
        }

        @Override
        public void onWebSocketClose(int statusCode, String reason) {
            if (current.get() != this) {
                return;
            }
            incoming.offer(Incoming.error("WebSocket closed (" + statusCode + " " + reason + ")"));
        }

        @Override
        public void onWebSocketError(Throwable error) {
            if (current.get() != this) {
                return;
            }
            String message = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
            incoming.offer(Incoming.error("WebSocket error: " + message));
        }
    }

    /** The origin Jetty selects for this URI. Visible to tests. */
    static Origin originFor(String uri) throws Exception {
        HttpClient http = JettyStack.newHttpClient();
        http.start();
        try {
            return http.getHttpClientTransport().newOrigin(http.newRequest(uri));
        } finally {
            http.stop();
        }
    }

    private static final class JettyStack {
        private final HttpClient http;
        private final WebSocketClient sockets;
        private final boolean shared;
        private final boolean trustServer;

        private JettyStack(HttpClient http, WebSocketClient sockets, boolean shared, boolean trustServer) {
            this.http = http;
            this.sockets = sockets;
            this.shared = shared;
            this.trustServer = trustServer;
        }

        private boolean trustsServer() {
            return trustServer;
        }

        private static JettyStack open(InetSocketAddress proxy, boolean trustServer) throws Exception {
            if (proxy == null) {
                return trustServer ? sharedTrusting() : shared();
            }
            HttpClient http = newHttpClient(trustServer);
            http.getProxyConfiguration().addProxy(new HttpProxy(proxy.getHostString(), proxy.getPort()));
            return start(http, false, trustServer);
        }

        private static JettyStack shared() throws Exception {
            JettyStack existing = sharedStack;
            if (existing != null) {
                return existing;
            }
            synchronized (CLIENTS) {
                if (sharedStack == null) {
                    sharedStack = start(newHttpClient(false), true, false);
                }
                return sharedStack;
            }
        }

        private static JettyStack sharedTrusting() throws Exception {
            JettyStack existing = sharedTrustingStack;
            if (existing != null) {
                return existing;
            }
            synchronized (CLIENTS) {
                if (sharedTrustingStack == null) {
                    sharedTrustingStack = start(newHttpClient(true), true, true);
                }
                return sharedTrustingStack;
            }
        }

        private static HttpClient newHttpClient() {
            return newHttpClient(false);
        }

        private static HttpClient newHttpClient(boolean trustServer) {
            QueuedThreadPool executor = new QueuedThreadPool();
            executor.setName("blazor-jetty");
            executor.setDaemon(true);
            ClientConnector connector = new ClientConnector();
            if (trustServer) {
                SslContextFactory.Client ssl = new SslContextFactory.Client();
                ssl.setTrustAll(true);
                ssl.setEndpointIdentificationAlgorithm(null);
                connector.setSslContextFactory(ssl);
            }
            HTTP2Client http2 = new HTTP2Client(connector);
            http2.setIdleTimeout(120_000);
            http2.setStreamIdleTimeout(120_000);
            http2.setConnectTimeout(10_000);
            // HTTP/2 first, then HTTP/1.1. On TLS, ALPN offers both and the
            // server picks; a server that does not answer ALPN gets HTTP/2.
            // A WebSocket that the server rejects on HTTP/2 is opened again
            // as HTTP/1.1. Clear-text cannot negotiate, so the first attempt
            // is h2c. After a failed HTTP/2 attempt, later requests to the
            // authority are pinned to HTTP/1.1.
            HttpClientTransportDynamic transport = new HttpClientTransportDynamic(connector,
                    new ClientConnectionFactoryOverHTTP2.HTTP2(http2),
                    HttpClientConnectionFactory.HTTP11) {
                @Override
                public Origin newOrigin(Request request) {
                    if (request instanceof HttpRequest http
                            && !http.isVersionExplicit()
                            && http1Only(request.getURI())) {
                        request.version(HttpVersion.HTTP_1_1);
                    }
                    return super.newOrigin(request);
                }
            };
            HttpClient http = new HttpClient(transport);
            http.setName("blazor-http");
            http.setExecutor(executor);
            // Shared clients live as long as the JVM; non-daemon threads would keep jmeter -n running after the test.
            http.setScheduler(new ScheduledExecutorScheduler("blazor-http-scheduler", true));
            http.setConnectTimeout(10_000);
            http.setIdleTimeout(120_000);
            http.setFollowRedirects(true);
            // The shared client would otherwise mix cookies across virtual users.
            http.setHttpCookieStore(new HttpCookieStore.Empty());
            // One long-lived socket per virtual user, plus the short page fetches.
            http.setMaxConnectionsPerDestination(100_000);
            http.setUserAgentField(new HttpField(HttpHeader.USER_AGENT, USER_AGENT));
            return http;
        }

        private static JettyStack start(HttpClient http, boolean sharedClient, boolean trustServer) throws Exception {
            WebSocketClient sockets = new WebSocketClient(http);
            for (QueuedThreadPool pool : sockets.getContainedBeans(QueuedThreadPool.class)) {
                pool.setDaemon(true);
            }
            sockets.setMaxBinaryMessageSize(MAX_BODY);
            sockets.setMaxTextMessageSize(1024 * 1024);
            sockets.setIdleTimeout(Duration.ofSeconds(120));
            sockets.start();
            return new JettyStack(http, sockets, sharedClient, trustServer);
        }

        private void closeIfOwned() {
            if (shared) {
                return;
            }
            try {
                sockets.stop();
            } catch (Exception ignored) {
                // The session is already finished.
            }
            try {
                if (http.isRunning()) {
                    http.stop();
                }
            } catch (Exception ignored) {
                // Stopping the socket client usually stops this too.
            }
        }
    }

    private static final class Incoming {
        private final byte[] data;
        private final String error;

        private Incoming(byte[] data, String error) {
            this.data = data;
            this.error = error;
        }

        private static Incoming data(byte[] data) {
            return new Incoming(data, null);
        }

        private static Incoming error(String error) {
            return new Incoming(null, error);
        }
    }

    private static final class HttpResult {
        private final int status;
        private final URI finalUri;
        private final String body;
        private final String framing;
        private final String version;
        private final String location;
        private final List<String> setCookies;

        private HttpResult(int status, URI finalUri, String body, String framing, String version, String location,
                List<String> setCookies) {
            this.status = status;
            this.finalUri = finalUri;
            this.body = body;
            this.framing = framing == null ? "" : framing;
            this.version = version == null ? "" : version;
            this.location = location == null ? "" : location;
            this.setCookies = setCookies;
        }

        private boolean isRedirect() {
            return (status == 301 || status == 302 || status == 303 || status == 307 || status == 308)
                    && !location.isEmpty();
        }
    }

    private static final class ActiveRoot {
        private final String identity;
        private final int ssrComponentId;
        private final int uniqueId;
        private String descriptor;

        private ActiveRoot(String identity, int ssrComponentId, int uniqueId, String descriptor) {
            this.identity = identity;
            this.ssrComponentId = ssrComponentId;
            this.uniqueId = uniqueId;
            this.descriptor = descriptor;
        }
    }
}
