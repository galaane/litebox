use std::borrow::Cow;
use std::fs::{File, OpenOptions};
use std::io::{BufWriter, Write};
use std::net::Ipv4Addr;
use std::num::NonZeroUsize;
#[cfg(unix)]
use std::os::unix::fs::OpenOptionsExt;
#[cfg(unix)]
use std::os::unix::io::AsRawFd;
use std::path::{Component, Path, PathBuf};
use std::ptr::NonNull;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, RwLock};

use sha2::{Digest, Sha256};
use url::Url;

use crate::error::LiteBoxCoreError;

const SNAPSHOT_MAGIC: [u8; 8] = *b"LBBLK1\0\0";
const SNAPSHOT_FORMAT_VERSION: u32 = 1;
const SNAPSHOT_HEADER_LEN: usize = 56;
const SNAPSHOT_SPAN_BYTES: usize = 6;
const MAX_SNAPSHOT_BYTES: usize = 64 * 1024 * 1024;
static SNAPSHOT_TEMP_SEQ: AtomicU64 = AtomicU64::new(0);

const EXCLUDED_HOSTS: [&str; 12] = [
    "0.0.0.0",
    "broadcasthost",
    "ip6-allhosts",
    "ip6-allnodes",
    "ip6-allrouters",
    "ip6-localhost",
    "ip6-localnet",
    "ip6-loopback",
    "ip6-mcastprefix",
    "local",
    "localhost",
    "localhost.localdomain",
];

#[derive(Debug, Clone, uniffi::Record)]
pub struct ParsedHostsResult {
    pub hosts_newline_joined: String,
    pub host_count: u64,
}

/// Compact sorted UTF-8 string arena avoiding per-host heap `String` overhead across 22 sandboxes.
#[derive(Default)]
struct CompactHostTable {
    arena: String,
    spans: Vec<(u32, u16)>,
}

impl CompactHostTable {
    fn from_sorted_unique<S: AsRef<str>>(items: &[S]) -> Self {
        let total_bytes = items
            .iter()
            .fold(0usize, |acc, s| acc.saturating_add(s.as_ref().len()))
            .min(u32::MAX as usize);
        let mut arena = String::with_capacity(total_bytes);
        let mut spans = Vec::with_capacity(items.len());
        for item in items {
            let s = item.as_ref();
            let off = arena.len();
            if !off
                .checked_add(s.len())
                .is_some_and(|n| n <= u32::MAX as usize)
            {
                break;
            }
            let (Ok(off_u32), Ok(len_u16)) = (u32::try_from(off), u16::try_from(s.len())) else {
                break;
            };
            arena.push_str(s);
            spans.push((off_u32, len_u16));
        }
        Self { arena, spans }
    }

    fn from_unsorted_cow_vec(mut items: Vec<Cow<'_, str>>) -> Self {
        items.retain(|s| !s.is_empty() && s.len() <= u16::MAX as usize);
        items.sort_unstable();
        items.dedup();
        Self::from_sorted_unique(&items)
    }

    fn contains(&self, needle: &str) -> bool {
        self.spans
            .binary_search_by(|&(off, len)| {
                let start = off as usize;
                let end = start.saturating_add(len as usize);
                self.arena.get(start..end).unwrap_or("").cmp(needle)
            })
            .is_ok()
    }

    fn len(&self) -> u64 {
        self.spans.len() as u64
    }

    fn is_empty(&self) -> bool {
        self.spans.is_empty()
    }
}

#[cfg(unix)]
struct MappedSnapshot {
    ptr: NonNull<u8>,
    len: usize,
}

#[cfg(unix)]
// SAFETY: `MappedSnapshot` holds an immutable `PROT_READ | MAP_SHARED` file mapping for an
// unlinked/pinned inode; no mutation occurs through `ptr` and `munmap` runs once in `Drop`.
unsafe impl Send for MappedSnapshot {}

#[cfg(unix)]
// SAFETY: Read-only shared memory pages can be safely queried concurrently across threads.
unsafe impl Sync for MappedSnapshot {}

#[cfg(unix)]
impl Drop for MappedSnapshot {
    fn drop(&mut self) {
        // SAFETY: `self.ptr` and `self.len` were returned by `libc::mmap` with `self.len >= SNAPSHOT_HEADER_LEN`.
        unsafe {
            let _ = libc::munmap(self.ptr.as_ptr().cast::<libc::c_void>(), self.len);
        }
    }
}

#[cfg(unix)]
impl MappedSnapshot {
    fn map_file(file: &File, len: usize) -> Result<Self, LiteBoxCoreError> {
        // SAFETY: `file` is an open regular file descriptor of size `len >= SNAPSHOT_HEADER_LEN`;
        // `PROT_READ | MAP_SHARED` creates a read-only shared mapping without mutating process memory.
        let raw = unsafe {
            libc::mmap(
                std::ptr::null_mut(),
                len,
                libc::PROT_READ,
                libc::MAP_SHARED,
                file.as_raw_fd(),
                0,
            )
        };
        if raw == libc::MAP_FAILED {
            let err = std::io::Error::last_os_error();
            return Err(LiteBoxCoreError::SnapshotIo {
                reason: format!("mmap failed: {err}"),
            });
        }
        let Some(ptr) = NonNull::new(raw.cast::<u8>()) else {
            return Err(LiteBoxCoreError::SnapshotIo {
                reason: "mmap returned null pointer".to_string(),
            });
        };
        Ok(Self { ptr, len })
    }

    fn as_bytes(&self) -> &[u8] {
        // SAFETY: `self.ptr` points to a valid `len`-byte read-only `mmap` alive for `&self`.
        unsafe { std::slice::from_raw_parts(self.ptr.as_ptr(), self.len) }
    }
}

#[cfg(not(unix))]
struct MappedSnapshot {
    bytes: Box<[u8]>,
}

#[cfg(not(unix))]
impl MappedSnapshot {
    fn map_file(file: &File, len: usize) -> Result<Self, LiteBoxCoreError> {
        use std::io::Read;
        let mut buf = Vec::with_capacity(len);
        let mut reader = file.take((len + 1) as u64);
        reader
            .read_to_end(&mut buf)
            .map_err(|e| LiteBoxCoreError::SnapshotIo {
                reason: format!("failed to read snapshot: {e}"),
            })?;
        Ok(Self {
            bytes: buf.into_boxed_slice(),
        })
    }

    fn as_bytes(&self) -> &[u8] {
        &self.bytes
    }
}

fn decode_packed_span(spans_bytes: &[u8], idx: usize) -> Option<(usize, usize)> {
    let base = idx.checked_mul(SNAPSHOT_SPAN_BYTES)?;
    let slice = spans_bytes.get(base..base + SNAPSHOT_SPAN_BYTES)?;
    let off = u32::from_le_bytes([slice[0], slice[1], slice[2], slice[3]]) as usize;
    let len = u16::from_le_bytes([slice[4], slice[5]]) as usize;
    Some((off, len))
}

enum HostTable {
    Owned(CompactHostTable),
    Mapped {
        mapping: Arc<MappedSnapshot>,
        spans_start: usize,
        spans_count: usize,
        arena_start: usize,
        arena_len: usize,
    },
}

impl Default for HostTable {
    fn default() -> Self {
        Self::Owned(CompactHostTable::default())
    }
}

impl HostTable {
    fn contains(&self, needle: &str) -> bool {
        match self {
            Self::Owned(table) => table.contains(needle),
            Self::Mapped {
                mapping,
                spans_start,
                spans_count,
                arena_start,
                arena_len,
            } => {
                let bytes = mapping.as_bytes();
                let Some(spans_bytes) = spans_count
                    .checked_mul(SNAPSHOT_SPAN_BYTES)
                    .and_then(|span_bytes| spans_start.checked_add(span_bytes))
                    .and_then(|end| bytes.get(*spans_start..end))
                else {
                    return false;
                };
                let Some(arena_bytes) = arena_start
                    .checked_add(*arena_len)
                    .and_then(|end| bytes.get(*arena_start..end))
                else {
                    return false;
                };

                let needle_bytes = needle.as_bytes();
                let mut low = 0usize;
                let mut high = *spans_count;
                while low < high {
                    let mid = low + (high - low) / 2;
                    let Some((off, len)) = decode_packed_span(spans_bytes, mid) else {
                        return false;
                    };
                    let Some(entry) = off
                        .checked_add(len)
                        .and_then(|end| arena_bytes.get(off..end))
                    else {
                        return false;
                    };
                    match entry.cmp(needle_bytes) {
                        std::cmp::Ordering::Less => low = mid + 1,
                        std::cmp::Ordering::Greater => high = mid,
                        std::cmp::Ordering::Equal => return true,
                    }
                }
                false
            }
        }
    }

    fn len(&self) -> u64 {
        match self {
            Self::Owned(table) => table.len(),
            Self::Mapped { spans_count, .. } => *spans_count as u64,
        }
    }

    fn is_empty(&self) -> bool {
        self.len() == 0
    }

    fn is_snapshot_backed(&self) -> bool {
        matches!(self, Self::Mapped { .. })
    }
}

