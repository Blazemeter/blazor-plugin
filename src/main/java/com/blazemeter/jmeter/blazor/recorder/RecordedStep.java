package com.blazemeter.jmeter.blazor.recorder;

/**
 * One sampler the recorder will insert. Lifecycle chatter (StartCircuit,
 * render acknowledgements, pings) is not a step.
 */
public final class RecordedStep {

    public enum Kind {
        CONNECT,
        NAVIGATE,
        INVOKE,
        TYPE,
        DISCONNECT
    }

    private final Kind kind;
    private final String value;
    private final String arguments;
    private final String label;
    private final long eventHandlerId;
    private final Long componentId;
    private final String eventTypes;
    private final long dotNetObjectId;

    private RecordedStep(Kind kind, String value, String arguments, String label, long eventHandlerId,
            Long componentId, String eventTypes) {
        this(kind, value, arguments, label, eventHandlerId, componentId, eventTypes, 0L);
    }

    private RecordedStep(Kind kind, String value, String arguments, String label, long eventHandlerId,
            Long componentId, String eventTypes, long dotNetObjectId) {
        this.kind = kind;
        this.value = value;
        this.arguments = arguments == null ? "" : arguments;
        this.label = label;
        this.eventHandlerId = eventHandlerId;
        this.componentId = componentId;
        this.eventTypes = eventTypes == null ? "" : eventTypes;
        this.dotNetObjectId = dotNetObjectId;
    }

    public static RecordedStep connect(String url) {
        return new RecordedStep(Kind.CONNECT, url, "", "Blazor connect " + path(url), 0L, null, "");
    }

    public static RecordedStep navigate(String url) {
        return new RecordedStep(Kind.NAVIGATE, url, "", "Blazor go to " + path(url), 0L, null, "");
    }

    public static RecordedStep invoke(String target, String argumentsJson) {
        return new RecordedStep(Kind.INVOKE, target, argumentsJson, "Blazor " + target, 0L, null, "");
    }

    public static RecordedStep type(String inputValue, long eventHandlerId, Long componentId, String eventTypes) {
        return type(inputValue, eventHandlerId, componentId, eventTypes, 0L);
    }

    public static RecordedStep type(String inputValue, long eventHandlerId, Long componentId, String eventTypes,
            long dotNetObjectId) {
        String shown = inputValue == null ? "" : inputValue;
        String label = componentId == null
                ? "Blazor type #" + eventHandlerId + " = " + shown
                : "Blazor type c" + componentId + " = " + shown;
        return new RecordedStep(Kind.TYPE, shown, "", label, eventHandlerId, componentId, eventTypes, dotNetObjectId);
    }

    public static RecordedStep disconnect() {
        return new RecordedStep(Kind.DISCONNECT, "", "", "Blazor disconnect", 0L, null, "");
    }

    public Kind kind() {
        return kind;
    }

    public String value() {
        return value;
    }

    public String arguments() {
        return arguments;
    }

    public String label() {
        return label;
    }

    public long eventHandlerId() {
        return eventHandlerId;
    }

    public Long componentId() {
        return componentId;
    }

    public String eventTypes() {
        return eventTypes;
    }

    public long dotNetObjectId() {
        return dotNetObjectId;
    }

    private static String path(String url) {
        try {
            String path = com.blazemeter.jmeter.blazor.protocol.Urls.parse(url).getRawPath();
            if (path == null || path.isEmpty()) {
                return "/";
            }
            return path;
        } catch (IllegalArgumentException ex) {
            return url;
        }
    }
}
