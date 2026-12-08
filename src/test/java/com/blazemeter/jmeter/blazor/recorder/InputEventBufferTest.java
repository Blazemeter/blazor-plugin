package com.blazemeter.jmeter.blazor.recorder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.blazemeter.jmeter.blazor.protocol.BlazorPack;
import com.blazemeter.jmeter.blazor.protocol.DispatchEvent;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class InputEventBufferTest {

    @Test
    void coalescesProgressiveInputsDespiteChangingHandlerIds() throws Exception {
        List<RecordedStep> idle = new CopyOnWriteArrayList<>();
        try (InputEventBuffer buffer = new InputEventBuffer(idle::add, 5_000)) {
            List<RecordedStep> flushed = new ArrayList<>();
            for (String name : List.of("input_D", "input_De", "input_Dem", "input_Demo")) {
                flushed.addAll(buffer.offer(event(name)));
            }
            assertTrue(flushed.isEmpty());
            List<RecordedStep> done = buffer.flush();
            assertEquals(1, done.size());
            assertEquals(RecordedStep.Kind.TYPE, done.get(0).kind());
            assertEquals("Demo", done.get(0).value());
            assertEquals(78L, done.get(0).componentId());
            assertEquals(91L, done.get(0).eventHandlerId());
            assertEquals("input", done.get(0).eventTypes());
        }
    }

    @Test
    void changeFlushesImmediately() throws Exception {
        try (InputEventBuffer buffer = new InputEventBuffer(step -> {
        }, 5_000)) {
            List<RecordedStep> flushed = buffer.offer(event("change_E57893"));
            assertEquals(1, flushed.size());
            assertEquals("E57893", flushed.get(0).value());
            assertEquals("change", flushed.get(0).eventTypes());
        }
    }

    @Test
    void switchingComponentFlushesPreviousField() throws Exception {
        try (InputEventBuffer buffer = new InputEventBuffer(step -> {
        }, 5_000)) {
            buffer.offer(event("input_D"));
            List<RecordedStep> flushed = buffer.offer(event("change_E57893"));
            assertEquals(2, flushed.size());
            assertEquals("D", flushed.get(0).value());
            assertEquals("E57893", flushed.get(1).value());
        }
    }

    @Test
    void idleTimeoutFlushesOpenInput() throws Exception {
        List<RecordedStep> idle = new CopyOnWriteArrayList<>();
        try (InputEventBuffer buffer = new InputEventBuffer(idle::add, 80)) {
            buffer.offer(event("input_Demo"));
            assertTrue(buffer.isOpen());
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (idle.isEmpty() && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
            assertEquals(1, idle.size());
            assertEquals("Demo", idle.get(0).value());
        }
    }

    @Test
    void userStepsWithBufferEmitSingleTypeForProgressiveInputs() throws Exception {
        try (InputEventBuffer buffer = new InputEventBuffer(step -> {
        }, 5_000)) {
            for (String name : List.of("input_D", "input_De", "input_Dem", "input_Demo")) {
                byte[] frame = BlazorPack.invocation(null, DispatchEvent.HUB_METHOD,
                        DispatchEvent.hubArgumentsFor(read(name)));
                assertTrue(RecordingProxy.userSteps(frame, "https://localhost:7121/", buffer).isEmpty());
            }
            List<RecordedStep> steps = buffer.flush();
            assertEquals(1, steps.size());
            assertEquals("Demo", steps.get(0).value());
        }
    }

    private static DispatchEvent event(String fixture) throws IOException {
        return DispatchEvent.parseHubArguments(DispatchEvent.hubArgumentsFor(read(fixture)));
    }

    private static String read(String fixture) throws IOException {
        String path = "dispatch/" + fixture + ".json";
        try (InputStream in = InputEventBufferTest.class.getClassLoader().getResourceAsStream(path)) {
            if (in == null) {
                throw new IOException("Missing " + path);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).trim();
        }
    }
}