fn any_suffix_in_table(domain: &str, min_suffix_len: usize, table: &HostTable) -> bool {
    let mut candidate = domain;
    loop {
        if table.contains(candidate) {
            return true;
        }
        let Some(dot_idx) = candidate.find('.') else {
            return false;
        };
        let next = &candidate[dot_idx + 1..];
        if next.len() < min_suffix_len {
            return false;
        }
        candidate = next;
    }
}

#[derive(Default)]
struct PslRules {
    exact: CompactHostTable,
    wildcards: CompactHostTable,
    exceptions: CompactHostTable,
}

#[derive(Default)]
struct BlockerState {
    blocked_hosts: HostTable,
    exception_hosts: HostTable,
}

#[derive(uniffi::Object)]
pub struct ContentBlockerEngine {
    psl: PslRules,
    state: RwLock<BlockerState>,
}

fn normalize_psl_rule(rule: &str) -> Option<Cow<'_, str>> {
    let trimmed = rule.trim();
    if trimmed.is_empty() {
        return None;
    }
    if trimmed.is_ascii() {
        if trimmed.bytes().any(|b| b.is_ascii_uppercase()) {
            Some(Cow::Owned(trimmed.to_ascii_lowercase()))
        } else {
            Some(Cow::Borrowed(trimmed))
        }
    } else if let Ok(url::Host::Domain(domain)) = url::Host::parse(trimmed) {
        Some(Cow::Owned(domain))
    } else {
        None
    }
}

enum DomainByteClass {
    Invalid,
    AsciiLower,
    AsciiHasUpper,
    NonAscii,
}

fn classify_stripped_domain(stripped: &str) -> DomainByteClass {
    let bytes = stripped.as_bytes();
    let (Some(&first), Some(&last)) = (bytes.first(), bytes.last()) else {
        return DomainByteClass::Invalid;
    };
    if first == b'.' || last == b'.' || first == b'[' || last == b']' {
        return DomainByteClass::Invalid;
    }

    let mut prev_dot = false;
    let mut is_ascii = true;
    let mut all_ipv4_chars = true;
    let mut has_upper = false;

    for &b in bytes {
        if b >= 0x80 {
            is_ascii = false;
            all_ipv4_chars = false;
            prev_dot = false;
            continue;
        }
        if b == b':'
            || b.is_ascii_whitespace()
            || b.is_ascii_control()
            || matches!(b, b'/' | b'\\' | b'?' | b'#' | b'@')
        {
            return DomainByteClass::Invalid;
        }
        if b == b'.' {
            if prev_dot {
                return DomainByteClass::Invalid;
            }
            prev_dot = true;
        } else {
            prev_dot = false;
            if !b.is_ascii_digit() {
                all_ipv4_chars = false;
            }
            if b.is_ascii_uppercase() {
                has_upper = true;
            }
        }
    }

    if is_ascii {
        if all_ipv4_chars && stripped.parse::<Ipv4Addr>().is_ok() {
            DomainByteClass::Invalid
        } else if has_upper {
            DomainByteClass::AsciiHasUpper
        } else {
            DomainByteClass::AsciiLower
        }
    } else {
        DomainByteClass::NonAscii
    }
}

fn normalize_non_ascii_domain(stripped: &str) -> Option<String> {
    match url::Host::parse(stripped) {
        Ok(url::Host::Domain(domain))
            if !domain.is_empty()
                && !domain.starts_with('.')
                && !domain.ends_with('.')
                && !domain.contains("..") =>
        {
            Some(domain)
        }
        _ => None,
    }
}

fn normalize_domain_host(host: &str) -> Option<Cow<'_, str>> {
    let trimmed = host.trim();
    // Accept a single trailing FQDN dot, while rejecting `example.com..` via `classify_stripped_domain`.
    let stripped = trimmed.strip_suffix('.').unwrap_or(trimmed);
    match classify_stripped_domain(stripped) {
        DomainByteClass::Invalid => None,
        DomainByteClass::AsciiLower => Some(Cow::Borrowed(stripped)),
        DomainByteClass::AsciiHasUpper => Some(Cow::Owned(stripped.to_ascii_lowercase())),
        DomainByteClass::NonAscii => normalize_non_ascii_domain(stripped).map(Cow::Owned),
    }
}

fn with_normalized_domain_host<R>(host: &str, f: impl FnOnce(&str) -> R) -> Option<R> {
    let trimmed = host.trim();
    let stripped = trimmed.strip_suffix('.').unwrap_or(trimmed);
    match classify_stripped_domain(stripped) {
        DomainByteClass::Invalid => None,
        DomainByteClass::AsciiLower => Some(f(stripped)),
        DomainByteClass::AsciiHasUpper => {
            if stripped.len() <= 256 {
                let mut stack = [0u8; 256];
                for (dst, &src) in stack.iter_mut().zip(stripped.as_bytes()) {
                    *dst = src.to_ascii_lowercase();
                }
                std::str::from_utf8(&stack[..stripped.len()]).ok().map(f)
            } else {
                let owned = stripped.to_ascii_lowercase();
                Some(f(&owned))
            }
        }
        DomainByteClass::NonAscii => normalize_non_ascii_domain(stripped).map(|d| f(&d)),
    }
}

fn normalize_and_dedup_hosts<'a>(iter: impl IntoIterator<Item = &'a str>) -> Vec<Cow<'a, str>> {
    let mut items: Vec<Cow<'a, str>> = iter
        .into_iter()
        .filter_map(normalize_domain_host)
        .filter(|s| !s.is_empty() && s.len() <= u16::MAX as usize)
        .collect();
    items.sort_unstable();
    items.dedup();
    items
}

fn validate_snapshot_path(snapshot_path: &str) -> Result<&Path, LiteBoxCoreError> {
    if snapshot_path.trim().is_empty() {
        return Err(LiteBoxCoreError::InvalidSnapshot {
            reason: "snapshot path must not be blank".to_string(),
        });
    }
    if snapshot_path.contains('\0') {
        return Err(LiteBoxCoreError::InvalidSnapshot {
            reason: "snapshot path must not contain NUL bytes".to_string(),
        });
    }
    let path = Path::new(snapshot_path);
    if path.components().any(|c| matches!(c, Component::ParentDir)) {
        return Err(LiteBoxCoreError::InvalidSnapshot {
            reason: "snapshot path must not contain parent directory traversal".to_string(),
        });
    }
    Ok(path)
}

fn verify_snapshot_spans(
    spans_bytes: &[u8],
    count: usize,
    arena_str: &str,
    label: &str,
) -> Result<(), LiteBoxCoreError> {
    let mut prev: Option<&str> = None;
    for idx in 0..count {
        let (off, len) = decode_packed_span(spans_bytes, idx).ok_or_else(|| {
            LiteBoxCoreError::InvalidSnapshot {
                reason: format!("{label} span {idx} out of span table bounds"),
            }
        })?;
        if len == 0 {
            return Err(LiteBoxCoreError::InvalidSnapshot {
                reason: format!("{label} span {idx} has zero length"),
            });
        }
        let end = off
            .checked_add(len)
            .filter(|&e| e <= arena_str.len())
            .ok_or_else(|| LiteBoxCoreError::InvalidSnapshot {
                reason: format!("{label} span {idx} exceeds arena length"),
            })?;
        let slice = arena_str
            .get(off..end)
            .ok_or_else(|| LiteBoxCoreError::InvalidSnapshot {
                reason: format!("{label} span {idx} does not align to UTF-8 boundaries"),
            })?;
        if let Some(prev_slice) = prev {
            if prev_slice >= slice {
                return Err(LiteBoxCoreError::InvalidSnapshot {
                    reason: format!("{label} spans are not strictly sorted"),
                });
            }
        }
        prev = Some(slice);
    }
    Ok(())
}

fn read_le_u32(bytes: &[u8], offset: usize) -> Result<u32, LiteBoxCoreError> {
    let arr: [u8; 4] = bytes
        .get(offset..offset + 4)
        .and_then(|s| s.try_into().ok())
        .ok_or_else(|| LiteBoxCoreError::InvalidSnapshot {
            reason: "snapshot header truncated".to_string(),
        })?;
    Ok(u32::from_le_bytes(arr))
}

fn open_snapshot_readonly(path: &Path) -> Result<File, LiteBoxCoreError> {
    #[cfg(unix)]
    {
        OpenOptions::new()
            .read(true)
            .custom_flags(libc::O_NOFOLLOW)
            .open(path)
            .map_err(|e| LiteBoxCoreError::SnapshotIo {
                reason: format!("failed to open snapshot: {e}"),
            })
    }
    #[cfg(not(unix))]
    {
        let meta = std::fs::symlink_metadata(path).map_err(|e| LiteBoxCoreError::SnapshotIo {
            reason: format!("failed to stat snapshot: {e}"),
        })?;
        if meta.file_type().is_symlink() {
            return Err(LiteBoxCoreError::SnapshotIo {
                reason: "snapshot target must not be a symlink".to_string(),
            });
        }
        OpenOptions::new()
            .read(true)
            .open(path)
            .map_err(|e| LiteBoxCoreError::SnapshotIo {
                reason: format!("failed to open snapshot: {e}"),
            })
    }
}

