# jvm-latency-probe (PulseProbe)

> One JVM flag. Ranked latency fixes at p99.9 precision.

PulseProbe is an open-source JVM latency profiler that detects and ranks:

- **False sharing** — cache-line contention across threads
- **GC pause correlation** — pause events overlaid on latency percentiles
- **Lock contention** — monitors ranked by total blocked time, not frequency

```bash
-javaagent:pulseprobe-agent.jar=key=YOUR_API_KEY
```

## Architecture

```
Client JVM                Ingestion              Analysis            Delivery
─────────────────         ──────────────         ────────────        ──────────
-javaagent JAR      →     gRPC Collector   →     GC Correlator  →   Dashboard
JFR Event Stream          Event Parser           False Share        PDF Report
perf counters             Classifier             Lock Ranker        Alerts
HDR Histogram             Kafka/Disruptor        TimescaleDB
Rust ring buffer
```

## Modules

| Module | Language | Purpose |
|--------|----------|---------|
| `agent/` | Java 21 | JVM agent: JFR streaming, histogram, transport |
| `rust-core/` | Rust | Lock-free ring buffer, perf counter bindings |
| `analysis/` | Java 21 | Detectors: false sharing, GC, lock contention |
| `dashboard/` | HTML/JS | Single-file latency dashboard |

## Quick Start

### Build the agent

```bash
./scripts/build.sh
```

### Attach to your JVM

```bash
java -javaagent:agent/target/pulseprobe-agent.jar=host=localhost,port=7070 \
     -jar your-app.jar
```

### Run the analysis server

```bash
cd analysis
mvn spring-boot:run
```

### Open the dashboard

```bash
open dashboard/index.html
```

## Development

### Requirements

- Java 21+
- Maven 3.9+
- Rust 1.78+ (for rust-core)

```bash
# Build everything
./scripts/build.sh

# Run tests
./scripts/test.sh
```

## Detector Details

### False Sharing Detector

Analyses JFR `DataEvent` and `ObjectAllocationInNewTLAB` events, cross-referenced with `@Contended` annotations and field offsets. Outputs cache-line-aligned fix candidates.

### GC Pause Correlator

Streams `GarbageCollection`, `GCPhasePause`, and `SafepointBegin` JFR events. Overlays pause windows against HDR histogram snapshots to compute per-pause p99 latency impact.

### Lock Contention Ranker

Captures `JavaMonitorEnter`, `ThreadPark`, and `JavaMonitorInflate` events. Ranks locks by total cumulative blocked time across all threads at p99.9 — not by call frequency.

## License

Apache 2.0 — use freely, contribute back.
