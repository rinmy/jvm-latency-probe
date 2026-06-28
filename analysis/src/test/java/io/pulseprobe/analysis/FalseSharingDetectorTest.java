package io.pulseprobe.analysis;

import io.pulseprobe.analysis.detectors.FalseSharingDetector;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class FalseSharingDetectorTest {

    @Test
    void singleThreadAccessNotFlagged() {
        var detector = new FalseSharingDetector();
        for (int i = 0; i < 200; i++) {
            detector.recordAllocation("com.example.Counter", "thread-1", 16);
        }
        List<FalseSharingDetector.FalseSharingCandidate> results = detector.analyse();
        assertTrue(results.isEmpty(), "Single-thread access should not be flagged");
    }

    @Test
    void multiThreadAccessFlagged() {
        var detector = new FalseSharingDetector();
        for (int i = 0; i < 200; i++) {
            detector.recordAllocation("com.example.OrderBook", "thread-" + (i % 4), 64);
        }
        List<FalseSharingDetector.FalseSharingCandidate> results = detector.analyse();
        assertFalse(results.isEmpty(), "Multi-thread concurrent access should be flagged");
        assertEquals("com.example.OrderBook", results.get(0).className());
        assertTrue(results.get(0).sharingRisk() > 0);
    }

    @Test
    void rankingByRisk() {
        var detector = new FalseSharingDetector();
        // High contention class
        for (int i = 0; i < 500; i++)
            detector.recordAllocation("com.example.HotCounter", "thread-" + (i % 8), 16);
        // Lower contention class
        for (int i = 0; i < 150; i++)
            detector.recordAllocation("com.example.ColdQueue", "thread-" + (i % 2), 128);

        List<FalseSharingDetector.FalseSharingCandidate> results = detector.analyse();
        assertTrue(results.size() >= 2);
        assertTrue(results.get(0).sharingRisk() >= results.get(1).sharingRisk(),
                "Results should be ranked by risk descending");
    }
}