fn create_unique_temp_file(target_path: &Path) -> Result<(PathBuf, File), LiteBoxCoreError> {
    let pid = std::process::id();
    for _ in 0..16 {
        let seq = SNAPSHOT_TEMP_SEQ.fetch_add(1, Ordering::Relaxed);
        let tmp_path = PathBuf::from(format!("{}.tmp.{}.{}", target_path.display(), pid, seq));
        match OpenOptions::new()
            .write(true)
            .create_new(true)
            .open(&tmp_path)
        {
            Ok(file) => return Ok((tmp_path, file)),
            Err(e) if e.kind() == std::io::ErrorKind::AlreadyExists => continue,
            Err(e) => {
                return Err(LiteBoxCoreError::SnapshotIo {
                    reason: format!("failed to create temp snapshot file: {e}"),
                });
            }
        }
    }
    Err(LiteBoxCoreError::SnapshotIo {
        reason: "exhausted retries creating unique temp snapshot file".to_string(),
    })
}

struct CompiledSnapshotBuffers {
    blocked_spans: Vec<u8>,
    exception_spans: Vec<u8>,
    arena: Vec<u8>,
}

fn hash_bytes_fx(bytes: &[u8]) -> usize {
    let mut h: u64 = 0xcbf29ce484222325;
    for &b in bytes {
        h ^= u64::from(b);
        h = h.wrapping_mul(0x100000001b3);
    }
    h as usize
}

/// Insertion-ordered string-arena deduplicator producing newline-joined hosts in a single allocation.
struct HostOrderDedup {
    arena: String,
    spans: Vec<(usize, usize)>,
    buckets: Vec<Option<NonZeroUsize>>,
}

impl HostOrderDedup {
    fn with_capacity_hint(bytes_hint: usize) -> Self {
        let approx_hosts = (bytes_hint / 18).max(64);
        let cap = (approx_hosts * 2).next_power_of_two();
        Self {
            arena: String::with_capacity(bytes_hint),
            spans: Vec::with_capacity(approx_hosts),
            buckets: vec![None; cap],
        }
    }

    fn insert(&mut self, host: &str) {
        let hash = hash_bytes_fx(host.as_bytes());
        let mask = self.buckets.len() - 1;
        let mut slot = hash & mask;
        loop {
            match self.buckets[slot] {
                None => break,
                Some(encoded) => {
                    let idx = encoded.get() - 1;
                    let (start, end) = self.spans[idx];
                    if self.arena.get(start..end) == Some(host) {
                        return;
                    }
                    slot = (slot + 1) & mask;
                }
            }
        }

        if !self.spans.is_empty() {
            self.arena.push('\n');
        }
        let start = self.arena.len();
        self.arena.push_str(host);
        let end = self.arena.len();
        self.spans.push((start, end));
        if let Some(encoded) = NonZeroUsize::new(self.spans.len()) {
            self.buckets[slot] = Some(encoded);
        }
        if (self.spans.len() + 1) * 10 >= self.buckets.len() * 7 {
            self.rehash();
        }
    }

    fn rehash(&mut self) {
        let new_len = (self.buckets.len() * 2).max(64);
        let mut new_buckets = vec![None; new_len];
        let mask = new_len - 1;
        for (idx, &(start, end)) in self.spans.iter().enumerate() {
            let Some(s) = self.arena.get(start..end) else {
                continue;
            };
            let mut slot = hash_bytes_fx(s.as_bytes()) & mask;
            while new_buckets[slot].is_some() {
                slot = (slot + 1) & mask;
            }
            new_buckets[slot] = NonZeroUsize::new(idx + 1);
        }
        self.buckets = new_buckets;
    }

    fn finish(self) -> ParsedHostsResult {
        ParsedHostsResult {
            host_count: self.spans.len() as u64,
            hosts_newline_joined: self.arena,
        }
    }
}

fn push_span_entry(spans: &mut Vec<u8>, off: u32, len: u16) {
    spans.extend_from_slice(&off.to_le_bytes());
    spans.extend_from_slice(&len.to_le_bytes());
}

