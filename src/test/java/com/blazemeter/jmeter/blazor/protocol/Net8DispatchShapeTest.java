package com.blazemeter.jmeter.blazor.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.blazemeter.jmeter.blazor.recorder.InputEventBuffer;
import com.blazemeter.jmeter.blazor.recorder.RecordedStep;
import com.blazemeter.jmeter.blazor.recorder.RecordingProxy;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class Net8DispatchShapeTest {

    @Test
    void parsesTaskTrackProChangeShape() {
        String argsJson = "[{\"eventHandlerId\":7,\"eventName\":\"change\",\"eventFieldInfo\":{\"componentId\":13,\"fieldValue\":\"Demo\"}},{\"value\":\"Demo\"}]";
        List<Object> hub = Arrays.asList("1", null, "DispatchEventAsync", 1L, argsJson);
        DispatchEvent event = DispatchEvent.parseHubArguments(hub);
        assertNotNull(event);
        assertTrue(DispatchEvent.isTextEntry(event));
        assertEquals("Demo", event.valueAsString());
        assertEquals(13L, event.componentId());
    }

    @Test
    void userStepsEmitsTypeForNet8Change() {
        String argsJson = "[{\"eventHandlerId\":7,\"eventName\":\"change\",\"eventFieldInfo\":{\"componentId\":13,\"fieldValue\":\"Demo\"}},{\"value\":\"Demo\"}]";
        byte[] frame = BlazorPack.invocation(null, "BeginInvokeDotNetFromJS",
                Arrays.asList("1", null, "DispatchEventAsync", 1L, argsJson));
        try (InputEventBuffer buffer = new InputEventBuffer(step -> {}, 5000)) {
            List<RecordedStep> steps = RecordingProxy.userSteps(frame, "http://localhost:5019/users", buffer);
            assertEquals(1, steps.size());
            assertEquals(RecordedStep.Kind.TYPE, steps.get(0).kind());
            assertEquals("Demo", steps.get(0).value());
            assertEquals(1L, steps.get(0).dotNetObjectId());
        }
    }

    @Test
    void typeReplayUsesTheRendererObjectTheBrowserDispatchedTo() {
        List<com.blazemeter.jmeter.blazor.recorder.InputExpander.Frame> frames =
                com.blazemeter.jmeter.blazor.recorder.InputExpander.expand("Lab", 16L, 23L, "change", 1L);
        List<Object> hub = frames.get(0).hubArguments();
        assertEquals(null, hub.get(1));
        assertEquals("DispatchEventAsync", hub.get(2));
        assertEquals(1L, hub.get(3));
        assertEquals(1L, DispatchEvent.parseHubArguments(hub).dotNetObjectId());
    }

    @Test
    void typeReplayKeepsTheOlderShapeWithoutARecordedObject() {
        List<Object> hub = com.blazemeter.jmeter.blazor.recorder.InputExpander.expand("Lab", 16L, 23L, "change")
                .get(0).hubArguments();
        assertEquals("", hub.get(1));
        assertEquals(0L, hub.get(3));
    }

    @Test
    void roundTripThroughMessagePackKeepsArgsJsonString() {
        String argsJson = "[{\"eventHandlerId\":7,\"eventName\":\"change\",\"eventFieldInfo\":{\"componentId\":13,\"fieldValue\":\"Demo\"}},{\"value\":\"Demo\"}]";
        byte[] frame = BlazorPack.invocation(null, "BeginInvokeDotNetFromJS",
                Arrays.asList("1", null, "DispatchEventAsync", 1L, argsJson));
        List<Object> decoded = BlazorPack.arguments(BlazorPack.decode(frame).get(0));
        assertEquals(5, decoded.size());
        assertTrue(decoded.get(4) instanceof String);
        DispatchEvent event = DispatchEvent.parseHubArguments(decoded);
        assertNotNull(event);
        assertEquals("Demo", event.valueAsString());
    }
}
