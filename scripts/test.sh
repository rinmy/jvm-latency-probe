#!/usr/bin/env bash
set -euo pipefail

echo "==> Running tests"

echo "--> Rust tests..."
cd rust-core && cargo test && cd ..

echo "--> Java agent tests..."
cd agent && mvn -q test && cd ..

echo "--> Analysis tests..."
cd analysis && mvn -q test && cd ..

echo "All tests passed."