fn build_snapshot_buffers(
    blocked: &[Cow<'_, str>],
    exceptions: &[Cow<'_, str>],
) -> Result<CompiledSnapshotBuffers, LiteBoxCoreError> {
    let est_arena: usize = blocked
        .iter()
        .map(|s| s.len())
        .sum::<usize>()
        .saturating_add(exceptions.iter().map(|s| s.len()).sum::<usize>());
    let mut arena = Vec::with_capacity(est_arena);
    let mut blocked_spans = Vec::with_capacity(blocked.len().saturating_mul(SNAPSHOT_SPAN_BYTES));
    for host in blocked {
        let off_u32 =
            u32::try_from(arena.len()).map_err(|_| LiteBoxCoreError::InvalidSnapshot {
                reason: "snapshot arena exceeds 4 GiB limit".to_string(),
            })?;
        let len_u16 = u16::try_from(host.len()).map_err(|_| LiteBoxCoreError::InvalidSnapshot {
            reason: "host exceeds 64 KiB limit".to_string(),
        })?;
        arena.extend_from_slice(host.as_bytes());
        push_span_entry(&mut blocked_spans, off_u32, len_u16);
    }

    let mut exception_spans =
        Vec::with_capacity(exceptions.len().saturating_mul(SNAPSHOT_SPAN_BYTES));
    for host in exceptions {
        if let Ok(idx) = blocked.binary_search_by(|b| b.as_ref().cmp(host.as_ref())) {
            let base = idx * SNAPSHOT_SPAN_BYTES;
            exception_spans.extend_from_slice(&blocked_spans[base..base + SNAPSHOT_SPAN_BYTES]);
        } else {
            let off_u32 =
                u32::try_from(arena.len()).map_err(|_| LiteBoxCoreError::InvalidSnapshot {
                    reason: "snapshot arena exceeds 4 GiB limit".to_string(),
                })?;
            let len_u16 =
                u16::try_from(host.len()).map_err(|_| LiteBoxCoreError::InvalidSnapshot {
                    reason: "host exceeds 64 KiB limit".to_string(),
                })?;
            arena.extend_from_slice(host.as_bytes());
            push_span_entry(&mut exception_spans, off_u32, len_u16);
        }
    }

    Ok(CompiledSnapshotBuffers {
        blocked_spans,
        exception_spans,
        arena,
    })
}

fn write_snapshot_file(
    target_path: &Path,
    header: &[u8; SNAPSHOT_HEADER_LEN],
    buffers: &CompiledSnapshotBuffers,
) -> Result<(), LiteBoxCoreError> {
    let (tmp_path, file) = create_unique_temp_file(target_path)?;
    let write_result = (|| -> std::io::Result<()> {
        let mut writer = BufWriter::new(file);
        writer.write_all(header)?;
        writer.write_all(&buffers.blocked_spans)?;
        writer.write_all(&buffers.exception_spans)?;
        writer.write_all(&buffers.arena)?;
        writer.flush()?;
        let inner_file = writer.into_inner().map_err(|e| e.into_error())?;
        inner_file.sync_all()?;
        Ok(())
    })();
    if let Err(e) = write_result {
        let _ = std::fs::remove_file(&tmp_path);
        return Err(LiteBoxCoreError::SnapshotIo {
            reason: format!("failed writing temp snapshot: {e}"),
        });
    }
    if let Err(e) = std::fs::rename(&tmp_path, target_path) {
        let _ = std::fs::remove_file(&tmp_path);
        return Err(LiteBoxCoreError::SnapshotIo {
            reason: format!("failed renaming temp snapshot into place: {e}"),
        });
    }
    if let Some(parent) = target_path.parent().filter(|p| !p.as_os_str().is_empty()) {
        if let Ok(dir) = File::open(parent) {
            let _ = dir.sync_all();
        }
    }
    Ok(())
}

impl ContentBlockerEngine {
    fn try_split_binary_psl(psl_bytes: &[u8]) -> Result<Option<(&str, &str)>, LiteBoxCoreError> {
        let Some(pub_len_bytes) = psl_bytes
            .get(0..4)
            .and_then(|s| <[u8; 4]>::try_from(s).ok())
        else {
            return Ok(None);
        };
        let pub_len = u32::from_be_bytes(pub_len_bytes) as usize;
        let Some(exc_offset) = 4usize.checked_add(pub_len) else {
            return Ok(None);
        };
        let Some(exc_len_offset) = exc_offset.checked_add(4) else {
            return Ok(None);
        };
        let Some(exc_len_bytes) = psl_bytes
            .get(exc_offset..exc_len_offset)
            .and_then(|s| <[u8; 4]>::try_from(s).ok())
        else {
            return Ok(None);
        };
        let exc_len = u32::from_be_bytes(exc_len_bytes) as usize;
        if exc_len_offset.checked_add(exc_len) != Some(psl_bytes.len()) {
            return Ok(None);
        }

        let pub_slice = psl_bytes.get(4..exc_offset).ok_or_else(|| {
            LiteBoxCoreError::InvalidPublicSuffixList {
                reason: "Invalid binary PSL public section".to_string(),
            }
        })?;
        let exc_slice = psl_bytes.get(exc_len_offset..).ok_or_else(|| {
            LiteBoxCoreError::InvalidPublicSuffixList {
                reason: "Invalid binary PSL exception section".to_string(),
            }
        })?;
        let pub_str = std::str::from_utf8(pub_slice).map_err(|e| {
            LiteBoxCoreError::InvalidPublicSuffixList {
                reason: e.to_string(),
            }
        })?;
        let exc_str = std::str::from_utf8(exc_slice).map_err(|e| {
            LiteBoxCoreError::InvalidPublicSuffixList {
                reason: e.to_string(),
            }
        })?;
        Ok(Some((pub_str, exc_str)))
    }

    fn parse_psl_bytes(psl_bytes: &[u8]) -> Result<PslRules, LiteBoxCoreError> {
        if psl_bytes.is_empty() {
            return Err(LiteBoxCoreError::InvalidPublicSuffixList {
                reason: "PSL byte slice is empty".to_string(),
            });
        }

        let mut exact = Vec::new();
        let mut wildcards = Vec::new();
        let mut exceptions = Vec::new();

        // Check OkHttp binary PublicSuffixDatabase.list format:
        // [u32 BE public_len][public_rules_utf8][u32 BE exception_len][exception_rules_utf8]
        if let Some((pub_str, exc_str)) = Self::try_split_binary_psl(psl_bytes)? {
            for line in pub_str.lines() {
                Self::push_psl_rule(
                    &mut exact,
                    &mut wildcards,
                    &mut exceptions,
                    line.trim(),
                    false,
                );
            }
            for line in exc_str.lines() {
                Self::push_psl_rule(
                    &mut exact,
                    &mut wildcards,
                    &mut exceptions,
                    line.trim(),
                    true,
                );
            }
        } else {
            // Fallback: Mozilla plain-text public_suffix_list.dat
            let text = std::str::from_utf8(psl_bytes).map_err(|e| {
                LiteBoxCoreError::InvalidPublicSuffixList {
                    reason: e.to_string(),
                }
            })?;
            for raw_line in text.lines() {
                let line = raw_line.trim();
                if line.is_empty() || line.starts_with("//") {
                    continue;
                }
                if let Some(exc) = line.strip_prefix('!') {
                    Self::push_psl_rule(&mut exact, &mut wildcards, &mut exceptions, exc, true);
                } else {
                    Self::push_psl_rule(&mut exact, &mut wildcards, &mut exceptions, line, false);
                }
            }
        }

        let rules = PslRules {
            exact: CompactHostTable::from_unsorted_cow_vec(exact),
            wildcards: CompactHostTable::from_unsorted_cow_vec(wildcards),
            exceptions: CompactHostTable::from_unsorted_cow_vec(exceptions),
        };
        if rules.exact.is_empty() && rules.wildcards.is_empty() {
            return Err(LiteBoxCoreError::InvalidPublicSuffixList {
                reason: "No valid PSL rules parsed".to_string(),
            });
        }
        Ok(rules)
    }

    fn push_psl_rule<'a>(
        exact: &mut Vec<Cow<'a, str>>,
        wildcards: &mut Vec<Cow<'a, str>>,
        exceptions: &mut Vec<Cow<'a, str>>,
        rule: &'a str,
        is_exception: bool,
    ) {
        let trimmed = rule.trim();
        if trimmed.is_empty() {
            return;
        }
        if is_exception {
            if let Some(norm) = normalize_psl_rule(trimmed) {
                exceptions.push(norm);
            }
        } else if let Some(rest) = trimmed.strip_prefix("*.") {
            if let Some(norm) = normalize_psl_rule(rest) {
                wildcards.push(norm);
            }
        } else if let Some(norm) = normalize_psl_rule(trimmed) {
            exact.push(norm);
        }
    }

    fn match_psl_labels(&self, normalized: &str) -> Option<(usize, usize, bool)> {
        let dot_count = normalized.bytes().filter(|&b| b == b'.').count();
        let label_count = dot_count.saturating_add(1);
        if label_count < 2
            || normalized.starts_with('.')
            || normalized.ends_with('.')
            || normalized.contains("..")
        {
            return None;
        }

        let mut best_rule_labels: Option<usize> = None;
        let mut best_exception_labels: Option<usize> = None;
        let mut start = 0usize;

        for remaining_labels in (1..=label_count).rev() {
            let suffix = normalized.get(start..)?;
            if self.psl.exceptions.contains(suffix) {
                best_exception_labels = Some(remaining_labels);
                break;
            }
            if best_rule_labels.is_none() && self.psl.exact.contains(suffix) {
                best_rule_labels = Some(remaining_labels);
            }
            if let Some(dot_rel) = suffix.find('.') {
                let next_start = start.saturating_add(dot_rel).saturating_add(1);
                if best_rule_labels.is_none() {
                    if let Some(tail) = normalized.get(next_start..) {
                        if self.psl.wildcards.contains(tail) {
                            best_rule_labels = Some(remaining_labels);
                        }
                    }
                }
                start = next_start;
            }
        }

        let (prevailing_rule_len, matched_explicit_rule) =
            if let Some(exc_len) = best_exception_labels {
                (exc_len.saturating_sub(1).max(1), true)
            } else if let Some(rule_len) = best_rule_labels {
                (rule_len, true)
            } else {
                (1, false)
            };

        Some((label_count, prevailing_rule_len, matched_explicit_rule))
    }

    fn etld_plus_one_slice<'a>(&self, normalized: &'a str) -> Option<&'a str> {
        let (label_count, prevailing_rule_len, _) = self.match_psl_labels(normalized)?;
        if label_count <= prevailing_rule_len {
            return None;
        }
        let skip_labels = label_count - prevailing_rule_len - 1;
        if skip_labels == 0 {
            return Some(normalized);
        }
        let (dot_idx, _) = normalized.match_indices('.').nth(skip_labels - 1)?;
        normalized.get(dot_idx.saturating_add(1)..)
    }

    fn compute_etld_plus_one(&self, host: &str) -> Option<String> {
        with_normalized_domain_host(host, |normalized| {
            self.etld_plus_one_slice(normalized).map(str::to_string)
        })?
    }

    // Consumed by utils::normalize_url_or_search; kept panic-free for host validation.
    pub(crate) fn has_known_public_suffix(&self, host: &str) -> bool {
        with_normalized_domain_host(host, |normalized| {
            let Some((label_count, prevailing_rule_len, matched_explicit_rule)) =
                self.match_psl_labels(normalized)
            else {
                return false;
            };
            matched_explicit_rule && label_count > prevailing_rule_len
        })
        .unwrap_or(false)
    }

    fn is_host_blocked_str(&self, host: &str, check_etld: bool) -> bool {
        let Ok(guard) = self.state.read() else {
            return false;
        };
        if guard.blocked_hosts.is_empty() {
            return false;
        }
        with_normalized_domain_host(host, |domain| {
            if !check_etld {
                if !guard.exception_hosts.is_empty() && guard.exception_hosts.contains(domain) {
                    return false;
                }
                return guard.blocked_hosts.contains(domain);
            }
            let min_suffix_len = self
                .etld_plus_one_slice(domain)
                .map_or(domain.len(), str::len);
            if !guard.exception_hosts.is_empty()
                && any_suffix_in_table(domain, min_suffix_len, &guard.exception_hosts)
            {
                return false;
            }
            any_suffix_in_table(domain, min_suffix_len, &guard.blocked_hosts)
        })
        .unwrap_or(false)
    }
}

struct SnapshotLayout {
    blocked_start: usize,
    blocked_count: usize,
    exception_start: usize,
    exception_count: usize,
    arena_start: usize,
    arena_len: usize,
}

fn parse_snapshot_layout(
    bytes: &[u8],
    file_len: usize,
) -> Result<SnapshotLayout, LiteBoxCoreError> {
    if bytes.len() != file_len || bytes.get(0..8) != Some(SNAPSHOT_MAGIC.as_slice()) {
        return Err(LiteBoxCoreError::InvalidSnapshot {
            reason: "invalid snapshot magic header".to_string(),
        });
    }
    let format_version = read_le_u32(bytes, 8)?;
    if format_version != SNAPSHOT_FORMAT_VERSION {
        return Err(LiteBoxCoreError::InvalidSnapshot {
            reason: format!("unsupported snapshot format_version {format_version}"),
        });
    }
    let blocked_count = read_le_u32(bytes, 12)? as usize;
    let exception_count = read_le_u32(bytes, 16)? as usize;
    let arena_len = read_le_u32(bytes, 20)? as usize;

    let blocked_bytes_len = blocked_count
        .checked_mul(SNAPSHOT_SPAN_BYTES)
        .ok_or_else(|| LiteBoxCoreError::InvalidSnapshot {
            reason: "blocked span byte length overflow".to_string(),
        })?;
    let exception_bytes_len = exception_count
        .checked_mul(SNAPSHOT_SPAN_BYTES)
        .ok_or_else(|| LiteBoxCoreError::InvalidSnapshot {
            reason: "exception span byte length overflow".to_string(),
        })?;
    let blocked_start = SNAPSHOT_HEADER_LEN;
    let exception_start = blocked_start
        .checked_add(blocked_bytes_len)
        .ok_or_else(|| LiteBoxCoreError::InvalidSnapshot {
            reason: "exception span offset overflow".to_string(),
        })?;
    let arena_start = exception_start
        .checked_add(exception_bytes_len)
        .ok_or_else(|| LiteBoxCoreError::InvalidSnapshot {
            reason: "arena offset overflow".to_string(),
        })?;
    let expected_len =
        arena_start
            .checked_add(arena_len)
            .ok_or_else(|| LiteBoxCoreError::InvalidSnapshot {
                reason: "snapshot total length overflow".to_string(),
            })?;
    if expected_len != bytes.len() {
        return Err(LiteBoxCoreError::InvalidSnapshot {
            reason: format!(
                "snapshot size mismatch: expected {expected_len}, actual {}",
                bytes.len()
            ),
        });
    }

    Ok(SnapshotLayout {
        blocked_start,
        blocked_count,
        exception_start,
        exception_count,
        arena_start,
        arena_len,
    })
}

