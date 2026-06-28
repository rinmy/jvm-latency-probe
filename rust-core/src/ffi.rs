//! C-compatible FFI for Java Panama (Foreign Function & Memory API).
//!
//! Java 21 callers access these via MethodHandle + Arena:
//!
//! ```java
//! SymbolLookup lib = SymbolLookup.libraryLookup("pulseprobe_core", Arena.global());
//! MethodHandle tryPublish = linker.downcallHandle(
//!     lib.find("pp_ring_try_publish").orElseThrow(),
//!     FunctionDescriptor.of(JAVA_BOOLEAN, ADDRESS, ADDRESS, JAVA_INT)
//! );
//! ```

use crate::ring_buffer::{RingBuffer, SLOT_SIZE};
use crate::perf::PerfCounterReader;
use std::slice;

/// Allocate a new ring buffer on the heap. Caller owns the pointer.
/// Free with `pp_ring_free`.
#[no_mangle]
pub extern "C" fn pp_ring_alloc() -> *mut RingBuffer {
    Box::into_raw(RingBuffer::new())
}

/// Free a ring buffer previously allocated with `pp_ring_alloc`.
///
/// # Safety
/// `ptr` must be a valid pointer from `pp_ring_alloc` and must not be
/// used after this call.
#[no_mangle]
pub unsafe extern "C" fn pp_ring_free(ptr: *mut RingBuffer) {
    if !ptr.is_null() {
        drop(Box::from_raw(ptr));
    }
}

/// Publish `len` bytes from `data` to the ring buffer.
/// Returns 1 on success, 0 if full.
///
/// # Safety
/// `ptr` must be valid; `data` must point to at least `len` bytes.
#[no_mangle]
pub unsafe extern "C" fn pp_ring_try_publish(
    ptr: *mut RingBuffer,
    data: *const u8,
    len: i32,
) -> i32 {
    if ptr.is_null() || data.is_null() || len <= 0 { return 0; }
    let slice = slice::from_raw_parts(data, len as usize);
    if (*ptr).try_publish(slice) { 1 } else { 0 }
}

/// Consume one event from the ring buffer into `out_buf` (must be >= 256 bytes).
/// Returns the number of bytes written, or 0 if empty.
///
/// # Safety
/// `ptr` must be valid; `out_buf` must point to at least 256 bytes.
#[no_mangle]
pub unsafe extern "C" fn pp_ring_try_consume(
    ptr: *mut RingBuffer,
    out_buf: *mut u8,
) -> i32 {
    if ptr.is_null() || out_buf.is_null() { return 0; }
    let mut arr = [0u8; SLOT_SIZE];
    match (*ptr).try_consume(&mut arr) {
        Some(len) => {
            let out = slice::from_raw_parts_mut(out_buf, len);
            out.copy_from_slice(&arr[..len]);
            len as i32
        }
        None => 0,
    }
}

/// Returns the number of unconsumed events in the ring buffer.
#[no_mangle]
pub unsafe extern "C" fn pp_ring_available(ptr: *const RingBuffer) -> u64 {
    if ptr.is_null() { return 0; }
    (*ptr).available()
}

/// Read perf counters into the provided output pointers.
/// All pointers must be non-null u64 output locations.
#[no_mangle]
pub unsafe extern "C" fn pp_perf_read(
    out_voluntary: *mut u64,
    out_involuntary: *mut u64,
) -> i32 {
    let reader = PerfCounterReader::new();
    match reader.read() {
        Ok(snap) => {
            if !out_voluntary.is_null() { *out_voluntary = snap.voluntary_ctx_switches; }
            if !out_involuntary.is_null() { *out_involuntary = snap.involuntary_ctx_switches; }
            1
        }
        Err(_) => 0,
    }
}
