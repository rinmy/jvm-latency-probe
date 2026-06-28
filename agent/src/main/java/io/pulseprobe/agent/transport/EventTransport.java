package io.pulseprobe.agent.transport;

import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/**
 * Async, non-blocking event transport.
 *
 * Events are written to a bounded ring-queue. A background writer thread
 * drains the queue and sends newline-delimited JSON over a TCP socket.
 * If the queue is full, events are dropped (never blocks the JVM under test).
 *
 * Protocol: one JSON object per line, sent to host:port.
 *
 * Example line:
 *   {"ts":1718000000000,"type":"GC_PAUSE","name":"jdk.GarbageCollection","duration_ns":4200000,"detail":"G1 Evacuation Pause"}
 */
public class EventTransport {

    private static final Logger LOG = Logger.getLogger(EventTransport.class.getName());
    private static final int QUEUE_CAPACITY = 65_536;

    public enum EventType {
        GC_PAUSE, LOCK_CONTENTION, ALLOCATION, COUNTER, GAUGE, HISTOGRAM
    }

    private final String host;
    private final int port;
    private final String apiKey;
    private final BlockingQueue<String> queue;
    private final Thread writerThread;

    private volatile Socket socket;
    private volatile OutputStream out;

    public EventTransport(String host, int port, String apiKey) {
        this.host = host;
        this.port = port;
        this.apiKey = apiKey;
        this.queue = new ArrayBlockingQueue<>(QUEUE_CAPACITY);

        this.writerThread = new Thread(this::writeLoop, "pulseprobe-transport");
        this.writerThread.setDaemon(true);
        this.writerThread.start();
    }

    public void emit(EventType type, String name, long value, long epochMs, String detail) {
        String json = String.format(
                "{\"ts\":%d,\"type\":\"%s\",\"name\":\"%s\",\"value\":%d,\"detail\":\"%s\"}",
                epochMs, type.name(), name, value, detail
        );
        enqueue(json);
    }

    public void emitCounter(String name, long value) {
        enqueue(String.format("{\"ts\":%d,\"type\":\"COUNTER\",\"name\":\"%s\",\"value\":%d}",
                Instant.now().toEpochMilli(), name, value));
    }

    public void emitGauge(String name, long value) {
        enqueue(String.format("{\"ts\":%d,\"type\":\"GAUGE\",\"name\":\"%s\",\"value\":%d}",
                Instant.now().toEpochMilli(), name, value));
    }

    public void emitHistogramSnapshot(
            long count, long p50, long p90, long p99, long p999, long p9999, long max) {
        String json = String.format(
                "{\"ts\":%d,\"type\":\"HISTOGRAM\",\"count\":%d,\"p50\":%d,\"p90\":%d,\"p99\":%d,\"p99_9\":%d,\"p99_99\":%d,\"max\":%d}",
                Instant.now().toEpochMilli(), count, p50, p90, p99, p999, p9999, max
        );
        enqueue(json);
    }

    public void flush() {
        // Drain remaining events with a short timeout
        long deadline = System.currentTimeMillis() + 2000;
        while (!queue.isEmpty() && System.currentTimeMillis() < deadline) {
            try { Thread.sleep(50); } catch (InterruptedException ignored) {}
        }
    }

    private void enqueue(String json) {
        // offer() never blocks — drop if full
        if (!queue.offer(json)) {
            // Dropped — counter could be emitted here
        }
    }

    private void writeLoop() {
        while (!Thread.currentThread().isInterrupted()) {
            try {
                ensureConnected();
                String event = queue.poll(100, TimeUnit.MILLISECONDS);
                if (event != null) {
                    writeEvent(event);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (IOException e) {
                LOG.warning("[PulseProbe] Transport error, reconnecting: " + e.getMessage());
                closeSocket();
                try { Thread.sleep(1000); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
            }
        }
    }

    private void ensureConnected() throws IOException {
        if (socket == null || socket.isClosed()) {
            socket = new Socket(host, port);
            socket.setTcpNoDelay(true);
            socket.setSendBufferSize(65536);
            out = socket.getOutputStream();
            // Send API key header if provided
            if (!apiKey.isBlank()) {
                writeEvent("{\"type\":\"AUTH\",\"key\":\"" + apiKey + "\"}");
            }
            LOG.info("[PulseProbe] Transport connected to " + host + ":" + port);
        }
    }

    private void writeEvent(String json) throws IOException {
        byte[] bytes = (json + "\n").getBytes(StandardCharsets.UTF_8);
        out.write(bytes);
        out.flush();
    }

    private void closeSocket() {
        try {
            if (socket != null) socket.close();
        } catch (IOException ignored) {}
        socket = null;
        out = null;
    }
}