fn verify_snapshot_payload(bytes: &[u8], layout: &SnapshotLayout) -> Result<(), LiteBoxCoreError> {
    let expected_sha256 = &bytes[24..56];
    let actual_sha256: [u8; 32] = Sha256::digest(&bytes[SNAPSHOT_HEADER_LEN..]).into();
    if actual_sha256.as_slice() != expected_sha256 {
        return Err(LiteBoxCoreError::InvalidSnapshot {
            reason: "snapshot payload SHA-256 mismatch".to_string(),
        });
    }

    let arena_end = layout.arena_start + layout.arena_len;
    let arena_str = std::str::from_utf8(&bytes[layout.arena_start..arena_end]).map_err(|e| {
        LiteBoxCoreError::InvalidSnapshot {
            reason: format!("snapshot arena is not valid UTF-8: {e}"),
        }
    })?;
    verify_snapshot_spans(
        &bytes[layout.blocked_start..layout.exception_start],
        layout.blocked_count,
        arena_str,
        "blocked",
    )?;
    verify_snapshot_spans(
        &bytes[layout.exception_start..layout.arena_start],
        layout.exception_count,
        arena_str,
        "exception",
    )?;
    Ok(())
}

#[uniffi::export]
impl ContentBlockerEngine {
    #[uniffi::constructor]
    pub fn new(psl_bytes: Vec<u8>) -> Result<Self, LiteBoxCoreError> {
        let psl = Self::parse_psl_bytes(&psl_bytes)?;
        Ok(Self {
            psl,
            state: RwLock::new(BlockerState::default()),
        })
    }

    pub fn parse_hosts_text(&self, raw_hosts_text: String) -> ParsedHostsResult {
        let mut dedup = HostOrderDedup::with_capacity_hint(raw_hosts_text.len());
        let mut push_candidate = |candidate: &str| {
            let _ = with_normalized_domain_host(candidate, |normalized| {
                if EXCLUDED_HOSTS.binary_search(&normalized).is_err() {
                    dedup.insert(normalized);
                }
            });
        };

        for raw_line in raw_hosts_text.lines() {
            let no_comment = raw_line.split('#').next().unwrap_or("").trim();
            if no_comment.is_empty() {
                continue;
            }
            let mut tokens = no_comment.split_whitespace();
            let Some(first) = tokens.next() else {
                continue;
            };
            // Drop column 0 (IP address) when 2+ tokens exist, keeping all host aliases on the line.
            if let Some(second) = tokens.next() {
                push_candidate(second);
                for candidate in tokens {
                    push_candidate(candidate);
                }
            } else {
                push_candidate(first);
            }
        }
        dedup.finish()
    }

    pub fn replace_hosts(&self, merged_hosts_newline_separated: String) {
        let items = normalize_and_dedup_hosts(merged_hosts_newline_separated.lines());
        let table = CompactHostTable::from_sorted_unique(&items);
        if let Ok(mut guard) = self.state.write() {
            guard.blocked_hosts = HostTable::Owned(table);
        }
    }

    pub fn set_exception_hosts(&self, exception_hosts: Vec<String>) {
        let items = normalize_and_dedup_hosts(exception_hosts.iter().map(String::as_str));
        let table = CompactHostTable::from_sorted_unique(&items);
        if let Ok(mut guard) = self.state.write() {
            guard.exception_hosts = HostTable::Owned(table);
        }
    }

    pub fn compile_and_write_snapshot(
        &self,
        snapshot_path: String,
        merged_hosts_newline_separated: String,
        exception_hosts: Vec<String>,
    ) -> Result<u64, LiteBoxCoreError> {
        let target_path = validate_snapshot_path(&snapshot_path)?;
        if let Some(parent) = target_path.parent().filter(|p| !p.as_os_str().is_empty()) {
            std::fs::create_dir_all(parent).map_err(|e| LiteBoxCoreError::SnapshotIo {
                reason: format!("failed to create snapshot parent directory: {e}"),
            })?;
        }

        let blocked = normalize_and_dedup_hosts(merged_hosts_newline_separated.lines());
        let exceptions = normalize_and_dedup_hosts(exception_hosts.iter().map(String::as_str));
        let compiled_count = blocked.len() as u64;
        let blocked_count_u32 =
            u32::try_from(blocked.len()).map_err(|_| LiteBoxCoreError::InvalidSnapshot {
                reason: "blocked host count exceeds u32".to_string(),
            })?;
        let exception_count_u32 =
            u32::try_from(exceptions.len()).map_err(|_| LiteBoxCoreError::InvalidSnapshot {
                reason: "exception host count exceeds u32".to_string(),
            })?;

        let buffers = build_snapshot_buffers(&blocked, &exceptions)?;
        drop(blocked);
        drop(merged_hosts_newline_separated);
        drop(exceptions);
        drop(exception_hosts);

        let arena_len_u32 =
            u32::try_from(buffers.arena.len()).map_err(|_| LiteBoxCoreError::InvalidSnapshot {
                reason: "snapshot arena exceeds u32".to_string(),
            })?;
        let total_len = SNAPSHOT_HEADER_LEN
            .checked_add(buffers.blocked_spans.len())
            .and_then(|n| n.checked_add(buffers.exception_spans.len()))
            .and_then(|n| n.checked_add(buffers.arena.len()))
            .ok_or_else(|| LiteBoxCoreError::InvalidSnapshot {
                reason: "snapshot size overflows usize".to_string(),
            })?;
        if total_len > MAX_SNAPSHOT_BYTES {
            return Err(LiteBoxCoreError::InvalidSnapshot {
                reason: format!("compiled snapshot size {total_len} exceeds {MAX_SNAPSHOT_BYTES}"),
            });
        }

        let mut hasher = Sha256::new();
        hasher.update(&buffers.blocked_spans);
        hasher.update(&buffers.exception_spans);
        hasher.update(&buffers.arena);
        let payload_sha256: [u8; 32] = hasher.finalize().into();

        let mut header = [0u8; SNAPSHOT_HEADER_LEN];
        header[0..8].copy_from_slice(&SNAPSHOT_MAGIC);
        header[8..12].copy_from_slice(&SNAPSHOT_FORMAT_VERSION.to_le_bytes());
        header[12..16].copy_from_slice(&blocked_count_u32.to_le_bytes());
        header[16..20].copy_from_slice(&exception_count_u32.to_le_bytes());
        header[20..24].copy_from_slice(&arena_len_u32.to_le_bytes());
        header[24..56].copy_from_slice(&payload_sha256);

        write_snapshot_file(target_path, &header, &buffers)?;
        drop(buffers);

        self.load_snapshot(snapshot_path)?;
        Ok(compiled_count)
    }

    pub fn load_snapshot(&self, snapshot_path: String) -> Result<(), LiteBoxCoreError> {
        let path = validate_snapshot_path(&snapshot_path)?;
        let file = open_snapshot_readonly(path)?;
        let metadata = file.metadata().map_err(|e| LiteBoxCoreError::SnapshotIo {
            reason: format!("failed to stat opened snapshot: {e}"),
        })?;
        if !metadata.is_file() {
            return Err(LiteBoxCoreError::SnapshotIo {
                reason: "snapshot path is not a regular file".to_string(),
            });
        }
        let file_len_u64 = metadata.len();
        if file_len_u64 < SNAPSHOT_HEADER_LEN as u64 || file_len_u64 > MAX_SNAPSHOT_BYTES as u64 {
            return Err(LiteBoxCoreError::InvalidSnapshot {
                reason: format!(
                    "snapshot size {file_len_u64} outside valid range {SNAPSHOT_HEADER_LEN}..={MAX_SNAPSHOT_BYTES}"
                ),
            });
        }
        let file_len = file_len_u64 as usize;

        let mapping = Arc::new(MappedSnapshot::map_file(&file, file_len)?);
        let bytes = mapping.as_bytes();
        let layout = parse_snapshot_layout(bytes, file_len)?;
        verify_snapshot_payload(bytes, &layout)?;

        let mut guard = self
            .state
            .write()
            .map_err(|_| LiteBoxCoreError::SnapshotIo {
                reason: "blocker state lock poisoned".to_string(),
            })?;
        guard.blocked_hosts = HostTable::Mapped {
            mapping: Arc::clone(&mapping),
            spans_start: layout.blocked_start,
            spans_count: layout.blocked_count,
            arena_start: layout.arena_start,
            arena_len: layout.arena_len,
        };
        guard.exception_hosts = HostTable::Mapped {
            mapping,
            spans_start: layout.exception_start,
            spans_count: layout.exception_count,
            arena_start: layout.arena_start,
            arena_len: layout.arena_len,
        };
        Ok(())
    }

