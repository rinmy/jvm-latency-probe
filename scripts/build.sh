#!/usr/bin/env bash
set -euo pipefail

echo "==> Building PulseProbe"

echo "--> [1/3] Building Rust core..."
cd rust-core
cargo build --release
cd ..

echo "--> [2/3] Building Java agent..."
cd agent
mvn -q package -DskipTests
cd ..

echo "--> [3/3] Building analysis module..."
cd analysis
mvn -q package -DskipTests
cd ..

echo ""
echo "Build complete:"
echo "  agent/target/pulseprobe-agent.jar"
echo "  rust-core/target/release/libpulseprobe_core.so  (Linux)"
echo "  rust-core/target/release/libpulseprobe_core.dylib (macOS)"
echo ""
echo "Attach to your JVM:"
echo "  java -javaagent:agent/target/pulseprobe-agent.jar=host=localhost,port=7070 -jar your-app.jar"
