//! PulseProbe Core — lock-free ring buffer and perf bindings.
//!
//! This crate provides:
//! - [`RingBuffer`]: a single-producer, multi-consumer lock-free ring buffer
//!   for streaming JFR events from the JVM agent with minimal overhead.
//! - [`PerfCounterReader`]: zero-copy reader for Linux perf_event counters
//!   (cache misses, LLC misses, context switches).
//!
//! # Safety
//! The ring buffer uses raw atomics and cache-line padding. It is designed
//! for use via Java Panama FFI (Java 21+) — the JVM agent allocates the
//! buffer in off-heap memory and passes a pointer to this library.

pub mod ring_buffer;
pub mod perf;
pub mod ffi;

pub use ring_buffer::RingBuffer;
pub use perf::PerfCounterReader;
