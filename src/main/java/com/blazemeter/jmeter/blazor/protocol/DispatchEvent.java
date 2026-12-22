package com.blazemeter.jmeter.blazor.protocol;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * One {@code DispatchEventAsync} browser event extracted from a
 * {@code BeginInvokeDotNetFromJS} hub invocation.
 */
public final class DispatchEvent {

    public static final String HUB_METHOD = "BeginInvokeDotNetFromJS";
    public static final String DISPATCH = "DispatchEventAsync";

    private final long eventHandlerId;
    private final String eventName;
    private final Object value;
    private final Long componentId;
    private final Object fieldValue;
    private final String argsJson;
    private final List<Object> hubArguments;

    private DispatchEvent(long eventHandlerId, String eventName, Object value, Long componentId,
            Object fieldValue, String argsJson, List<Object> hubArguments) {
        this.eventHandlerId = eventHandlerId;
        this.eventName = eventName == null ? "" : eventName;
        this.value = value;
        this.componentId = componentId;
        this.fieldValue = fieldValue;
        this.argsJson = argsJson == null ? "[]" : argsJson;
        // .NET 8 may pass null assemblyName; List.copyOf / List.of reject nulls.
        this.hubArguments = java.util.Collections.unmodifiableList(new ArrayList<>(hubArguments));
    }

    /**
     * Parses hub arguments of {@code BeginInvokeDotNetFromJS}. Returns null when
     * the invocation is not a DispatchEventAsync with a usable event payload.
     */
    public static DispatchEvent parseHubArguments(List<Object> hubArguments) {
        if (!isDispatchInvocation(hubArguments)) {
            return null;
        }
        ParsedArgs args = parseArgs(hubArguments.get(4));
        if (args == null) {
            return null;
        }
        Map<?, ?> event = args.event();
        Object handler = event.get("eventHandlerId");
        if (!(handler instanceof Number number)) {
            return null;
        }
        FieldInfo fieldInfo = fieldInfo(event.get("eventFieldInfo"));
        return new DispatchEvent(
                number.longValue(),
                stringOrEmpty(event.get("eventName")),
                args.browserValue(),
                fieldInfo.componentId(),
                fieldInfo.fieldValue(),
                args.argsJson(),
                hubArguments);
    }

    private static boolean isDispatchInvocation(List<Object> hubArguments) {
        return hubArguments != null
                && hubArguments.size() >= 5
                && DISPATCH.equals(String.valueOf(hubArguments.get(2)));
    }

    private static ParsedArgs parseArgs(Object rawArgs) {
        String argsJson;
        Object parsed;
        if (rawArgs instanceof String string) {
            argsJson = string;
            try {
                parsed = Json.parse(string);
            } catch (RuntimeException ex) {
                return null;
            }
        } else {
            argsJson = Json.write(rawArgs);
            parsed = rawArgs;
        }
        if (!(parsed instanceof List<?> list) || list.isEmpty() || !(list.get(0) instanceof Map<?, ?> event)) {
            return null;
        }
        return new ParsedArgs(argsJson, event, browserValue(list));
    }

    private static Object browserValue(List<?> payload) {
        if (payload.size() > 1 && payload.get(1) instanceof Map<?, ?> browserEvent) {
            return browserEvent.get("value");
        }
        return null;
    }

    private static FieldInfo fieldInfo(Object raw) {
        if (!(raw instanceof Map<?, ?> info)) {
            return FieldInfo.EMPTY;
        }
        Long componentId = null;
        Object component = info.get("componentId");
        if (component instanceof Number componentNumber) {
            componentId = componentNumber.longValue();
        }
        return new FieldInfo(componentId, info.get("fieldValue"));
    }

