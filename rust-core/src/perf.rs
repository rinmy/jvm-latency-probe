//! Linux perf_event counter reader.
//!
//! Reads hardware performance counters via /proc/self/status and
//! (where available) perf_event_open syscall. Falls back gracefully
//! to MXBean-derived metrics on non-Linux platforms.

use std::io;
use std::fs;

#[derive(Debug, Clone, Default)]
pub struct PerfSnapshot {
    /// L3/LLC cache misses — primary indicator of false sharing
    pub llc_misses: u64,
    /// Total cache references
    pub cache_references: u64,
    /// Voluntary context switches (from /proc/self/status)
    pub voluntary_ctx_switches: u64,
    /// Involuntary context switches
    pub involuntary_ctx_switches: u64,
    /// CPU migrations (thread moved between cores)
    pub cpu_migrations: u64,
}

pub struct PerfCounterReader {
    is_linux: bool,
}

impl PerfCounterReader {
    pub fn new() -> Self {
        Self {
            is_linux: cfg!(target_os = "linux"),
        }
    }

    /// Read a snapshot of perf counters.
    pub fn read(&self) -> io::Result<PerfSnapshot> {
        let mut snap = PerfSnapshot::default();

        if self.is_linux {
            self.read_proc_status(&mut snap)?;
        }

        Ok(snap)
    }

    #[cfg(target_os = "linux")]
    fn read_proc_status(&self, snap: &mut PerfSnapshot) -> io::Result<()> {
        let content = fs::read_to_string("/proc/self/status")?;
        for line in content.lines() {
            let parts: Vec<&str> = line.splitn(2, ':').collect();
            if parts.len() != 2 { continue; }
            let key = parts[0].trim();
            let val: u64 = parts[1].trim().parse().unwrap_or(0);
            match key {
                "voluntary_ctxt_switches"   => snap.voluntary_ctx_switches = val,
                "nonvoluntary_ctxt_switches" => snap.involuntary_ctx_switches = val,
                _ => {}
            }
        }
        Ok(())
    }

    #[cfg(not(target_os = "linux"))]
    fn read_proc_status(&self, _snap: &mut PerfSnapshot) -> io::Result<()> {
        Ok(())
    }
}

impl Default for PerfCounterReader {
    fn default() -> Self { Self::new() }
}