    pub fn is_snapshot_backed(&self) -> bool {
        self.state
            .read()
            .map(|guard| {
                guard.blocked_hosts.is_snapshot_backed()
                    && guard.exception_hosts.is_snapshot_backed()
            })
            .unwrap_or(false)
    }

    pub fn is_blocked(&self, url_str: String, check_etld: bool) -> bool {
        let Ok(parsed) = Url::parse(&url_str) else {
            return false;
        };
        let Some(host) = parsed.host_str() else {
            return false;
        };
        self.is_host_blocked_str(host, check_etld)
    }

    pub fn is_host_blocked(&self, host: String, check_etld: bool) -> bool {
        self.is_host_blocked_str(&host, check_etld)
    }

    pub fn effective_tld_plus_one(&self, host: String) -> Option<String> {
        self.compute_etld_plus_one(&host)
    }

    pub fn host_count(&self) -> u64 {
        self.state
            .read()
            .map(|guard| guard.blocked_hosts.len())
            .unwrap_or(0)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::Arc;

    const BUNDLED_PSL: &[u8] =
        include_bytes!("../../../app/src/main/assets/public_suffix_list.dat");

    fn build_okhttp_binary_psl(public_rules: &str, exception_rules: &str) -> Vec<u8> {
        let mut out = Vec::new();
        out.extend_from_slice(&(public_rules.len() as u32).to_be_bytes());
        out.extend_from_slice(public_rules.as_bytes());
        out.extend_from_slice(&(exception_rules.len() as u32).to_be_bytes());
        out.extend_from_slice(exception_rules.as_bytes());
        out
    }

    #[test]
    fn psl_binary_okhttp_format_parses_public_and_exception_rules() {
        let bytes = build_okhttp_binary_psl(
            "com\nco.uk\n*.ck\n*.kawasaki.jp\n",
            "www.ck\ncity.kawasaki.jp\n",
        );
        let engine = ContentBlockerEngine::new(bytes).expect("valid binary psl");
        assert_eq!(
            engine.effective_tld_plus_one("a.b.co.uk".into()),
            Some("b.co.uk".into())
        );
        assert_eq!(
            engine.effective_tld_plus_one("www.ck".into()),
            Some("www.ck".into())
        );
        assert_eq!(
            engine.effective_tld_plus_one("sub.www.ck".into()),
            Some("www.ck".into())
        );
        assert_eq!(engine.effective_tld_plus_one("foo.ck".into()), None);
        assert_eq!(
            engine.effective_tld_plus_one("bar.foo.ck".into()),
            Some("bar.foo.ck".into())
        );
        assert_eq!(
            engine.effective_tld_plus_one("city.kawasaki.jp".into()),
            Some("city.kawasaki.jp".into())
        );
        assert_eq!(
            engine.effective_tld_plus_one("a.city.kawasaki.jp".into()),
            Some("city.kawasaki.jp".into())
        );
        assert_eq!(
            engine.effective_tld_plus_one("foo.kawasaki.jp".into()),
            None
        );
    }

    #[test]
    fn psl_bundled_mozilla_asset_handles_icann_exceptions_and_idn() {
        let engine = ContentBlockerEngine::new(BUNDLED_PSL.to_vec()).expect("bundled psl parses");
        assert_eq!(
            engine.effective_tld_plus_one("sub.example.com.".into()),
            Some("example.com".into())
        );
        assert_eq!(engine.effective_tld_plus_one("example.com..".into()), None);
        assert_eq!(
            engine.effective_tld_plus_one("city.kawasaki.jp".into()),
            Some("city.kawasaki.jp".into())
        );
        assert_eq!(
            engine.effective_tld_plus_one("www.ck".into()),
            Some("www.ck".into())
        );
        assert_eq!(
            engine.effective_tld_plus_one("sub.пример.рф".into()),
            Some("xn--e1afmkfd.xn--p1ai".into())
        );
        assert_eq!(
            engine.effective_tld_plus_one("sub.xn--e1afmkfd.xn--p1ai".into()),
            Some("xn--e1afmkfd.xn--p1ai".into())
        );
        assert!(engine.has_known_public_suffix("example.com"));
        assert!(engine.has_known_public_suffix("city.kawasaki.jp"));
        assert!(!engine.has_known_public_suffix("co.uk"));
        assert!(!engine.has_known_public_suffix("v1.2"));
        assert!(!engine.has_known_public_suffix("notes.txt"));
        assert_eq!(
            engine.effective_tld_plus_one("foo.notatld".into()),
            Some("foo.notatld".into())
        );
    }

    #[test]
    fn psl_hostile_and_truncated_inputs_return_error_without_panic() {
        assert!(ContentBlockerEngine::new(Vec::new()).is_err());
        assert!(
            ContentBlockerEngine::new(vec![0xff, 0xff, 0xff, 0xff, 0x00, 0x00, 0x00, 0x00])
                .is_err()
        );
        assert!(ContentBlockerEngine::new(vec![0xff, 0xfe, 0xfd]).is_err());
        assert!(ContentBlockerEngine::new(b"// comments only\n\n".to_vec()).is_err());
    }

    #[test]
    fn parse_hosts_text_handles_multi_host_lines_and_all_12_excluded_hosts() {
        let engine = ContentBlockerEngine::new(b"com\norg\n".to_vec()).expect("valid psl");
        let raw = "\
            # comment line\n\
            127.0.0.1 localhost localhost.localdomain local broadcasthost\n\
            0.0.0.0 0.0.0.0 ip6-allhosts ip6-allnodes ip6-allrouters\n\
            ::1 ip6-localhost ip6-localnet ip6-loopback ip6-mcastprefix\n\
            0.0.0.0 ADS1.example.com ads2.example.com # inline comment\n\
            tracker.org\n\
            ads1.example.com\n";
        let parsed = engine.parse_hosts_text(raw.into());
        assert_eq!(parsed.host_count, 3);
        assert_eq!(
            parsed.hosts_newline_joined,
            "ads1.example.com\nads2.example.com\ntracker.org"
        );
    }

    #[test]
    fn is_host_blocked_respects_exceptions_etld_ipv6_oversized_and_concurrency() {
        let engine =
            Arc::new(ContentBlockerEngine::new(b"com\nco.uk\n".to_vec()).expect("valid psl"));
        let oversized = format!("{}.com", "a".repeat(70_000));
        engine.replace_hosts(format!("ads.example.com\ntracker.co.uk\n{oversized}\n"));
        assert_eq!(engine.host_count(), 2);
        assert!(!engine.is_host_blocked("sub.ads.example.com".into(), false));
        assert!(engine.is_host_blocked("ads.example.com".into(), false));
        assert!(engine.is_host_blocked("SUB.TRACKER.CO.UK".into(), true));
        assert!(!engine.is_host_blocked("[::1]".into(), true));
        assert!(!engine.is_host_blocked("::1".into(), true));
        assert!(!engine.is_host_blocked("127.0.0.1".into(), true));
        assert!(!engine.is_blocked("https://[::1]:8443/path".into(), true));
        assert!(engine.is_blocked("https://sub.tracker.co.uk/pixel.gif".into(), true));

        engine.set_exception_hosts(vec!["safe.tracker.co.uk".into()]);
        assert!(!engine.is_host_blocked("safe.tracker.co.uk".into(), true));
        assert!(engine.is_host_blocked("other.tracker.co.uk".into(), true));

        engine.set_exception_hosts(vec!["tracker.co.uk".into()]);
        assert!(!engine.is_host_blocked("other.tracker.co.uk".into(), true));

        let reader = Arc::clone(&engine);
        let handle = std::thread::spawn(move || {
            for _ in 0..200 {
                let _ = reader.is_host_blocked("ads.example.com".into(), true);
            }
        });
        for _ in 0..50 {
            engine.replace_hosts("ads.example.com\n".into());
        }
        handle.join().expect("reader thread joined");
    }

    #[test]
    fn host_normalization_handles_trailing_fqdn_dots_and_idn_across_blocker_apis() {
        let engine = ContentBlockerEngine::new(BUNDLED_PSL.to_vec()).expect("bundled psl");

        // Trailing FQDN dots in blocked hosts and exception_hosts
        engine.replace_hosts("ads.example.com\ntracker.co.uk\n".into());
        engine.set_exception_hosts(vec!["safe.tracker.co.uk".into()]);
        assert!(engine.is_host_blocked("ads.example.com.".into(), false));
        assert!(engine.is_blocked("https://ads.example.com./pixel.gif".into(), false));
        assert!(!engine.is_host_blocked("safe.tracker.co.uk.".into(), true));
        assert!(engine.is_host_blocked("other.tracker.co.uk.".into(), true));

        // IDN normalization across parse_hosts_text, replace_hosts, set_exception_hosts, is_blocked, is_host_blocked
        let parsed_idn = engine.parse_hosts_text("0.0.0.0 пример.рф ads.example.com.\n".into());
        assert_eq!(parsed_idn.host_count, 2);
        assert_eq!(
            parsed_idn.hosts_newline_joined,
            "xn--e1afmkfd.xn--p1ai\nads.example.com"
        );

        engine.set_exception_hosts(Vec::new());
        engine.replace_hosts("пример.рф\n".into());
        assert!(engine.is_blocked("https://пример.рф/page".into(), false));
        assert!(engine.is_host_blocked("пример.рф".into(), false));
        assert!(engine.is_host_blocked("пример.рф.".into(), false));
        assert!(engine.is_host_blocked("sub.пример.рф".into(), true));

        engine.set_exception_hosts(vec!["пример.рф".into()]);
        assert!(!engine.is_blocked("https://пример.рф/page".into(), false));
        assert!(!engine.is_host_blocked("пример.рф".into(), false));
    }

    #[test]
    fn is_host_blocked_walks_parent_subdomains_respects_psl_and_ancestor_exceptions() {
        let engine = ContentBlockerEngine::new(BUNDLED_PSL.to_vec()).expect("bundled psl");
        let hosts = "telemetry.example.com\nbad-app.vercel.app\nco.uk\nvercel.app\n";
        engine.replace_hosts(hosts.into());

        // Multi-level subdomain matching when check_etld == true; exact-only when false.
        assert!(engine.is_host_blocked("telemetry.example.com".into(), false));
        assert!(!engine.is_host_blocked("sub.telemetry.example.com".into(), false));
        assert!(engine.is_host_blocked("sub.telemetry.example.com".into(), true));
        assert!(engine.is_host_blocked("a.b.telemetry.example.com".into(), true));
        assert!(!engine.is_host_blocked("example.com".into(), true));
        assert!(!engine.is_host_blocked("other.example.com".into(), true));

        // Private PSL boundary (vercel.app) and standard multi-label PSL boundary (co.uk).
        assert!(engine.is_host_blocked("sub.bad-app.vercel.app".into(), true));
        assert!(!engine.is_host_blocked("safe-app.vercel.app".into(), true));
        assert!(!engine.is_host_blocked("sub.safe-app.vercel.app".into(), true));
        assert!(!engine.is_host_blocked("safe.co.uk".into(), true));
        assert!(!engine.is_host_blocked("sub.safe.co.uk".into(), true));

        // Intermediate subdomain exception protects itself and deeper descendants.
        engine.set_exception_hosts(vec!["safe.telemetry.example.com".into()]);
        assert!(!engine.is_host_blocked("safe.telemetry.example.com".into(), true));
        assert!(!engine.is_host_blocked("cdn.safe.telemetry.example.com".into(), true));
        assert!(engine.is_host_blocked("other.telemetry.example.com".into(), true));

        // Root eTLD+1 exception overrides intermediate subdomain block under check_etld == true,
        // while exact-only check_etld == false still checks only the exact host.
        engine.set_exception_hosts(vec!["example.com".into()]);
        assert!(!engine.is_host_blocked("telemetry.example.com".into(), true));
        assert!(!engine.is_host_blocked("a.b.telemetry.example.com".into(), true));
        assert!(engine.is_host_blocked("telemetry.example.com".into(), false));

        // Mmap snapshot parity across deep subdomains, exceptions, and PSL boundaries.
        let dir = TestTempDir::new("wildcard-parity");
        let snap_path = dir.child("wildcard.bin");
        let exceptions = vec!["safe.telemetry.example.com".into()];
        let writer = ContentBlockerEngine::new(BUNDLED_PSL.to_vec()).expect("bundled psl");
        writer
            .compile_and_write_snapshot(
                snap_path.to_string_lossy().into_owned(),
                hosts.into(),
                exceptions.clone(),
            )
            .expect("compile wildcard snapshot");
        let reader = ContentBlockerEngine::new(BUNDLED_PSL.to_vec()).expect("bundled psl");
        reader
            .load_snapshot(snap_path.to_string_lossy().into_owned())
            .expect("load wildcard snapshot");
        engine.set_exception_hosts(exceptions);

        for host in [
            "telemetry.example.com",
            "a.b.telemetry.example.com",
            "safe.telemetry.example.com",
            "cdn.safe.telemetry.example.com",
            "sub.bad-app.vercel.app",
            "sub.safe-app.vercel.app",
            "sub.safe.co.uk",
        ] {
            for check_etld in [false, true] {
                assert_eq!(
                    reader.is_host_blocked(host.into(), check_etld),
                    engine.is_host_blocked(host.into(), check_etld),
                    "snapshot mismatch for host={host} check_etld={check_etld}"
                );
            }
        }

        // Mmap snapshot parity when root eTLD+1 exception overrides intermediate subdomain block.
        let root_exc_path = dir.child("wildcard-root-exc.bin");
        let root_exceptions = vec!["example.com".into()];
        writer
            .compile_and_write_snapshot(
                root_exc_path.to_string_lossy().into_owned(),
                hosts.into(),
                root_exceptions.clone(),
            )
            .expect("compile root-exception wildcard snapshot");
        let root_exc_reader = ContentBlockerEngine::new(BUNDLED_PSL.to_vec()).expect("bundled psl");
        root_exc_reader
            .load_snapshot(root_exc_path.to_string_lossy().into_owned())
            .expect("load root-exception wildcard snapshot");
        engine.set_exception_hosts(root_exceptions);

        assert!(!root_exc_reader.is_host_blocked("telemetry.example.com".into(), true));
        assert!(!root_exc_reader.is_host_blocked("a.b.telemetry.example.com".into(), true));
        assert!(root_exc_reader.is_host_blocked("telemetry.example.com".into(), false));
        assert!(root_exc_reader.is_host_blocked("sub.bad-app.vercel.app".into(), true));
        for host in [
            "telemetry.example.com",
            "a.b.telemetry.example.com",
            "sub.bad-app.vercel.app",
            "sub.safe-app.vercel.app",
            "sub.safe.co.uk",
        ] {
            for check_etld in [false, true] {
                assert_eq!(
                    root_exc_reader.is_host_blocked(host.into(), check_etld),
                    engine.is_host_blocked(host.into(), check_etld),
                    "root-exception snapshot mismatch for host={host} check_etld={check_etld}"
                );
            }
        }
    }

    struct TestTempDir {
        path: std::path::PathBuf,
    }

    impl TestTempDir {
        fn new(prefix: &str) -> Self {
            static SEQ: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(0);
            let seq = SEQ.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
            let path = std::env::temp_dir().join(format!(
                "litebox-blocker-test-{prefix}-{}-{seq}",
                std::process::id()
            ));
            std::fs::create_dir_all(&path).expect("create test temp dir");
            Self { path }
        }

        fn child(&self, name: &str) -> std::path::PathBuf {
            self.path.join(name)
        }
    }

    impl Drop for TestTempDir {
        fn drop(&mut self) {
            let _ = std::fs::remove_dir_all(&self.path);
        }
    }

    fn build_raw_snapshot(
        magic: [u8; 8],
        version: u32,
        blocked_spans: &[(u32, u16)],
        exception_spans: &[(u32, u16)],
        arena: &[u8],
    ) -> Vec<u8> {
        use sha2::{Digest, Sha256};

        let mut payload = Vec::new();
        for &(off, len) in blocked_spans {
            payload.extend_from_slice(&off.to_le_bytes());
            payload.extend_from_slice(&len.to_le_bytes());
        }
        for &(off, len) in exception_spans {
            payload.extend_from_slice(&off.to_le_bytes());
            payload.extend_from_slice(&len.to_le_bytes());
        }
        payload.extend_from_slice(arena);

        let digest: [u8; 32] = Sha256::digest(&payload).into();
        let mut out = Vec::with_capacity(56 + payload.len());
        out.extend_from_slice(&magic);
        out.extend_from_slice(&version.to_le_bytes());
        out.extend_from_slice(&(blocked_spans.len() as u32).to_le_bytes());
        out.extend_from_slice(&(exception_spans.len() as u32).to_le_bytes());
        out.extend_from_slice(&(arena.len() as u32).to_le_bytes());
        out.extend_from_slice(&digest);
        out.extend_from_slice(&payload);
        out
    }

    #[test]
    fn snapshot_roundtrip_zero_hosts_and_lookup_parity_with_replace_hosts() {
        let dir = TestTempDir::new("roundtrip");
        let empty_path = dir.child("empty.bin");

        let compiler = ContentBlockerEngine::new(BUNDLED_PSL.to_vec()).expect("bundled psl");
        assert!(!compiler.is_snapshot_backed());

        let zero_count = compiler
            .compile_and_write_snapshot(
                empty_path.to_string_lossy().into_owned(),
                String::new(),
                Vec::new(),
            )
            .expect("compile empty snapshot");
        assert_eq!(zero_count, 0);
        assert!(compiler.is_snapshot_backed());
        assert_eq!(compiler.host_count(), 0);
        assert_eq!(
            std::fs::metadata(&empty_path).expect("empty meta").len(),
            56
        );
        assert!(!compiler.is_host_blocked("ads.example.com".into(), true));

        let full_path = dir.child("full.bin");
        let merged_hosts = "ADS.example.com.\ntracker.co.uk\nпример.рф\nallowed.tracker.co.uk\nads.example.com\n127.0.0.1\n";
        let exceptions = vec!["allowed.tracker.co.uk.".into(), "safe.пример.рф".into()];

        let compiled_count = compiler
            .compile_and_write_snapshot(
                full_path.to_string_lossy().into_owned(),
                merged_hosts.into(),
                exceptions.clone(),
            )
            .expect("compile full snapshot");
        assert_eq!(compiled_count, 4);
        assert!(compiler.is_snapshot_backed());
        assert_eq!(compiler.host_count(), 4);

        let reader = ContentBlockerEngine::new(BUNDLED_PSL.to_vec()).expect("bundled psl");
        assert!(!reader.is_snapshot_backed());
        reader
            .load_snapshot(full_path.to_string_lossy().into_owned())
            .expect("load full snapshot");
        assert!(reader.is_snapshot_backed());
        assert_eq!(reader.host_count(), 4);

        let baseline = ContentBlockerEngine::new(BUNDLED_PSL.to_vec()).expect("bundled psl");
        baseline.replace_hosts(merged_hosts.into());
        baseline.set_exception_hosts(exceptions);
        assert_eq!(reader.host_count(), baseline.host_count());

        for host in [
            "ads.example.com",
            "ads.example.com.",
            "sub.ads.example.com",
            "tracker.co.uk",
            "sub.tracker.co.uk",
            "allowed.tracker.co.uk",
            "sub.allowed.tracker.co.uk",
            "пример.рф",
            "sub.пример.рф",
            "safe.пример.рф",
            "clean.org",
            "127.0.0.1",
            "[::1]",
        ] {
            for check_etld in [false, true] {
                assert_eq!(
                    reader.is_host_blocked(host.into(), check_etld),
                    baseline.is_host_blocked(host.into(), check_etld),
                    "mismatch for host={host} check_etld={check_etld}"
                );
            }
            let url = format!("https://{host}/pixel.gif");
            for check_etld in [false, true] {
                assert_eq!(
                    reader.is_blocked(url.clone(), check_etld),
                    baseline.is_blocked(url.clone(), check_etld),
                    "url mismatch for url={url} check_etld={check_etld}"
                );
            }
        }

        reader.replace_hosts("only.example.com\n".into());
        assert!(!reader.is_snapshot_backed());
        assert_eq!(reader.host_count(), 1);
    }

    #[test]
    fn snapshot_atomic_rename_under_concurrent_reader_has_no_sigbus() {
        let dir = TestTempDir::new("concurrent");
        let snap_path = dir.child("content-blocker.bin");
        let snap_str = snap_path.to_string_lossy().into_owned();

        let writer = ContentBlockerEngine::new(BUNDLED_PSL.to_vec()).expect("bundled psl");
        writer
            .compile_and_write_snapshot(
                snap_str.clone(),
                "always.example.com\nwave-a.example.org\n".into(),
                vec!["never.example.com".into()],
            )
            .expect("initial compile");

        let reader =
            Arc::new(ContentBlockerEngine::new(BUNDLED_PSL.to_vec()).expect("bundled psl"));
        reader
            .load_snapshot(snap_str.clone())
            .expect("initial load");

        let reader_ref = Arc::clone(&reader);
        let reader_handle = std::thread::spawn(move || {
            for _ in 0..500 {
                assert!(reader_ref.is_host_blocked("always.example.com".into(), true));
                assert!(!reader_ref.is_host_blocked("never.example.com".into(), true));
                let _ = reader_ref.is_host_blocked("wave-a.example.org".into(), true);
                let _ = reader_ref.is_host_blocked("wave-b.example.org".into(), true);
            }
        });

        for i in 0..40 {
            let hosts = if i % 2 == 0 {
                "always.example.com\nwave-a.example.org\n"
            } else {
                "always.example.com\nwave-b.example.org\n"
            };
            writer
                .compile_and_write_snapshot(
                    snap_str.clone(),
                    hosts.into(),
                    vec!["never.example.com".into()],
                )
                .expect("atomic recompile");
            if i % 5 == 0 {
                reader.load_snapshot(snap_str.clone()).expect("reload");
            }
        }

        reader_handle
            .join()
            .expect("reader thread completed cleanly");
    }

    #[test]
    fn snapshot_rejects_corrupt_malicious_and_symlink_inputs() {
        let dir = TestTempDir::new("rejections");
        let engine = ContentBlockerEngine::new(BUNDLED_PSL.to_vec()).expect("bundled psl");

        assert!(matches!(
            engine.load_snapshot(String::new()),
            Err(LiteBoxCoreError::InvalidSnapshot { .. })
        ));
        assert!(matches!(
            engine.load_snapshot("   ".into()),
            Err(LiteBoxCoreError::InvalidSnapshot { .. })
        ));
        assert!(matches!(
            engine.load_snapshot(dir.child("../escape.bin").to_string_lossy().into_owned()),
            Err(LiteBoxCoreError::InvalidSnapshot { .. })
        ));

        let write_and_expect_invalid = |name: &str, bytes: &[u8]| {
            let path = dir.child(name);
            std::fs::write(&path, bytes).expect("write test file");
            let res = engine.load_snapshot(path.to_string_lossy().into_owned());
            assert!(
                matches!(res, Err(LiteBoxCoreError::InvalidSnapshot { .. })),
                "expected InvalidSnapshot for {name}, got {res:?}"
            );
        };

        // Wrong magic
        write_and_expect_invalid(
            "bad-magic.bin",
            &build_raw_snapshot(*b"BADMAG\0\0", 1, &[], &[], b""),
        );
        // Wrong format_version
        write_and_expect_invalid(
            "bad-version.bin",
            &build_raw_snapshot(*b"LBBLK1\0\0", 2, &[], &[], b""),
        );
        // Truncated header
        write_and_expect_invalid("truncated.bin", &[0u8; 55]);

        // SHA-256 mismatch
        let mut tampered = build_raw_snapshot(*b"LBBLK1\0\0", 1, &[(0, 5)], &[], b"a.com");
        let last = tampered.len() - 1;
        tampered[last] ^= 0xff;
        write_and_expect_invalid("bad-sha.bin", &tampered);

        // Non-UTF-8 arena bytes (valid SHA-256)
        write_and_expect_invalid(
            "non-utf8.bin",
            &build_raw_snapshot(*b"LBBLK1\0\0", 1, &[(0, 2)], &[], &[0xff, 0xfe]),
        );

        // Out-of-bounds span
        write_and_expect_invalid(
            "oob-span.bin",
            &build_raw_snapshot(*b"LBBLK1\0\0", 1, &[(2, 5)], &[], b"a.com"),
        );

        // Zero-length span
        write_and_expect_invalid(
            "zero-span.bin",
            &build_raw_snapshot(*b"LBBLK1\0\0", 1, &[(0, 0)], &[], b"a.com"),
        );

        // Unsorted spans
        write_and_expect_invalid(
            "unsorted-spans.bin",
            &build_raw_snapshot(*b"LBBLK1\0\0", 1, &[(5, 5), (0, 5)], &[], b"a.comb.com"),
        );

        // Duplicate spans (not strictly sorted)
        write_and_expect_invalid(
            "dup-spans.bin",
            &build_raw_snapshot(*b"LBBLK1\0\0", 1, &[(0, 5), (0, 5)], &[], b"a.com"),
        );

        // Trailing bytes / length mismatch
        let mut extra_tail = build_raw_snapshot(*b"LBBLK1\0\0", 1, &[], &[], b"");
        extra_tail.push(0);
        write_and_expect_invalid("extra-tail.bin", &extra_tail);

        // Oversized file (> 64 MiB)
        let oversized_path = dir.child("oversized.bin");
        {
            let f = std::fs::File::create(&oversized_path).expect("create oversized");
            f.set_len((64 * 1024 * 1024 + 1) as u64)
                .expect("set_len oversized");
        }
        assert!(matches!(
            engine.load_snapshot(oversized_path.to_string_lossy().into_owned()),
            Err(LiteBoxCoreError::InvalidSnapshot { .. })
        ));

        // Unix symlink rejection via O_NOFOLLOW
        #[cfg(unix)]
        {
            let target_path = dir.child("real.bin");
            engine
                .compile_and_write_snapshot(
                    target_path.to_string_lossy().into_owned(),
                    "ads.example.com\n".into(),
                    Vec::new(),
                )
                .expect("compile real");
            let symlink_path = dir.child("link.bin");
            std::os::unix::fs::symlink(&target_path, &symlink_path).expect("create symlink");
            assert!(matches!(
                engine.load_snapshot(symlink_path.to_string_lossy().into_owned()),
                Err(LiteBoxCoreError::SnapshotIo { .. })
            ));
        }
    }
}
