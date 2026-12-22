package com.blazemeter.jmeter.blazor.recorder;

import com.blazemeter.jmeter.blazor.protocol.DispatchEvent;
import java.util.ArrayList;
import java.util.List;

/**
 * Turns a resolved input value into the progressive Blazor dispatch frames a
 * real browser would send for {@code oninput} (and optional trailing {@code change}).
 */
public final class InputExpander {

    private InputExpander() {
    }

    public static List<Frame> expand(String resolvedValue, long eventHandlerId, Long componentId,
            String eventTypes) {
        return expand(resolvedValue, eventHandlerId, componentId, eventTypes, 0L);
    }

    public static List<Frame> expand(String resolvedValue, long eventHandlerId, Long componentId,
            String eventTypes, long dotNetObjectId) {
        String value = resolvedValue == null ? "" : resolvedValue;
        List<String> types = DispatchEvent.splitEventTypes(eventTypes);
        boolean progressive = types.contains("input");
        boolean includeChange = types.contains("change") || !progressive;

        List<Frame> frames = new ArrayList<>();
        if (progressive) {
            frames.addAll(progressiveInputFrames(value, eventHandlerId, componentId, dotNetObjectId));
        }
        if (includeChange) {
            frames.add(frame(eventHandlerId, "change", componentId, value, dotNetObjectId));
        }
        return frames;
    }

    private static List<Frame> progressiveInputFrames(String value, long eventHandlerId, Long componentId,
            long dotNetObjectId) {
        if (value.isEmpty()) {
            return List.of(frame(eventHandlerId, "input", componentId, "", dotNetObjectId));
        }
        List<Frame> frames = new ArrayList<>(value.length());
        for (int i = 1; i <= value.length(); i++) {
            frames.add(frame(eventHandlerId, "input", componentId, value.substring(0, i), dotNetObjectId));
        }
        return frames;
    }

    private static Frame frame(long eventHandlerId, String eventName, Long componentId, String value,
            long dotNetObjectId) {
        String argsJson = DispatchEvent.buildArgsJson(eventHandlerId, eventName, componentId, value);
        return new Frame(eventName, value, argsJson, DispatchEvent.hubArgumentsFor(argsJson, dotNetObjectId));
    }

    public record Frame(String eventName, String value, String argsJson, List<Object> hubArguments) {
        public String label() {
            return "Blazor " + eventName + " = " + value;
        }
    }
}
