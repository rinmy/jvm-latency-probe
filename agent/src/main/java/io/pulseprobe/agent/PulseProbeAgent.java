package io.pulseprobe.agent;

import io.pulseprobe.agent.collector.JfrCollector;
import io.pulseprobe.agent.collector.PerfCounterCollector;
import io.pulseprobe.agent.histogram.LatencyRecorder;
import io.pulseprobe.agent.transport.EventTransport;

import java.lang.instrument.Instrumentation;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/**
 * PulseProbe JVM Agent entry point.
 *
 * Attach via: -javaagent:pulseprobe-agent.jar=host=localhost,port=7070,key=YOUR_KEY
 *
 * Options:
 *   host  — collector host (default: localhost)
 *   port  — collector port (default: 7070)
 *   key   — API key for hosted service (optional for local mode)
 *   rate  — histogram snapshot interval in seconds (default: 5)
 */
public class PulseProbeAgent {

    private static final Logger LOG = Logger.getLogger(PulseProbeAgent.class.getName());

    public static void premain(String agentArgs, Instrumentation inst) {
        start(agentArgs);
    }

    public static void agentmain(String agentArgs, Instrumentation inst) {
        start(agentArgs);
    }

    private static void start(String agentArgs) {
        AgentConfig config = AgentConfig.parse(agentArgs);
        LOG.info("[PulseProbe] Starting — host=" + config.host + " port=" + config.port);

        EventTransport transport = new EventTransport(config.host, config.port, config.apiKey);

        LatencyRecorder recorder = new LatencyRecorder();
        JfrCollector jfrCollector = new JfrCollector(recorder, transport);
        PerfCounterCollector perfCollector = new PerfCounterCollector(transport);

        // Start JFR streaming in background
        Thread jfrThread = new Thread(jfrCollector, "pulseprobe-jfr");
        jfrThread.setDaemon(true);
        jfrThread.start();

        // Schedule perf counter snapshots
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "pulseprobe-scheduler");
            t.setDaemon(true);
            return t;
        });

        scheduler.scheduleAtFixedRate(() -> {
            perfCollector.snapshot();
            recorder.snapshot(transport);
        }, config.snapshotRateSeconds, config.snapshotRateSeconds, TimeUnit.SECONDS);

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            LOG.info("[PulseProbe] Shutting down.");
            scheduler.shutdownNow();
            transport.flush();
        }));

        LOG.info("[PulseProbe] Connected. Sampling at 1ns resolution.");
    }

    public record AgentConfig(
            String host,
            int port,
            String apiKey,
            long snapshotRateSeconds
    ) {
        static AgentConfig parse(String args) {
            Map<String, String> params = new HashMap<>();
            if (args != null && !args.isBlank()) {
                for (String part : args.split(",")) {
                    String[] kv = part.split("=", 2);
                    if (kv.length == 2) params.put(kv[0].trim(), kv[1].trim());
                }
            }
            return new AgentConfig(
                    params.getOrDefault("host", "localhost"),
                    Integer.parseInt(params.getOrDefault("port", "7070")),
                    params.getOrDefault("key", ""),
                    Long.parseLong(params.getOrDefault("rate", "5"))
            );
        }
    }
}
