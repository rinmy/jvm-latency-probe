package io.pulseprobe.analysis;

import io.pulseprobe.analysis.detectors.LockContentionRanker;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class LockContentionRankerTest {

    @Test
    void rankedByTotalBlockedTime() {
        var ranker = new LockContentionRanker();

        // Lock A: many short blocks
        for (int i = 0; i < 1000; i++) {
            ranker.record(new LockContentionRanker.LockEvent(
                    "com.example.LockA", "method()", 1_000L,
                    System.currentTimeMillis(), "thread-" + (i % 3),
                    LockContentionRanker.EventKind.MONITOR_ENTER));
        }

        // Lock B: few long blocks — higher total
        for (int i = 0; i < 10; i++) {
            ranker.record(new LockContentionRanker.LockEvent(
                    "com.example.LockB", "method()", 5_000_000L,
                    System.currentTimeMillis(), "thread-" + (i % 2),
                    LockContentionRanker.EventKind.MONITOR_ENTER));
        }

        List<LockContentionRanker.LockRanking> rankings = ranker.rank();
        assertFalse(rankings.isEmpty());
        assertEquals("com.example.LockB", rankings.get(0).monitorClass(),
                "LockB has higher total blocked time and should rank first");
    }

    @Test
    void inflationDetected() {
        var ranker = new LockContentionRanker();
        ranker.record(new LockContentionRanker.LockEvent(
                "com.example.Inflated", "run()", 100_000L,
                System.currentTimeMillis(), "thread-1",
                LockContentionRanker.EventKind.MONITOR_INFLATE));

        List<LockContentionRanker.LockRanking> rankings = ranker.rank();
        assertFalse(rankings.isEmpty());
        assertTrue(rankings.get(0).hasInflation());
    }
}
