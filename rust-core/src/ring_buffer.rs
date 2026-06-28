//! Lock-free single-producer, multi-consumer ring buffer.
//!
//! Cache-line padded to avoid false sharing between producer and consumer
//! sequence numbers. Slot size is fixed at 256 bytes to hold a serialised
//! JFR event (JSON line).
//!
//! Based on the LMAX Disruptor pattern — the same design as SharedDisruptor.

use std::cell::UnsafeCell;
use std::sync::atomic::{AtomicU64, Ordering};

/// Cache line size on x86-64 and ARM (both use 64-byte lines).
const CACHE_LINE: usize = 64;

/// Fixed slot payload size. Must be a power of two.
pub const SLOT_SIZE: usize = 256;

/// Number of slots. Must be a power of two.
pub const RING_SIZE: usize = 65_536; // 64K slots = 16MB

/// A single slot in the ring buffer.
#[repr(C, align(64))]
pub struct Slot {
    pub sequence: AtomicU64,
    pub len: u32,
    _pad: [u8; 4],
    pub data: [u8; SLOT_SIZE - 16],
}

static_assert_size!(Slot, SLOT_SIZE);

/// Cache-line padded sequence number.
#[repr(C, align(64))]
struct PaddedSequence {
    value: AtomicU64,
    _pad: [u8; CACHE_LINE - 8],
}

impl PaddedSequence {
    const fn new(v: u64) -> Self {
        Self { value: AtomicU64::new(v), _pad: [0u8; CACHE_LINE - 8] }
    }
}

/// Single-producer, multi-consumer ring buffer.
pub struct RingBuffer {
    slots: Box<[UnsafeCell<Slot>; RING_SIZE]>,
    producer: PaddedSequence,
    consumer: PaddedSequence,
}

// SAFETY: We enforce SPMC discipline externally.
unsafe impl Send for RingBuffer {}
unsafe impl Sync for RingBuffer {}

impl RingBuffer {
    pub fn new() -> Box<Self> {
        let slots: Vec<UnsafeCell<Slot>> = (0..RING_SIZE)
            .map(|i| UnsafeCell::new(Slot {
                sequence: AtomicU64::new(i as u64),
                len: 0,
                _pad: [0u8; 4],
                data: [0u8; SLOT_SIZE - 16],
            }))
            .collect();

        Box::new(Self {
            // SAFETY: size is known at compile time
            slots: unsafe { Box::from_raw(Box::into_raw(slots.into_boxed_slice()) as *mut _) },
            producer: PaddedSequence::new(0),
            consumer: PaddedSequence::new(0),
        })
    }

    /// Try to publish `data` to the ring buffer.
    /// Returns `true` on success, `false` if the buffer is full.
    ///
    /// Only ONE thread may call `try_publish` at a time (single producer).
    pub fn try_publish(&self, data: &[u8]) -> bool {
        if data.len() > SLOT_SIZE - 16 { return false; }

        let seq = self.producer.value.load(Ordering::Relaxed);
        let slot_idx = (seq as usize) & (RING_SIZE - 1);

        // SAFETY: single producer — no concurrent write to this slot.
        let slot = unsafe { &mut *self.slots[slot_idx].get() };

        // Check consumer hasn't wrapped around
        let expected_seq = seq.wrapping_sub(RING_SIZE as u64);
        if slot.sequence.load(Ordering::Acquire) != expected_seq && seq >= RING_SIZE as u64 {
            return false; // Buffer full
        }

        let len = data.len();
        slot.len = len as u32;
        slot.data[..len].copy_from_slice(data);

        // Publish: store the sequence number so consumers can see it.
        slot.sequence.store(seq + 1, Ordering::Release);
        self.producer.value.store(seq + 1, Ordering::Release);
        true
    }

    /// Try to consume one event from the ring buffer.
    /// Returns `Some(len)` on success; `len` bytes are written into `out`.
    ///
    /// Multiple threads may call `try_consume` concurrently (multi-consumer).
    pub fn try_consume(&self, out: &mut [u8; SLOT_SIZE]) -> Option<usize> {
        loop {
            let seq = self.consumer.value.load(Ordering::Relaxed);
            let slot_idx = (seq as usize) & (RING_SIZE - 1);

            // SAFETY: read-only access to a published slot.
            let slot = unsafe { &*self.slots[slot_idx].get() };

            if slot.sequence.load(Ordering::Acquire) != seq + 1 {
                return None; // No new data
            }

            // CAS to claim this sequence
            match self.consumer.value.compare_exchange_weak(
                seq, seq + 1, Ordering::AcqRel, Ordering::Relaxed
            ) {
                Ok(_) => {
                    let len = slot.len as usize;
                    out[..len].copy_from_slice(&slot.data[..len]);
                    // Release the slot back to producer
                    slot.sequence.store(seq.wrapping_add(RING_SIZE as u64), Ordering::Release);
                    return Some(len);
                }
                Err(_) => continue, // Another consumer claimed it first
            }
        }
    }

    pub fn producer_sequence(&self) -> u64 {
        self.producer.value.load(Ordering::Relaxed)
    }

    pub fn consumer_sequence(&self) -> u64 {
        self.consumer.value.load(Ordering::Relaxed)
    }

    pub fn available(&self) -> u64 {
        self.producer_sequence().saturating_sub(self.consumer_sequence())
    }
}

impl Default for RingBuffer {
    fn default() -> Self {
        *Self::new()
    }
}

// Compile-time size assertion macro
macro_rules! static_assert_size {
    ($t:ty, $size:expr) => {
        const _: () = assert!(std::mem::size_of::<$t>() == $size);
    };
}
use static_assert_size;

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_publish_consume_roundtrip() {
        let rb = RingBuffer::new();
        let payload = b"hello pulseprobe";
        assert!(rb.try_publish(payload));

        let mut out = [0u8; SLOT_SIZE];
        let len = rb.try_consume(&mut out).expect("should have data");
        assert_eq!(&out[..len], payload);
    }

    #[test]
    fn test_empty_returns_none() {
        let rb = RingBuffer::new();
        let mut out = [0u8; SLOT_SIZE];
        assert!(rb.try_consume(&mut out).is_none());
    }

    #[test]
    fn test_fill_and_detect_full() {
        let rb = RingBuffer::new();
        let payload = [0u8; 16];
        let mut published = 0usize;
        for _ in 0..RING_SIZE + 10 {
            if rb.try_publish(&payload) { published += 1; }
        }
        // Should have accepted exactly RING_SIZE entries
        assert_eq!(published, RING_SIZE);
    }
}
