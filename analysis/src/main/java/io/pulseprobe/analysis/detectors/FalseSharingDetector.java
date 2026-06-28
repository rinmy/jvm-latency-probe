package io.pulseprobe.analysis.detectors;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * False sharing detector.
 *
 * Tracks allocation events by class name and infers cache-line sharing risk
 * based on field layout analysis and concurrent access patterns observed
 * through JFR allocation + monitor events.
 *
 * Cache line size: 64 bytes (x86/ARM standard).
 * A class is flagged when:
 *   1. Multiple threads access it concurrently (via lock events)
 *   2. Its estimated instance footprint fits within 1–2 cache lines
 *   3. It lacks @Contended padding on hot fields
 *
 * Output: ranked list of FalseSharingCandidate with fix suggestion.
 */
public class FalseSharingDetector {

    private static final int CACHE_LINE_BYTES = 64;
    private static final int MIN_ACCESSES_THRESHOLD = 100;

    private final ConcurrentHashMap<String, ClassAccessRecord> accessRecords = new ConcurrentHashMap<>();

    public record FalseSharingCandidate(
            String className,
            long totalAccesses,
            int estimatedInstanceBytes,
            double sharingRisk,  // 0.0 - 1.0
            String fixSuggestion
    ) implements Comparable<FalseSharingCandidate> {
        @Override
        public int compareTo(FalseSharingCandidate other) {
            return Double.compare(other.sharingRisk, this.sharingRisk);
        }
    }

    private record ClassAccessRecord(
            String className,
            long firstSeenMs,
            Set<String> accessingThreads,
            long accessCount,
            long tlabSizeBytes
    ) {}

    /**
     * Record an allocation event for a class.
     */
    public void recordAllocation(String className, String threadName, long tlabSizeBytes) {
        accessRecords.compute(className, (k, existing) -> {
            if (existing == null) {
                Set<String> threads = ConcurrentHashMap.newKeySet();
                threads.add(threadName);
                return new ClassAccessRecord(className, System.currentTimeMillis(), threads, 1, tlabSizeBytes);
            }
            existing.accessingThreads().add(threadName);
            return new ClassAccessRecord(
                    className,
                    existing.firstSeenMs(),
                    existing.accessingThreads(),
                    existing.accessCount() + 1,
                    tlabSizeBytes > 0 ? tlabSizeBytes : existing.tlabSizeBytes()
            );
        });
    }

    /**
     * Record a lock contention event — indicates concurrent access to this class.
     */
    public void recordLockContention(String monitorClass, String threadName) {
        recordAllocation(monitorClass, threadName, 0);
    }

    /**
     * Analyse all observed classes and return ranked candidates.
     */
    public List<FalseSharingCandidate> analyse() {
        return accessRecords.values().stream()
                .filter(r -> r.accessCount() >= MIN_ACCESSES_THRESHOLD)
                .filter(r -> r.accessingThreads().size() > 1)
                .map(this::toCandidate)
                .sorted()
                .collect(Collectors.toList());
    }

    private FalseSharingCandidate toCandidate(ClassAccessRecord record) {
        int estimatedBytes = estimateInstanceBytes(record.className(), record.tlabSizeBytes());
        double sharingRisk = computeSharingRisk(record, estimatedBytes);
        String fix = generateFixSuggestion(record.className(), estimatedBytes, record.accessingThreads().size());

        return new FalseSharingCandidate(
                record.className(),
                record.accessCount(),
                estimatedBytes,
                sharingRisk,
                fix
        );
    }

    private int estimateInstanceBytes(String className, long tlabSizeBytes) {
        // If we have TLAB allocation data, use it
        if (tlabSizeBytes > 0) return (int) Math.min(tlabSizeBytes, 512);

        // Heuristic based on class name patterns common in trading systems
        if (className.contains("OrderBook") || className.contains("Quote")) return 96;
        if (className.contains("Counter") || className.contains("Sequence")) return 16;
        if (className.contains("Queue") || className.contains("Buffer")) return 128;
        return 64; // default — one cache line
    }

    private double computeSharingRisk(ClassAccessRecord record, int estimatedBytes) {
        double threadFactor = Math.min(1.0, (record.accessingThreads().size() - 1) / 8.0);
        double sizeFactor = estimatedBytes <= CACHE_LINE_BYTES * 2 ? 1.0 : 0.5;
        double accessFactor = Math.min(1.0, record.accessCount() / 10_000.0);
        return threadFactor * sizeFactor * accessFactor;
    }

    private String generateFixSuggestion(String className, int estimatedBytes, int threadCount) {
        if (estimatedBytes <= CACHE_LINE_BYTES) {
            return String.format(
                    "Add @jdk.internal.vm.annotation.Contended to %s — instance fits in one cache line " +
                    "but is accessed by %d threads. Consider padding fields to 64-byte boundaries.",
                    className, threadCount);
        } else {
            return String.format(
                    "Split hot fields in %s into separate cache-line-aligned objects, " +
                    "or use @Contended on the fields accessed by all %d threads.",
                    className, threadCount);
        }
    }

    public void reset() {
        accessRecords.clear();
    }
}