    private static String stringOrEmpty(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    public static boolean isTextEntry(DispatchEvent event) {
        if (event == null) {
            return false;
        }
        String name = event.eventName();
        if (!"input".equals(name) && !"change".equals(name)) {
            return false;
        }
        Object value = event.value();
        return value != null && !(value instanceof Boolean);
    }

    public String coalesceKey() {
        if (componentId != null) {
            return "c:" + componentId;
        }
        return "h:" + eventHandlerId;
    }

    public String valueAsString() {
        if (value == null) {
            return fieldValue == null ? "" : String.valueOf(fieldValue);
        }
        return String.valueOf(value);
    }

    public long eventHandlerId() {
        return eventHandlerId;
    }

    public String eventName() {
        return eventName;
    }

    public Object value() {
        return value;
    }

    public Long componentId() {
        return componentId;
    }

    public Object fieldValue() {
        return fieldValue;
    }

    public String argsJson() {
        return argsJson;
    }

    public List<Object> hubArguments() {
        return hubArguments;
    }

    /** Renderer object the browser dispatched to; 0 for the older static call. */
    public long dotNetObjectId() {
        return hubArguments.size() > 3 && hubArguments.get(3) instanceof Number number ? number.longValue() : 0L;
    }

    /**
     * Builds the double-encoded argsJson Blazor expects for one progressive frame.
     */
    public static String buildArgsJson(long eventHandlerId, String eventName, Long componentId, String fieldValue) {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("eventHandlerId", eventHandlerId);
        event.put("eventName", eventName);
        event.put("eventFieldInfo", componentId == null ? null : fieldInfoMap(componentId, fieldValue));
        Map<String, Object> browserEvent = new LinkedHashMap<>();
        browserEvent.put("value", fieldValue);
        return Json.write(List.of(event, browserEvent));
    }

    private static Map<String, Object> fieldInfoMap(long componentId, String fieldValue) {
        Map<String, Object> fieldInfo = new LinkedHashMap<>();
        fieldInfo.put("componentId", componentId);
        fieldInfo.put("fieldValue", fieldValue);
        return fieldInfo;
    }

    public static List<Object> hubArgumentsFor(String argsJson) {
        return hubArgumentsFor(argsJson, 0L);
    }

    /**
     * .NET 8 dispatches events to the renderer's interop object ({@code dotNetObjectId} 1) with a null
     * assembly name; an empty assembly with object 0 makes the server reject the call.
     */
    public static List<Object> hubArgumentsFor(String argsJson, long dotNetObjectId) {
        List<Object> arguments = new ArrayList<>(5);
        arguments.add("");
        arguments.add(dotNetObjectId > 0 ? null : "");
        arguments.add(DISPATCH);
        arguments.add(dotNetObjectId > 0 ? dotNetObjectId : 0L);
        arguments.add(argsJson == null ? "[]" : argsJson);
        return arguments;
    }

    public static String joinEventTypes(Set<String> types) {
        if (types == null || types.isEmpty()) {
            return "change";
        }
        Set<String> ordered = new LinkedHashSet<>();
        if (types.contains("input")) {
            ordered.add("input");
        }
        if (types.contains("change")) {
            ordered.add("change");
        }
        ordered.addAll(types);
        return String.join(",", ordered);
    }

    public static List<String> splitEventTypes(String eventTypes) {
        if (eventTypes == null || eventTypes.isBlank()) {
            return List.of("change");
        }
        List<String> types = new ArrayList<>();
        for (String part : eventTypes.split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty() && !types.contains(trimmed)) {
                types.add(trimmed);
            }
        }
        return types.isEmpty() ? List.of("change") : types;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof DispatchEvent that)) {
            return false;
        }
        return eventHandlerId == that.eventHandlerId
                && Objects.equals(eventName, that.eventName)
                && Objects.equals(value, that.value)
                && Objects.equals(componentId, that.componentId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(eventHandlerId, eventName, value, componentId);
    }

    private record ParsedArgs(String argsJson, Map<?, ?> event, Object browserValue) {
    }

    private record FieldInfo(Long componentId, Object fieldValue) {
        static final FieldInfo EMPTY = new FieldInfo(null, null);
    }
}
