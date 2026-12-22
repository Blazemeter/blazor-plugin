package com.blazemeter.jmeter.blazor;

import com.blazemeter.jmeter.blazor.client.BlazorException;
import com.blazemeter.jmeter.blazor.client.BlazorSession;
import com.blazemeter.jmeter.blazor.client.SessionRegistry;
import com.blazemeter.jmeter.blazor.protocol.DispatchEvent;
import com.blazemeter.jmeter.blazor.protocol.Json;
import com.blazemeter.jmeter.blazor.recorder.InputExpander;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.apache.jmeter.protocol.http.control.CookieManager;
import org.apache.jmeter.samplers.AbstractSampler;
import org.apache.jmeter.samplers.Entry;
import org.apache.jmeter.samplers.SampleResult;
import org.apache.jmeter.testelement.TestElement;
import org.apache.jmeter.testelement.ThreadListener;

/**
 * Drives one step of a Blazor Server circuit. Connect opens the circuit from
 * a live page. Navigate, Invoke and Type reuse it. Disconnect closes it.
 * Type expands a resolved value into progressive DispatchEventAsync frames
 * and reports each as a sub-result.
 *
 * <p>An HTTP Cookie Manager in scope is the session's cookie store, so a
 * login done by HTTP samplers carries into the circuit and back.
 */
public class BlazorSampler extends AbstractSampler implements ThreadListener {

    private static final long serialVersionUID = 1L;

    public static final String SERVER_URL = "BlazorSampler.serverUrl";
    public static final String ACTION = "BlazorSampler.action";
    public static final String CONNECTION = "BlazorSampler.connection";
    public static final String LOCATION = "BlazorSampler.location";
    public static final String TARGET = "BlazorSampler.target";
    public static final String ARGUMENTS = "BlazorSampler.arguments";
    public static final String TIMEOUT = "BlazorSampler.timeout";
    public static final String INPUT_VALUE = "BlazorSampler.inputValue";
    public static final String EVENT_HANDLER_ID = "BlazorSampler.eventHandlerId";
    public static final String COMPONENT_ID = "BlazorSampler.componentId";
    public static final String EVENT_TYPES = "BlazorSampler.eventTypes";
    public static final String DOT_NET_OBJECT_ID = "BlazorSampler.dotNetObjectId";

    public static final String CONNECT = "Connect";
    public static final String NAVIGATE = "Navigate";
    public static final String INVOKE = "Invoke";
    public static final String TYPE = "Type";
    public static final String DISCONNECT = "Disconnect";

    private transient CookieManager cookieManager;

    public void setServerUrl(String serverUrl) {
        setProperty(SERVER_URL, serverUrl);
    }

    public String getServerUrl() {
        return getPropertyAsString(SERVER_URL, "");
    }

    public void setAction(String action) {
        setProperty(ACTION, action);
    }

    public String getAction() {
        String action = getPropertyAsString(ACTION, CONNECT);
        return action == null || action.isBlank() ? CONNECT : action;
    }

    public void setConnection(String connection) {
        setProperty(CONNECTION, connection);
    }

    public String getConnection() {
        String connection = getPropertyAsString(CONNECTION, "blazor");
        return connection == null || connection.isBlank() ? "blazor" : connection;
    }

    public void setLocation(String location) {
        setProperty(LOCATION, location);
    }

    public String getLocation() {
        return getPropertyAsString(LOCATION, "");
    }

    public void setTarget(String target) {
        setProperty(TARGET, target);
    }

    public String getTarget() {
        return getPropertyAsString(TARGET, "");
    }

    public void setArguments(String arguments) {
        setProperty(ARGUMENTS, arguments);
    }

    public String getArguments() {
        return getPropertyAsString(ARGUMENTS, "");
    }

    public void setTimeout(String timeout) {
        setProperty(TIMEOUT, timeout);
    }

    public String getTimeout() {
        return getPropertyAsString(TIMEOUT, "20000");
    }

    public void setInputValue(String inputValue) {
        setProperty(INPUT_VALUE, inputValue);
    }

    public String getInputValue() {
        return getPropertyAsString(INPUT_VALUE, "");
    }

    public void setEventHandlerId(String eventHandlerId) {
        setProperty(EVENT_HANDLER_ID, eventHandlerId);
    }

    public String getEventHandlerId() {
        return getPropertyAsString(EVENT_HANDLER_ID, "0");
    }

