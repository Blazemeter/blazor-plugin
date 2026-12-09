package com.blazemeter.jmeter.blazor.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class DispatchEventTest {

    @Test
    void parsesProgressiveInputFixture() throws Exception {
        DispatchEvent event = parseFixture("dispatch/input_Demo.json");
        assertNotNull(event);
        assertEquals(91L, event.eventHandlerId());
        assertEquals("input", event.eventName());
        assertEquals("Demo", event.valueAsString());
        assertEquals(78L, event.componentId());
        assertEquals("c:78", event.coalesceKey());
        assertTrue(DispatchEvent.isTextEntry(event));
    }

    @Test
    void parsesChangeWithStableHandler() throws Exception {
        DispatchEvent event = parseFixture("dispatch/change_E57893.json");
        assertNotNull(event);
        assertEquals(38L, event.eventHandlerId());
        assertEquals("change", event.eventName());
        assertEquals("E57893", event.valueAsString());
        assertEquals(76L, event.componentId());
        assertTrue(DispatchEvent.isTextEntry(event));
    }

    @Test
    void rejectsClickAndSubmitAsTextEntry() throws Exception {
        assertFalse(DispatchEvent.isTextEntry(parseFixture("dispatch/click.json")));
        assertFalse(DispatchEvent.isTextEntry(parseFixture("dispatch/submit.json")));
        assertFalse(DispatchEvent.isTextEntry(parseFixture("dispatch/change_bool_true.json")));
    }

    @Test
    void emptyArgsAreNotDispatchEvents() {
        assertNull(DispatchEvent.parseHubArguments(List.of("", "", "DispatchEventAsync", 0L, "[]")));
    }

    @Test
    void buildArgsJsonRoundTripsValue() {
        String json = DispatchEvent.buildArgsJson(91L, "input", 78L, "Demo");
        DispatchEvent event = DispatchEvent.parseHubArguments(DispatchEvent.hubArgumentsFor(json));
        assertNotNull(event);
        assertEquals("Demo", event.valueAsString());
        assertEquals(78L, event.componentId());
        assertEquals(91L, event.eventHandlerId());
    }

    private static DispatchEvent parseFixture(String resource) throws IOException {
        String argsJson = readResource(resource).trim();
        return DispatchEvent.parseHubArguments(DispatchEvent.hubArgumentsFor(argsJson));
    }

    private static String readResource(String name) throws IOException {
        try (InputStream in = DispatchEventTest.class.getClassLoader().getResourceAsStream(name)) {
            if (in == null) {
                throw new IOException("Missing classpath resource " + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
