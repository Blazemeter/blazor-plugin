package com.blazemeter.jmeter.blazor.recorder;

import com.blazemeter.jmeter.blazor.protocol.DispatchEvent;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Coalesces progressive Blazor text {@code input}/{@code change} events into one
 * {@link RecordedStep} per field. The coalesce key prefers {@code componentId}
 * (some apps change {@code eventHandlerId} on every keystroke).
 *
 * <p>Synchronous flushes are returned to the caller. The idle timer delivers
 * through {@code idleListener} because no caller is waiting then.
 */
public final class InputEventBuffer implements AutoCloseable {

    public static final long DEFAULT_IDLE_MS = 400L;

    private final long idleMs;
    private final Consumer<RecordedStep> idleListener;
    private final ScheduledExecutorService scheduler;
    private final Object lock = new Object();
    private final AtomicLong generation = new AtomicLong();

    private String openKey;
    private long eventHandlerId;
    private long dotNetObjectId;
    private Long componentId;
    private String value = "";
    private final Set<String> eventTypes = new LinkedHashSet<>();
    private ScheduledFuture<?> idleFlush;

    public InputEventBuffer(Consumer<RecordedStep> idleListener) {
        this(idleListener, DEFAULT_IDLE_MS);
    }

    public InputEventBuffer(Consumer<RecordedStep> idleListener, long idleMs) {
        this.idleListener = idleListener;
        this.idleMs = Math.max(50L, idleMs);
        this.scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "blazor-input-buffer");
            thread.setDaemon(true);
            return thread;
        });
    }

    /**
     * Absorbs a text-entry event. Returns steps flushed immediately (previous
     * field, or this field on {@code change}).
     */
    public List<RecordedStep> offer(DispatchEvent event) {
        if (event == null || !DispatchEvent.isTextEntry(event)) {
            return optionalStep(take());
        }
        synchronized (lock) {
            return absorbLocked(event);
        }
    }

    private List<RecordedStep> absorbLocked(DispatchEvent event) {
        List<RecordedStep> flushed = new ArrayList<>();
        String key = event.coalesceKey();
        if (openKey != null && !openKey.equals(key)) {
            addIfPresent(flushed, takeLocked());
        }
        remember(event, key);
        cancelIdleLocked();
        if ("change".equals(event.eventName())) {
            addIfPresent(flushed, takeLocked());
        } else {
            scheduleIdleLocked();
        }
        return flushed;
    }

    private void remember(DispatchEvent event, String key) {
        openKey = key;
        eventHandlerId = event.eventHandlerId();
        componentId = event.componentId();
        value = event.valueAsString();
        dotNetObjectId = event.dotNetObjectId();
        eventTypes.add(event.eventName());
    }

    private static List<RecordedStep> optionalStep(RecordedStep step) {
        return step == null ? List.of() : List.of(step);
    }

    private static void addIfPresent(List<RecordedStep> steps, RecordedStep step) {
        if (step != null) {
            steps.add(step);
        }
    }

    public List<RecordedStep> flush() {
        return optionalStep(take());
    }

    public boolean isOpen() {
        synchronized (lock) {
            return openKey != null;
        }
    }

    @Override
    public void close() {
        List<RecordedStep> leftover = flush();
        for (RecordedStep step : leftover) {
            if (idleListener != null) {
                idleListener.accept(step);
            }
        }
        scheduler.shutdownNow();
    }

    private RecordedStep take() {
        synchronized (lock) {
            return takeLocked();
        }
    }

    private RecordedStep takeLocked() {
        cancelIdleLocked();
        if (openKey == null) {
            return null;
        }
        RecordedStep step = RecordedStep.type(value, eventHandlerId, componentId,
                DispatchEvent.joinEventTypes(eventTypes), dotNetObjectId);
        openKey = null;
        value = "";
        componentId = null;
        eventHandlerId = 0L;
        dotNetObjectId = 0L;
        eventTypes.clear();
        return step;
    }

    private void scheduleIdleLocked() {
        long ticket = generation.incrementAndGet();
        idleFlush = scheduler.schedule(() -> {
            if (generation.get() != ticket) {
                return;
            }
            RecordedStep step = take();
            if (step != null && idleListener != null) {
                idleListener.accept(step);
            }
        }, idleMs, TimeUnit.MILLISECONDS);
    }

    private void cancelIdleLocked() {
        if (idleFlush != null) {
            idleFlush.cancel(false);
            idleFlush = null;
        }
        generation.incrementAndGet();
    }
}