    public void setComponentId(String componentId) {
        setProperty(COMPONENT_ID, componentId);
    }

    public String getComponentId() {
        return getPropertyAsString(COMPONENT_ID, "");
    }

    public void setEventTypes(String eventTypes) {
        setProperty(EVENT_TYPES, eventTypes);
    }

    public String getEventTypes() {
        return getPropertyAsString(EVENT_TYPES, "change");
    }

    public void setDotNetObjectId(String dotNetObjectId) {
        setProperty(DOT_NET_OBJECT_ID, dotNetObjectId);
    }

    public String getDotNetObjectId() {
        return getPropertyAsString(DOT_NET_OBJECT_ID, "0");
    }

    /** Same hook {@code HTTPSamplerBase} uses: JMeter offers each config element in scope before a sample. */
    @Override
    public void addTestElement(TestElement element) {
        if (element instanceof CookieManager manager) {
            cookieManager = manager;
            return;
        }
        super.addTestElement(element);
    }

    @Override
    public void clearTestElementChildren() {
        super.clearTestElementChildren();
        cookieManager = null;
    }

    CookieManager cookieManager() {
        return cookieManager;
    }

    public int timeoutMs() {
        try {
            return Math.max(1000, Integer.parseInt(getTimeout().trim()));
        } catch (NumberFormatException ex) {
            return 20_000;
        }
    }

    @Override
    public SampleResult sample(Entry entry) {
        SampleResult result = new SampleResult();
        result.setSampleLabel(getName());
        result.setDataType(SampleResult.TEXT);
        result.setContentType("text/plain; charset=utf-8");
        result.setSamplerData(describe());
        result.sampleStart();
        try {
            if (TYPE.equalsIgnoreCase(getAction())) {
                performType(result);
            } else {
                succeed(result, perform());
            }
        } catch (BlazorException ex) {
            fail(result, ex.getMessage(), blazorFailureBody(ex));
        } catch (Exception ex) {
            String message = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
            fail(result, message, stackTrace(ex));
        } finally {
            result.sampleEnd();
        }
        return result;
    }

    private void performType(SampleResult parent) throws Exception {
        List<InputExpander.Frame> frames = InputExpander.expand(
                getInputValue(),
                parseLong(getEventHandlerId(), 0L),
                parseOptionalLong(getComponentId()),
                getEventTypes(),
                parseLong(getDotNetObjectId(), 0L));
        BlazorSession circuit = session();
        List<String> transcripts = new ArrayList<>();
        boolean ok = true;
        for (InputExpander.Frame frame : frames) {
            SampleResult child = invokeTypeFrame(circuit, frame);
            parent.addSubResult(child);
            transcripts.add(responseText(child));
            if (!child.isSuccessful()) {
                ok = false;
                break;
            }
        }
        finishTypeParent(parent, transcripts, frames.size(), ok);
    }

    private static SampleResult invokeTypeFrame(BlazorSession circuit, InputExpander.Frame frame) {
        SampleResult child = newTypeChild(frame);
        child.sampleStart();
        try {
            succeed(child, circuit.invoke(DispatchEvent.HUB_METHOD, frame.hubArguments()));
        } catch (BlazorException ex) {
            fail(child, ex.getMessage(), blazorFailureBody(ex));
        } catch (Exception ex) {
            fail(child, ex.getMessage(), stackTrace(ex));
        } finally {
            child.sampleEnd();
        }
        return child;
    }

    private static SampleResult newTypeChild(InputExpander.Frame frame) {
        SampleResult child = new SampleResult();
        child.setSampleLabel(frame.label());
        child.setDataType(SampleResult.TEXT);
        child.setSamplerData(DispatchEvent.HUB_METHOD + "\n" + frame.argsJson());
        return child;
    }

    private static void succeed(SampleResult result, String body) {
        result.setResponseData(body, StandardCharsets.UTF_8.name());
        result.setResponseCode("200");
        result.setResponseMessage("OK");
        result.setSuccessful(true);
    }

    private static void finishTypeParent(SampleResult parent, List<String> transcripts, int frameCount,
            boolean ok) {
        String body = String.join("\n---\n", transcripts);
        if (ok) {
            succeed(parent, body);
            parent.setResponseMessage("OK (" + frameCount + " frames)");
            return;
        }
        parent.setResponseData(body, StandardCharsets.UTF_8.name());
        parent.setResponseCode("500");
        parent.setResponseMessage("Type expansion failed");
        parent.setSuccessful(false);
    }

