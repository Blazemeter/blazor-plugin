package com.blazemeter.jmeter.blazor.recorder;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

class InputExpanderTest {

    @Test
    void expandsInputOnlyToOneFramePerCharacter() {
        List<InputExpander.Frame> frames = InputExpander.expand("test", 91L, 78L, "input");
        assertEquals(4, frames.size());
        assertEquals("t", frames.get(0).value());
        assertEquals("te", frames.get(1).value());
        assertEquals("tes", frames.get(2).value());
        assertEquals("test", frames.get(3).value());
        assertEquals("input", frames.get(3).eventName());
    }

    @Test
    void expandsResolvedLongerValue() {
        List<InputExpander.Frame> frames = InputExpander.expand("hello", 91L, 78L, "input");
        assertEquals(5, frames.size());
        assertEquals("hello", frames.get(4).value());
    }

    @Test
    void inputPlusChangeAppendsFinalChange() {
        List<InputExpander.Frame> frames = InputExpander.expand("Demo", 91L, 78L, "input,change");
        assertEquals(5, frames.size());
        assertEquals("input", frames.get(3).eventName());
        assertEquals("change", frames.get(4).eventName());
        assertEquals("Demo", frames.get(4).value());
    }

    @Test
    void changeOnlySendsOneFrame() {
        List<InputExpander.Frame> frames = InputExpander.expand("E57893", 38L, 76L, "change");
        assertEquals(1, frames.size());
        assertEquals("change", frames.get(0).eventName());
        assertEquals("E57893", frames.get(0).value());
    }
}
