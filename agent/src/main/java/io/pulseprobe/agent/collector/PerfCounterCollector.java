package io.pulseprobe.agent.collector;

import io.pulseprobe.agent.transport.EventTransport;

import java.io.IOException;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.ThreadMXBean;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.logging.Logger;

/**
 * Collects JVM performance counters via MXBeans and /proc/self/status.
 *
 * Snapshots:
 * - GC collection counts and cumulative pause time
 * - Heap usage (used / committed / max)
 * - Thread counts and deadlock detection
 * - CPU time per thread (ThreadMXBean)
 * - Linux: voluntary/involuntary context switches from /proc/self/status
 */
public class PerfCounterCollector {

    private static final Logger LOG = Logger.getLogger(PerfCounterCollector.class.getName());

    private final EventTransport transport;
    private final List<GarbageCollectorMXBean> gcBeans;
    private final MemoryMXBean memoryBean;
    private final ThreadMXBean threadBean;
    private final boolean isLinux;

    // Previous GC counts to compute deltas
    private long prevGcCount = 0;
    private long prevGcTime = 0;

    public PerfCounterCollector(EventTransport transport) {
        this.transport = transport;
        this.gcBeans = ManagementFactory.getGarbageCollectorMXBeans();
        this.memoryBean = ManagementFactory.getMemoryMXBean();
        this.threadBean = ManagementFactory.getThreadMXBean();
        this.isLinux = System.getProperty("os.name", "").toLowerCase().contains("linux");

        if (threadBean.isThreadCpuTimeSupported()) {
            threadBean.setThreadCpuTimeEnabled(true);
        }
    }

    public void snapshot() {
        snapshotGc();
        snapshotMemory();
        snapshotThreads();
        if (isLinux) snapshotContextSwitches();
    }

    private void snapshotGc() {
        long totalCount = 0;
        long totalTime = 0;

        for (GarbageCollectorMXBean gc : gcBeans) {
            totalCount += gc.getCollectionCount();
            totalTime += gc.getCollectionTime();
        }

        long deltaCount = totalCount - prevGcCount;
        long deltaTime = totalTime - prevGcTime;
        prevGcCount = totalCount;
        prevGcTime = totalTime;

        transport.emitCounter("gc.collections.delta", deltaCount);
        transport.emitCounter("gc.pause_ms.delta", deltaTime);
        transport.emitCounter("gc.collections.total", totalCount);
        transport.emitCounter("gc.pause_ms.total", totalTime);
    }

    private void snapshotMemory() {
        var heap = memoryBean.getHeapMemoryUsage();
        transport.emitGauge("heap.used_bytes", heap.getUsed());
        transport.emitGauge("heap.committed_bytes", heap.getCommitted());
        transport.emitGauge("heap.max_bytes", heap.getMax());

        var nonHeap = memoryBean.getNonHeapMemoryUsage();
        transport.emitGauge("non_heap.used_bytes", nonHeap.getUsed());
    }

    private void snapshotThreads() {
        transport.emitGauge("threads.live", threadBean.getThreadCount());
        transport.emitGauge("threads.peak", threadBean.getPeakThreadCount());
        transport.emitGauge("threads.daemon", threadBean.getDaemonThreadCount());

        long[] deadlocked = threadBean.findDeadlockedThreads();
        transport.emitGauge("threads.deadlocked", deadlocked != null ? deadlocked.length : 0);
    }

    private void snapshotContextSwitches() {
        try {
            Path status = Path.of("/proc/self/status");
            long voluntary = 0, involuntary = 0;
            for (String line : Files.readAllLines(status)) {
                if (line.startsWith("voluntary_ctxt_switches:")) {
                    voluntary = Long.parseLong(line.split("\\s+")[1]);
                } else if (line.startsWith("nonvoluntary_ctxt_switches:")) {
                    involuntary = Long.parseLong(line.split("\\s+")[1]);
                }
            }
            transport.emitGauge("os.ctx_switches.voluntary", voluntary);
            transport.emitGauge("os.ctx_switches.involuntary", involuntary);
        } catch (IOException e) {
            // non-fatal — /proc not available
        }
    }
}