    private static String responseText(SampleResult result) {
        byte[] data = result.getResponseData();
        return data == null ? "" : new String(data, StandardCharsets.UTF_8);
    }

    private String perform() throws Exception {
        String action = getAction();
        if (CONNECT.equalsIgnoreCase(action)) {
            return connect();
        }
        if (NAVIGATE.equalsIgnoreCase(action)) {
            return navigate();
        }
        if (INVOKE.equalsIgnoreCase(action)) {
            return invoke();
        }
        if (DISCONNECT.equalsIgnoreCase(action)) {
            return disconnect();
        }
        throw new IllegalArgumentException("Unknown action " + action);
    }

    private String connect() throws Exception {
        if (getServerUrl().isBlank()) {
            throw new IllegalArgumentException("Server URL is empty");
        }
        BlazorSession session = new BlazorSession(timeoutMs());
        shareCookies(session);
        SessionRegistry.replace(getConnection(), session);
        try {
            return session.open(getServerUrl().trim());
        } catch (Exception ex) {
            SessionRegistry.remove(getConnection(), session);
            session.close();
            throw ex;
        }
    }

    private String navigate() throws Exception {
        if (getLocation().isBlank()) {
            throw new IllegalArgumentException("Location is empty");
        }
        return session().navigate(getLocation().trim());
    }

    private String invoke() throws Exception {
        if (getTarget().isBlank()) {
            throw new IllegalArgumentException("Hub method is empty");
        }
        return session().invoke(getTarget().trim(), Json.parseArray(getArguments()));
    }

    private String disconnect() throws Exception {
        BlazorSession session = SessionRegistry.take(getConnection());
        if (session == null) {
            return "No open circuit";
        }
        return session.close();
    }

    private static String blazorFailureBody(BlazorException ex) {
        if (ex.report() != null && !ex.report().isEmpty()) {
            return ex.report();
        }
        return ex.getMessage() == null ? "" : ex.getMessage();
    }

    private static String stackTrace(Exception ex) {
        StringWriter stack = new StringWriter();
        ex.printStackTrace(new PrintWriter(stack));
        return stack.toString();
    }

    private BlazorSession session() {
        BlazorSession session = SessionRegistry.get(getConnection());
        if (session == null) {
            throw new IllegalStateException("No open Blazor circuit named '" + getConnection()
                    + "'. Add a Connect sampler before this one.");
        }
        shareCookies(session);
        return session;
    }

    /** A circuit keeps the manager it was given even if a later sampler is outside that manager's scope. */
    private void shareCookies(BlazorSession session) {
        if (cookieManager != null) {
            session.useCookies(new JMeterCookieJar(cookieManager));
        }
    }

    private String describe() {
        String action = getAction();
        if (CONNECT.equalsIgnoreCase(action)) {
            return "Connect " + getServerUrl();
        }
        if (NAVIGATE.equalsIgnoreCase(action)) {
            return "Navigate " + getLocation();
        }
        if (TYPE.equalsIgnoreCase(action)) {
            return "Type " + getInputValue() + " [" + getEventTypes() + "]";
        }
        if (INVOKE.equalsIgnoreCase(action)) {
            return "Invoke " + getTarget() + "\n" + getArguments();
        }
        return "Disconnect " + getConnection();
    }

    private static void fail(SampleResult result, String message, String body) {
        result.setSuccessful(false);
        result.setResponseCode("500");
        result.setResponseMessage(message == null ? "Blazor circuit failed" : shorten(message));
        result.setResponseData(body == null ? "" : body, StandardCharsets.UTF_8.name());
    }

    private static String shorten(String message) {
        if (message == null) {
            return "Blazor circuit failed";
        }
        String line = message.replace('\n', ' ').trim();
        return line.length() > 200 ? line.substring(0, 200) : line;
    }

    private static long parseLong(String text, long fallback) {
        try {
            return Long.parseLong(text == null ? "" : text.trim());
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private static Long parseOptionalLong(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(text.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    @Override
    public void threadStarted() {
        // Circuits are opened by the Connect action.
    }

    @Override
    public void threadFinished() {
        SessionRegistry.closeCurrentThread();
    }
}
