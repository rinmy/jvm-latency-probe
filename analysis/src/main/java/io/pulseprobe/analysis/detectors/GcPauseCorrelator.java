package io.pulseprobe.analysis.detectors;

import java.util.*;
import java.util.stream.Collectors;

/**
 * GC Pause Correlator.
 *
 * Correlates GC pause events with latency histogram snapshots to compute
 * the p99 latency impact attributable to each pause.
 *
 * Algorithm:
 *   For each GC pause window [start, start+duration]:
 *     Find all histogram snapshots that overlap the window
 *     Compare p99 during pause vs baseline p99 (rolling 60s average)
 *     Impact = max(p99_during_pause - baseline_p99, 0)
 */
public class GcPauseCorrelator {

    public record GcPauseEvent(
            long startMs,
            long durationNs,
            String cause,
            String gcName
    ) {}

    public record HistogramSnapshot(
            long timestampMs,
            long p50, long p90, long p99, long p999, long p9999, long max,
            long count
    ) {}

    public record PauseImpact(
            GcPauseEvent pause,
            long baselineP99Ns,
            long peakP99Ns,
            long impactNs,
            double impactRatio,
            String recommendation
    ) implements Comparable<PauseImpact> {
        @Override
        public int compareTo(PauseImpact other) {
            return Long.compare(other.impactNs, this.impactNs);
        }
    }

    private final Deque<GcPauseEvent> pauses = new ArrayDeque<>();
    private final Deque<HistogramSnapshot> snapshots = new ArrayDeque<>();

    // Rolling baseline window: 60 seconds
    private static final long BASELINE_WINDOW_MS = 60_000;
    private static final long PAUSE_CONTEXT_WINDOW_MS = 5_000;

    public void recordPause(long startMs, long durationNs, String cause, String gcName) {
        pauses.addLast(new GcPauseEvent(startMs, durationNs, cause, gcName));
        evict();
    }

    public void recordSnapshot(HistogramSnapshot snapshot) {
        snapshots.addLast(snapshot);
        evict();
    }

    public List<PauseImpact> correlate() {
        List<HistogramSnapshot> snapList = new ArrayList<>(snapshots);
        if (snapList.size() < 2) return Collections.emptyList();

        long baselineP99 = computeBaselineP99(snapList);

        return new ArrayList<>(pauses).stream()
                .map(pause -> correlatePause(pause, snapList, baselineP99))
                .filter(impact -> impact.impactNs() > 0)
                .sorted()
                .collect(Collectors.toList());
    }

    private long computeBaselineP99(List<HistogramSnapshot> snapshots) {
        return (long) snapshots.stream()
                .mapToLong(HistogramSnapshot::p99)
                .average()
                .orElse(0);
    }

    private PauseImpact correlatePause(GcPauseEvent pause, List<HistogramSnapshot> snapshots, long baselineP99) {
        long pauseEnd = pause.startMs() + (pause.durationNs() / 1_000_000);

        long peakP99 = snapshots.stream()
                .filter(s -> s.timestampMs() >= pause.startMs() - PAUSE_CONTEXT_WINDOW_MS
                        && s.timestampMs() <= pauseEnd + PAUSE_CONTEXT_WINDOW_MS)
                .mapToLong(HistogramSnapshot::p99)
                .max()
                .orElse(baselineP99);

        long impactNs = Math.max(0, peakP99 - baselineP99);
        double ratio = baselineP99 > 0 ? (double) peakP99 / baselineP99 : 1.0;

        return new PauseImpact(pause, baselineP99, peakP99, impactNs, ratio,
                generateRecommendation(pause, impactNs, ratio));
    }

    private String generateRecommendation(GcPauseEvent pause, long impactNs, double ratio) {
        long pauseMs = pause.durationNs() / 1_000_000;

        if (pause.gcName().contains("ZGC") || pause.gcName().contains("Shenandoah")) {
            return String.format("Concurrent GC pause of %dms (%.1fx p99 impact). " +
                    "Check allocation rate — concurrent phase may be losing the race. " +
                    "Consider -XX:SoftMaxHeapSize to leave headroom.", pauseMs, ratio);
        }
        if (pause.gcName().contains("G1")) {
            return String.format("G1 pause of %dms caused by '%s' (%.1fx p99 impact). " +
                    "Try -XX:MaxGCPauseMillis=10 and review region size with -XX:G1HeapRegionSize.",
                    pauseMs, pause.cause(), ratio);
        }
        return String.format("GC pause of %dms (%.1fx p99 impact). " +
                "Consider switching to ZGC: -XX:+UseZGC for sub-ms pauses.", pauseMs, ratio);
    }

    private void evict() {
        long cutoff = System.currentTimeMillis() - BASELINE_WINDOW_MS * 10;
        while (!pauses.isEmpty() && pauses.peekFirst().startMs() < cutoff) pauses.pollFirst();
        while (!snapshots.isEmpty() && snapshots.peekFirst().timestampMs() < cutoff) snapshots.pollFirst();
    }
}
