package io.pulseprobe.agent.histogram;

import io.pulseprobe.agent.transport.EventTransport;
import org.HdrHistogram.Histogram;
import org.HdrHistogram.Recorder;

import java.util.concurrent.TimeUnit;

/**
 * Lock-free latency recorder using HdrHistogram's Recorder.
 *
 * Designed for high-frequency recording from hot paths with minimal overhead.
 * Uses double-buffering internally — the recording histogram is swapped
 * atomically during snapshot, so no coordination is needed from callers.
 *
 * Resolution: 1ns to 30s, 3 significant figures.
 *
 * Usage:
 *   LatencyRecorder recorder = new LatencyRecorder();
 *   long start = System.nanoTime();
 *   // ... work ...
 *   recorder.record(System.nanoTime() - start);
 */
public class LatencyRecorder {

    // 1ns to 30s, 3 significant figures
    private static final long MAX_TRACKABLE_NS = TimeUnit.SECONDS.toNanos(30);
    private static final int SIGNIFICANT_FIGURES = 3;

    private final Recorder recorder;
    private Histogram inactiveHistogram;

    public LatencyRecorder() {
        this.recorder = new Recorder(MAX_TRACKABLE_NS, SIGNIFICANT_FIGURES);
        this.inactiveHistogram = new Histogram(MAX_TRACKABLE_NS, SIGNIFICANT_FIGURES);
    }

    /**
     * Record a latency value in nanoseconds.
     * Thread-safe, lock-free, <50ns overhead.
     */
    public void record(long latencyNs) {
        if (latencyNs > 0 && latencyNs <= MAX_TRACKABLE_NS) {
            recorder.recordValue(latencyNs);
        }
    }

    /**
     * Record with auto-timing. Returns start time for convenience.
     */
    public long startTiming() {
        return System.nanoTime();
    }

    public void stopTiming(long startNs) {
        record(System.nanoTime() - startNs);
    }

    /**
     * Atomically swap histograms, emit percentiles to transport.
     * Called on a background thread — never from hot path.
     */
    public void snapshot(EventTransport transport) {
        inactiveHistogram = recorder.getIntervalHistogram(inactiveHistogram);

        if (inactiveHistogram.getTotalCount() == 0) return;

        transport.emitHistogramSnapshot(
                inactiveHistogram.getTotalCount(),
                inactiveHistogram.getValueAtPercentile(50.0),
                inactiveHistogram.getValueAtPercentile(90.0),
                inactiveHistogram.getValueAtPercentile(99.0),
                inactiveHistogram.getValueAtPercentile(99.9),
                inactiveHistogram.getValueAtPercentile(99.99),
                inactiveHistogram.getMaxValue()
        );
    }
}
