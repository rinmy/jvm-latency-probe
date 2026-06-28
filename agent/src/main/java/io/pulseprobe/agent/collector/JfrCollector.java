package io.pulseprobe.agent.collector;

import io.pulseprobe.agent.histogram.LatencyRecorder;
import io.pulseprobe.agent.transport.EventTransport;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingStream;

import java.time.Duration;
import java.util.Set;
import java.util.logging.Logger;

/**
 * Streams JFR events relevant to latency analysis:
 * - GC pauses (GarbageCollection, GCPhasePause, SafepointBegin)
 * - Lock contention (JavaMonitorEnter, ThreadPark, JavaMonitorInflate)
 * - Memory pressure (ObjectAllocationInNewTLAB)
 */
public class JfrCollector implements Runnable {

    private static final Logger LOG = Logger.getLogger(JfrCollector.class.getName());

    private static final Set<String> GC_EVENTS = Set.of(
            "jdk.GarbageCollection",
            "jdk.GCPhasePause",
            "jdk.SafepointBegin"
    );

    private static final Set<String> LOCK_EVENTS = Set.of(
            "jdk.JavaMonitorEnter",
            "jdk.JavaMonitorInflate",
            "jdk.ThreadPark"
    );

    private static final Set<String> ALLOC_EVENTS = Set.of(
            "jdk.ObjectAllocationInNewTLAB",
            "jdk.ObjectAllocationOutsideTLAB"
    );

    private final LatencyRecorder recorder;
    private final EventTransport transport;

    public JfrCollector(LatencyRecorder recorder, EventTransport transport) {
        this.recorder = recorder;
        this.transport = transport;
    }

    @Override
    public void run() {
        try (RecordingStream rs = new RecordingStream()) {
            // GC events — always enable
            rs.enable("jdk.GarbageCollection").withThreshold(Duration.ofMillis(1));
            rs.enable("jdk.GCPhasePause").withThreshold(Duration.ofMillis(1));
            rs.enable("jdk.SafepointBegin");

            // Lock contention — threshold 10µs to avoid noise
            rs.enable("jdk.JavaMonitorEnter").withThreshold(Duration.ofNanos(10_000));
            rs.enable("jdk.JavaMonitorInflate");
            rs.enable("jdk.ThreadPark").withThreshold(Duration.ofNanos(10_000));

            // Allocation events — sample only
            rs.enable("jdk.ObjectAllocationInNewTLAB").withPeriod(Duration.ofMillis(100));

            rs.onEvent(this::handleEvent);

            LOG.info("[PulseProbe] JFR stream started.");
            rs.start();
        } catch (Exception e) {
            LOG.severe("[PulseProbe] JFR stream failed: " + e.getMessage());
        }
    }

    private void handleEvent(RecordedEvent event) {
        String name = event.getEventType().getName();

        if (GC_EVENTS.contains(name)) {
            handleGcEvent(event, name);
        } else if (LOCK_EVENTS.contains(name)) {
            handleLockEvent(event, name);
        } else if (ALLOC_EVENTS.contains(name)) {
            handleAllocEvent(event, name);
        }
    }

    private void handleGcEvent(RecordedEvent event, String name) {
        long durationNs = event.getDuration().toNanos();
        long startEpochMs = event.getStartTime().toEpochMilli();

        transport.emit(EventTransport.EventType.GC_PAUSE, name, durationNs, startEpochMs,
                event.hasField("cause") ? event.getString("cause") : "unknown");
    }

    private void handleLockEvent(RecordedEvent event, String name) {
        long durationNs = event.getDuration().toNanos();
        long startEpochMs = event.getStartTime().toEpochMilli();

        String monitorClass = "unknown";
        if (event.hasField("monitorClass") && event.getClass("monitorClass") != null) {
            monitorClass = event.getClass("monitorClass").getName();
        }

        transport.emit(EventTransport.EventType.LOCK_CONTENTION, name, durationNs, startEpochMs, monitorClass);
    }

    private void handleAllocEvent(RecordedEvent event, String name) {
        long tlabSize = event.hasField("tlabSize") ? event.getLong("tlabSize") : 0L;
        long startEpochMs = event.getStartTime().toEpochMilli();

        String allocClass = "unknown";
        if (event.hasField("objectClass") && event.getClass("objectClass") != null) {
            allocClass = event.getClass("objectClass").getName();
        }

        transport.emit(EventTransport.EventType.ALLOCATION, name, tlabSize, startEpochMs, allocClass);
    }
}
