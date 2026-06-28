package io.pulseprobe.analysis.detectors;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Lock Contention Ranker.
 *
 * Ranks Java monitors by TOTAL CUMULATIVE BLOCKED TIME across all threads,
 * not by contention frequency. Frequency-based ranking misleads: a lock
 * that blocks 1000 times for 1µs each (1ms total) is far less impactful
 * than a lock that blocks 10 times for 1ms each (10ms total).
 *
 * Also detects:
 * - ThreadPark patterns (LockSupport, condition variables)
 * - Monitor inflation events (thin→fat lock transitions)
 */
public class LockContentionRanker {

    public record LockEvent(
            String monitorClass,
            String stackTop,
            long durationNs,
            long timestampMs,
            String thread,
            EventKind kind
    ) {}

    public enum EventKind { MONITOR_ENTER, THREAD_PARK, MONITOR_INFLATE }

    public record LockRanking(
            String monitorClass,
            long totalBlockedNs,
            long contentionCount,
            long maxSingleBlockNs,
            long p99BlockNs,
            int distinctThreads,
            boolean hasInflation,
            String recommendation
    ) implements Comparable<LockRanking> {
        @Override
        public int compareTo(LockRanking other) {
            return Long.compare(other.totalBlockedNs, this.totalBlockedNs);
        }

        public double totalBlockedMs() { return totalBlockedNs / 1_000_000.0; }
    }

    private final ConcurrentHashMap<String, List<LockEvent>> eventsByClass = new ConcurrentHashMap<>();

    public void record(LockEvent event) {
        eventsByClass.computeIfAbsent(event.monitorClass(), k -> Collections.synchronizedList(new ArrayList<>()))
                .add(event);
    }

    public List<LockRanking> rank() {
        return eventsByClass.entrySet().stream()
                .map(e -> computeRanking(e.getKey(), e.getValue()))
                .sorted()
                .collect(Collectors.toList());
    }

    private LockRanking computeRanking(String monitorClass, List<LockEvent> events) {
        List<LockEvent> sorted = events.stream()
                .sorted(Comparator.comparingLong(LockEvent::durationNs))
                .toList();

        long totalBlocked = events.stream().mapToLong(LockEvent::durationNs).sum();
        long maxBlock = events.stream().mapToLong(LockEvent::durationNs).max().orElse(0);
        long p99Block = sorted.isEmpty() ? 0 : sorted.get((int)(sorted.size() * 0.99)).durationNs();
        int distinctThreads = (int) events.stream().map(LockEvent::thread).distinct().count();
        boolean hasInflation = events.stream().anyMatch(e -> e.kind() == EventKind.MONITOR_INFLATE);

        return new LockRanking(
                monitorClass,
                totalBlocked,
                events.size(),
                maxBlock,
                p99Block,
                distinctThreads,
                hasInflation,
                generateRecommendation(monitorClass, totalBlocked, events.size(), distinctThreads, hasInflation)
        );
    }

    private String generateRecommendation(String cls, long totalNs, long count, int threads, boolean inflation) {
        double totalMs = totalNs / 1_000_000.0;
        StringBuilder sb = new StringBuilder();

        if (inflation) {
            sb.append(String.format("%s has monitor inflation (thin→fat lock). ", cls));
            sb.append("Consider BiasedLocking (-XX:+UseBiasedLocking on JDK 15 or earlier) or refactor to java.util.concurrent. ");
        }

        if (threads > 4) {
            sb.append(String.format("Lock contended by %d threads totalling %.2fms across %d acquisitions. ", threads, totalMs, count));
            sb.append("Replace synchronized block with StampedLock (optimistic reads) or LongAdder if protecting a counter. ");
        } else {
            sb.append(String.format("%.2fms total block time across %d acquisitions. ", totalMs, count));
            sb.append("Consider ReentrantLock with tryLock() or redesigning to lock-free using AtomicReference/VarHandle.");
        }

        return sb.toString();
    }

    public void reset() {
        eventsByClass.clear();
    }
}
