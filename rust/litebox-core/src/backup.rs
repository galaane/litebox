use std::collections::{HashMap, HashSet};
use std::fs::{File, OpenOptions};
use std::io::{Cursor, Read, Write};
#[cfg(unix)]
use std::os::unix::fs::OpenOptionsExt;
use std::path::{Component, Path};

#[cfg(test)]
use aes_gcm::aead::{Aead, Payload};
use aes_gcm::{aead::AeadInOut, Aes256Gcm, KeyInit, Nonce};
use argon2::{Algorithm, Argon2, Params, Version};
use md5::Md5;
use rand::{rngs::SysRng, TryRng};
use serde_json::Value;
use sha2::{Digest, Sha256};
use zip::{write::SimpleFileOptions, CompressionMethod, ZipArchive, ZipWriter};

use crate::error::LiteBoxCoreError;
use crate::utils::generate_lite_app_key;

const ENCRYPTED_MAGIC: &[u8; 8] = b"LBENC1\0\0";
const SALT_LEN: usize = 16;
const NONCE_LEN: usize = 12;
const GCM_TAG_LEN: usize = 16;
const AAD_LEN: usize = ENCRYPTED_MAGIC.len() + SALT_LEN;
const HEADER_LEN: usize = AAD_LEN + NONCE_LEN;
const MIN_ENCRYPTED_LEN: usize = HEADER_LEN + GCM_TAG_LEN;
const HARD_MAX_ENTRIES: u32 = 64;
const HARD_MAX_UNCOMPRESSED_BYTES: u64 = 16 * 1024 * 1024;
const MAX_ENCRYPTED_CONTAINER_BYTES: u64 = MIN_ENCRYPTED_LEN as u64 + HARD_MAX_UNCOMPRESSED_BYTES;

// OWASP mobile-safe Argon2id baseline (19 MiB, 2 iterations, 1 lane).
const ARGON2_M_COST_KIB: u32 = 19_456;
const ARGON2_T_COST: u32 = 2;
const ARGON2_P_COST: u32 = 1;
const AES_KEY_LEN: usize = 32;

const PREALLOC_CAP_HINT: usize = 64 * 1024;

/// Options controlling `.litebox` archive extraction and resource limits.
#[derive(Debug, Clone, uniffi::Record)]
pub struct ArchiveExtractOptions {
    pub passphrase: Option<String>,
    pub max_entries: u32,
    pub max_uncompressed_bytes: u64,
}

/// Validated manifest JSON and optional resolved Lite-App icon from a `.litebox` archive.
#[derive(Debug, Clone, uniffi::Record)]
pub struct ExtractedLiteBoxArchive {
    pub manifest_json: String,
    pub icon_png_bytes: Option<Vec<u8>>,
    pub icon_source_step: Option<u8>,
}

struct ValidatedManifest {
    manifest_json: String,
    step1_icon_path: Option<String>,
}

/// Creates a `.litebox` ZIP archive (or an `LBENC1\0\0` encrypted container when `passphrase` is set).
#[uniffi::export]
pub fn create_litebox_archive(
    manifest_json: String,
    icon_png_bytes: Option<Vec<u8>>,
    passphrase: Option<String>,
) -> Result<Vec<u8>, LiteBoxCoreError> {
    if let Some(pass) = passphrase.as_deref() {
        if pass.is_empty() {
            return Err(LiteBoxCoreError::ParseError {
                reason: "encryption passphrase must not be empty".to_string(),
            });
        }
    }

    let validated = validate_and_normalize_manifest(&manifest_json)?;
    let zip_bytes = build_zip_bytes(&validated.manifest_json, icon_png_bytes.as_deref())?;
    drop(icon_png_bytes);

    match passphrase {
        Some(pass) => encrypt_container(&zip_bytes, &pass),
        None => Ok(zip_bytes),
    }
}

/// Validates, optionally decrypts, and extracts a `.litebox` archive enforcing security limits.
#[uniffi::export]
pub fn extract_litebox_archive(
    archive_bytes: Vec<u8>,
    options: ArchiveExtractOptions,
) -> Result<ExtractedLiteBoxArchive, LiteBoxCoreError> {
    if archive_bytes.is_empty() {
        return Err(LiteBoxCoreError::ParseError {
            reason: "archive payload is empty".to_string(),
        });
    }

    let zip_bytes = unwrap_archive_payload(archive_bytes, options.passphrase.as_deref())?;
    if zip_bytes.len() as u64 > HARD_MAX_UNCOMPRESSED_BYTES {
        return Err(LiteBoxCoreError::ArchiveSecurityViolation {
            reason: format!(
                "archive payload size {} exceeds hard limit {HARD_MAX_UNCOMPRESSED_BYTES}",
                zip_bytes.len()
            ),
        });
    }

    let max_entries = if options.max_entries == 0 {
        HARD_MAX_ENTRIES
    } else {
        options.max_entries.min(HARD_MAX_ENTRIES)
    };
    let max_uncompressed = if options.max_uncompressed_bytes == 0 {
        HARD_MAX_UNCOMPRESSED_BYTES
    } else {
        options
            .max_uncompressed_bytes
            .min(HARD_MAX_UNCOMPRESSED_BYTES)
    };

    let mut extracted =
        extract_zip_manifest_and_candidates(&zip_bytes, max_entries, max_uncompressed)?;
    let step1_bytes = load_step1_icon_if_unretained(
        &zip_bytes,
        extracted.validated.step1_icon_path.as_deref(),
        &mut extracted.files,
        &extracted.other_indices,
        max_uncompressed,
    )?;
    drop(zip_bytes);

    let (icon_png_bytes, icon_source_step) =
        if let Some(bytes) = step1_bytes.filter(|b| !b.is_empty()) {
            (Some(bytes), Some(1))
        } else {
            resolve_icon(
                &mut extracted.files,
                extracted.validated.step1_icon_path.as_deref(),
            )
        };

    Ok(ExtractedLiteBoxArchive {
        manifest_json: extracted.validated.manifest_json,
        icon_png_bytes,
        icon_source_step,
    })
}

struct ExpectedDigests {
    sha256: Option<[u8; 32]>,
    md5: Option<[u8; 16]>,
}

/// Verifies `data` against optional SHA-256 and/or MD5 hex digests in a single call.
#[uniffi::export]
pub fn verify_checksums(
    data: Vec<u8>,
    expected_sha256_hex: Option<String>,
    expected_md5_hex: Option<String>,
) -> bool {
    let Ok(expected) =
        parse_expected_digests(expected_sha256_hex.as_deref(), expected_md5_hex.as_deref())
    else {
        return false;
    };
    let sha_ok = expected
        .sha256
        .is_none_or(|exp| ct_eq(Sha256::digest(&data).as_slice(), &exp));
    let md5_ok = expected
        .md5
        .is_none_or(|exp| ct_eq(Md5::digest(&data).as_slice(), &exp));
    sha_ok && md5_ok
}

/// Streams a regular file (rejecting symlinks and parent-dir traversal) in 64 KiB chunks to verify
/// SHA-256 and/or MD5 hex digests in a single I/O pass without loading the file into heap memory.
#[uniffi::export]
pub fn verify_file_checksums(
    file_path: String,
    expected_sha256_hex: Option<String>,
    expected_md5_hex: Option<String>,
) -> bool {
    let Ok(expected) =
        parse_expected_digests(expected_sha256_hex.as_deref(), expected_md5_hex.as_deref())
    else {
        return false;
    };
    if file_path.trim().is_empty() || file_path.contains('\0') {
        return false;
    }
    let path = Path::new(&file_path);
    if path.components().any(|c| matches!(c, Component::ParentDir)) {
        return false;
    }
    let Ok(mut file) = open_regular_file_nofollow(path) else {
        return false;
    };
    if expected.sha256.is_none() && expected.md5.is_none() {
        return true;
    }
    stream_verify_file_digests(&mut file, expected.sha256, expected.md5)
}

/// Verifies `data` against an expected SHA-256 hex digest using constant-time comparison.
#[uniffi::export]
pub fn verify_sha256(data: Vec<u8>, expected_hex_lowercase: String) -> bool {
    let Some(expected) = decode_fixed_hex::<32>(&expected_hex_lowercase) else {
        return false;
    };
    let actual = Sha256::digest(&data);
    ct_eq(actual.as_slice(), &expected)
}

/// Verifies `data` against an expected MD5 hex digest using constant-time comparison.
#[uniffi::export]
pub fn verify_md5(data: Vec<u8>, expected_hex_lowercase: String) -> bool {
    let Some(expected) = decode_fixed_hex::<16>(&expected_hex_lowercase) else {
        return false;
    };
    let actual = Md5::digest(&data);
    ct_eq(actual.as_slice(), &expected)
}

fn parse_expected_digests(
    sha256_hex: Option<&str>,
    md5_hex: Option<&str>,
) -> Result<ExpectedDigests, ()> {
    let sha256 = match sha256_hex {
        Some(hex) => Some(decode_fixed_hex::<32>(hex).ok_or(())?),
        None => None,
    };
    let md5 = match md5_hex {
        Some(hex) => Some(decode_fixed_hex::<16>(hex).ok_or(())?),
        None => None,
    };
    Ok(ExpectedDigests { sha256, md5 })
}

fn open_regular_file_nofollow(path: &Path) -> Result<File, ()> {
    let file = {
        #[cfg(unix)]
        {
            OpenOptions::new()
                .read(true)
                .custom_flags(libc::O_NOFOLLOW)
                .open(path)
                .map_err(|_| ())?
        }
        #[cfg(not(unix))]
        {
            let meta = std::fs::symlink_metadata(path).map_err(|_| ())?;
            if meta.file_type().is_symlink() {
                return Err(());
            }
            OpenOptions::new().read(true).open(path).map_err(|_| ())?
        }
    };
    let meta = file.metadata().map_err(|_| ())?;
    if !meta.is_file() {
        return Err(());
    }
    Ok(file)
}

fn stream_verify_file_digests(
    file: &mut File,
    expected_sha256: Option<[u8; 32]>,
    expected_md5: Option<[u8; 16]>,
) -> bool {
    let mut sha_hasher = expected_sha256.map(|_| Sha256::new());
    let mut md5_hasher = expected_md5.map(|_| Md5::new());
    let mut buf = vec![0u8; PREALLOC_CAP_HINT];
    loop {
        match file.read(&mut buf) {
            Ok(0) => break,
            Ok(n) => {
                let chunk = &buf[..n];
                if let Some(h) = sha_hasher.as_mut() {
                    h.update(chunk);
                }
                if let Some(h) = md5_hasher.as_mut() {
                    h.update(chunk);
                }
            }
            Err(e) if e.kind() == std::io::ErrorKind::Interrupted => continue,
            Err(_) => return false,
        }
    }
    let sha_ok = match (expected_sha256, sha_hasher) {
        (Some(exp), Some(h)) => ct_eq(h.finalize().as_slice(), &exp),
        (None, None) => true,
        _ => false,
    };
    let md5_ok = match (expected_md5, md5_hasher) {
        (Some(exp), Some(h)) => ct_eq(h.finalize().as_slice(), &exp),
        (None, None) => true,
        _ => false,
    };
    sha_ok && md5_ok
}

fn unwrap_archive_payload(
    archive_bytes: Vec<u8>,
    passphrase: Option<&str>,
) -> Result<Vec<u8>, LiteBoxCoreError> {
    if archive_bytes.starts_with(ENCRYPTED_MAGIC) {
        if archive_bytes.len() as u64 > MAX_ENCRYPTED_CONTAINER_BYTES {
            return Err(LiteBoxCoreError::ArchiveSecurityViolation {
                reason: format!(
                    "encrypted container size {} exceeds hard limit {MAX_ENCRYPTED_CONTAINER_BYTES}",
                    archive_bytes.len()
                ),
            });
        }
        let Some(pass) = passphrase.filter(|p| !p.is_empty()) else {
            return Err(LiteBoxCoreError::DecryptionFailed);
        };
        return decrypt_container_in_place(archive_bytes, pass);
    }

    if archive_bytes.len() as u64 > HARD_MAX_UNCOMPRESSED_BYTES {
        return Err(LiteBoxCoreError::ArchiveSecurityViolation {
            reason: format!(
                "archive payload size {} exceeds hard limit {HARD_MAX_UNCOMPRESSED_BYTES}",
                archive_bytes.len()
            ),
        });
    }

    // Refuse plaintext fallback when caller explicitly supplied a passphrase expecting encryption.
    if passphrase.is_some() {
        return Err(LiteBoxCoreError::DecryptionFailed);
    }

    Ok(archive_bytes)
}

fn build_zip_bytes(
    manifest_json: &str,
    icon_png_bytes: Option<&[u8]>,
) -> Result<Vec<u8>, LiteBoxCoreError> {
    let mut cursor = Cursor::new(Vec::new());
    {
        let mut writer = ZipWriter::new(&mut cursor);
        let opts = SimpleFileOptions::default().compression_method(CompressionMethod::Deflated);

        writer
            .start_file("manifest.json", opts)
            .map_err(|e| LiteBoxCoreError::ParseError {
                reason: format!("failed to start manifest.json in ZIP: {e}"),
            })?;
        writer
            .write_all(manifest_json.as_bytes())
            .map_err(|e| LiteBoxCoreError::ParseError {
                reason: format!("failed to write manifest.json to ZIP: {e}"),
            })?;

        if let Some(icon) = icon_png_bytes.filter(|b| !b.is_empty()) {
            writer
                .start_file("icon.png", opts)
                .map_err(|e| LiteBoxCoreError::ParseError {
                    reason: format!("failed to start icon.png in ZIP: {e}"),
                })?;
            writer
                .write_all(icon)
                .map_err(|e| LiteBoxCoreError::ParseError {
                    reason: format!("failed to write icon.png to ZIP: {e}"),
                })?;
        }

        writer.finish().map_err(|e| LiteBoxCoreError::ParseError {
            reason: format!("failed to finalize ZIP archive: {e}"),
        })?;
    }
    Ok(cursor.into_inner())
}

fn is_retained_backup_entry(path: &str) -> bool {
    matches!(
        path,
        "manifest.json"
            | "icon.png"
            | "icons/custom.png"
            | "icons/favicon.png"
            | "icons/monogram.png"
    )
}

struct ExtractedZipCandidates {
    validated: ValidatedManifest,
    files: HashMap<String, Vec<u8>>,
    other_indices: HashMap<String, usize>,
}

fn extract_zip_manifest_and_candidates(
    zip_bytes: &[u8],
    max_entries: u32,
    max_uncompressed: u64,
) -> Result<ExtractedZipCandidates, LiteBoxCoreError> {
    let mut archive =
        ZipArchive::new(Cursor::new(zip_bytes)).map_err(|e| LiteBoxCoreError::ParseError {
            reason: format!("invalid ZIP archive: {e}"),
        })?;
    if archive.has_duplicate_names() {
        return Err(LiteBoxCoreError::ArchiveSecurityViolation {
            reason: "duplicate ZIP entry names are forbidden".to_string(),
        });
    }
    if archive.len() > max_entries as usize {
        return Err(LiteBoxCoreError::ArchiveSecurityViolation {
            reason: format!(
                "archive entry count {} exceeds limit {max_entries}",
                archive.len()
            ),
        });
    }

    let mut seen_paths = HashSet::with_capacity(archive.len());
    let mut files = HashMap::new();
    let mut other_indices = HashMap::new();
    let mut scratch = [0u8; 8192];
    let mut total_uncompressed: u64 = 0;

    for index in 0..archive.len() {
        let mut file = archive
            .by_index(index)
            .map_err(|e| LiteBoxCoreError::ParseError {
                reason: format!("failed to open ZIP entry {index}: {e}"),
            })?;
        if file.is_symlink() {
            return Err(LiteBoxCoreError::ArchiveSecurityViolation {
                reason: "symlink entries are forbidden in .litebox archives".to_string(),
            });
        }
        let is_dir = file.is_dir();
        let raw_name = file
            .name()
            .map_err(|e| LiteBoxCoreError::ArchiveSecurityViolation {
                reason: format!("invalid ZIP entry name: {e}"),
            })?
            .into_owned();
        let normalized_path = validate_zip_member_path(&raw_name, is_dir)?;
        if !seen_paths.insert(normalized_path.clone()) {
            return Err(LiteBoxCoreError::ArchiveSecurityViolation {
                reason: format!("duplicate ZIP entry path: {normalized_path}"),
            });
        }
        if is_dir {
            continue;
        }
        let remaining = max_uncompressed.saturating_sub(total_uncompressed);
        if file.size() > remaining {
            return Err(LiteBoxCoreError::ArchiveSecurityViolation {
                reason: format!(
                    "entry '{normalized_path}' declared size {} exceeds remaining budget {remaining}",
                    file.size()
                ),
            });
        }
        if is_retained_backup_entry(&normalized_path) {
            let buf = read_entry_bounded(&mut file, remaining, &normalized_path)?;
            total_uncompressed = total_uncompressed.saturating_add(buf.len() as u64);
            files.insert(normalized_path, buf);
        } else {
            let drained =
                drain_entry_bounded(&mut file, remaining, &normalized_path, &mut scratch)?;
            total_uncompressed = total_uncompressed.saturating_add(drained);
            other_indices.insert(normalized_path, index);
        }
    }

    let manifest_bytes =
        files
            .remove("manifest.json")
            .ok_or_else(|| LiteBoxCoreError::InvalidManifest {
                reason: "archive is missing manifest.json".to_string(),
            })?;
    let manifest_str =
        std::str::from_utf8(&manifest_bytes).map_err(|_| LiteBoxCoreError::InvalidManifest {
            reason: "manifest.json is not valid UTF-8".to_string(),
        })?;
    let validated = validate_and_normalize_manifest(manifest_str)?;
    Ok(ExtractedZipCandidates {
        validated,
        files,
        other_indices,
    })
}

fn load_step1_icon_if_unretained(
    zip_bytes: &[u8],
    step1_path: Option<&str>,
    files: &mut HashMap<String, Vec<u8>>,
    other_indices: &HashMap<String, usize>,
    max_uncompressed: u64,
) -> Result<Option<Vec<u8>>, LiteBoxCoreError> {
    let Some(path) = step1_path else {
        return Ok(None);
    };
    if let Some(bytes) = files.remove(path) {
        return Ok(Some(bytes));
    }
    let Some(&idx) = other_indices.get(path) else {
        return Ok(None);
    };
    let mut archive =
        ZipArchive::new(Cursor::new(zip_bytes)).map_err(|e| LiteBoxCoreError::ParseError {
            reason: format!("invalid ZIP archive: {e}"),
        })?;
    let mut file = archive
        .by_index(idx)
        .map_err(|e| LiteBoxCoreError::ParseError {
            reason: format!("failed to re-open ZIP entry {idx}: {e}"),
        })?;
    let buf = read_entry_bounded(&mut file, max_uncompressed, path)?;
    Ok(Some(buf))
}

fn drain_entry_bounded<R: Read>(
    reader: &mut R,
    remaining: u64,
    entry_path: &str,
    scratch: &mut [u8],
) -> Result<u64, LiteBoxCoreError> {
    let mut total = 0u64;
    let mut limited = reader.take(remaining.saturating_add(1));
    loop {
        match limited.read(scratch) {
            Ok(0) => break,
            Ok(n) => {
                total = total.saturating_add(n as u64);
                if total > remaining {
                    return Err(LiteBoxCoreError::ArchiveSecurityViolation {
                        reason: format!(
                            "entry '{entry_path}' exceeded remaining uncompressed byte budget ({remaining})"
                        ),
                    });
                }
            }
            Err(e) if e.kind() == std::io::ErrorKind::Interrupted => continue,
            Err(e) => {
                let msg = e.to_string();
                return Err(
                    if msg.contains("larger than its declared uncompressed size") {
                        LiteBoxCoreError::ArchiveSecurityViolation {
                            reason: format!(
                                "entry '{entry_path}' exceeded declared uncompressed size ({msg})"
                            ),
                        }
                    } else {
                        LiteBoxCoreError::ParseError {
                            reason: format!("failed to decompress ZIP entry '{entry_path}': {e}"),
                        }
                    },
                );
            }
        }
    }
    Ok(total)
}

fn read_entry_bounded<R: Read>(
    reader: &mut R,
    remaining: u64,
    entry_path: &str,
) -> Result<Vec<u8>, LiteBoxCoreError> {
    let cap_hint = usize::try_from(remaining)
        .unwrap_or(PREALLOC_CAP_HINT)
        .min(PREALLOC_CAP_HINT);
    let mut buf = Vec::with_capacity(cap_hint);
    reader
        .take(remaining.saturating_add(1))
        .read_to_end(&mut buf)
        .map_err(|e| {
            let msg = e.to_string();
            if msg.contains("larger than its declared uncompressed size") {
                LiteBoxCoreError::ArchiveSecurityViolation {
                    reason: format!(
                        "entry '{entry_path}' exceeded declared uncompressed size ({msg})"
                    ),
                }
            } else {
                LiteBoxCoreError::ParseError {
                    reason: format!("failed to decompress ZIP entry '{entry_path}': {e}"),
                }
            }
        })?;

    if buf.len() as u64 > remaining {
        return Err(LiteBoxCoreError::ArchiveSecurityViolation {
            reason: format!(
                "entry '{entry_path}' exceeded remaining uncompressed byte budget ({remaining})"
            ),
        });
    }

    Ok(buf)
}

fn validate_zip_entry_path(raw_name: &str) -> Result<String, LiteBoxCoreError> {
    validate_zip_member_path(raw_name, false)
}

fn validate_zip_member_path(raw_name: &str, is_dir: bool) -> Result<String, LiteBoxCoreError> {
    if raw_name.is_empty() {
        return Err(LiteBoxCoreError::ArchiveSecurityViolation {
            reason: "ZIP entry path must not be empty".to_string(),
        });
    }
    if raw_name.contains('\0') {
        return Err(LiteBoxCoreError::ArchiveSecurityViolation {
            reason: "ZIP entry path must not contain NUL bytes".to_string(),
        });
    }
    if raw_name.starts_with('/') || raw_name.contains('\\') {
        return Err(LiteBoxCoreError::ArchiveSecurityViolation {
            reason: format!("unsafe ZIP entry path: {raw_name}"),
        });
    }

    let bytes = raw_name.as_bytes();
    if bytes.first().is_some_and(u8::is_ascii_alphabetic) && bytes.get(1) == Some(&b':') {
        return Err(LiteBoxCoreError::ArchiveSecurityViolation {
            reason: format!("Windows drive prefix forbidden in ZIP entry path: {raw_name}"),
        });
    }

    let trimmed = if is_dir {
        raw_name.strip_suffix('/').unwrap_or(raw_name)
    } else if raw_name.ends_with('/') {
        return Err(LiteBoxCoreError::ArchiveSecurityViolation {
            reason: format!("file entry must not end with '/': {raw_name}"),
        });
    } else {
        raw_name
    };

    let mut normalized_parts = Vec::new();
    for segment in trimmed.split('/') {
        if segment.is_empty() || segment == ".." {
            return Err(LiteBoxCoreError::ArchiveSecurityViolation {
                reason: format!("invalid path segment in ZIP entry: {raw_name}"),
            });
        }
        if segment != "." {
            normalized_parts.push(segment);
        }
    }

    if normalized_parts.is_empty() {
        return Err(LiteBoxCoreError::ArchiveSecurityViolation {
            reason: format!("ZIP entry path resolves to empty relative path: {raw_name}"),
        });
    }

    Ok(normalized_parts.join("/"))
}

fn validate_and_normalize_manifest(raw_json: &str) -> Result<ValidatedManifest, LiteBoxCoreError> {
    let mut root: Value =
        serde_json::from_str(raw_json).map_err(|e| LiteBoxCoreError::InvalidManifest {
            reason: format!("invalid manifest JSON: {e}"),
        })?;

    let obj = root
        .as_object_mut()
        .ok_or_else(|| LiteBoxCoreError::InvalidManifest {
            reason: "manifest root must be a JSON object".to_string(),
        })?;

    let version = obj
        .get("manifest_version")
        .and_then(Value::as_i64)
        .ok_or_else(|| LiteBoxCoreError::InvalidManifest {
            reason: "missing integer manifest_version".to_string(),
        })?;
    if !(3..=6).contains(&version) {
        return Err(LiteBoxCoreError::InvalidManifest {
            reason: format!("unsupported manifest_version {version}; expected 3..=6"),
        });
    }

    let name_valid = obj
        .get("name")
        .and_then(Value::as_str)
        .is_some_and(|s| !s.trim().is_empty());
    if !name_valid {
        return Err(LiteBoxCoreError::InvalidManifest {
            reason: "manifest field 'name' must be a non-blank string".to_string(),
        });
    }

    let start_url = obj
        .get("start_url")
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string)
        .ok_or_else(|| LiteBoxCoreError::InvalidManifest {
            reason: "manifest field 'start_url' must be a non-blank string".to_string(),
        })?;

    let needs_key = match obj.get("key") {
        None | Some(Value::Null) => true,
        Some(Value::String(s)) => s.trim().is_empty(),
        Some(_) => {
            return Err(LiteBoxCoreError::InvalidManifest {
                reason: "manifest field 'key' must be a string".to_string(),
            });
        }
    };
    if needs_key {
        obj.insert(
            "key".to_string(),
            Value::String(generate_lite_app_key(start_url)),
        );
    }

    let step1_icon_path = match obj
        .get("icons")
        .and_then(Value::as_array)
        .and_then(|arr| arr.first())
        .and_then(|entry| entry.get("src"))
    {
        None | Some(Value::Null) => None,
        Some(Value::String(src)) => Some(validate_zip_entry_path(src)?),
        Some(_) => {
            return Err(LiteBoxCoreError::InvalidManifest {
                reason: "manifest icons[0].src must be a string".to_string(),
            });
        }
    };

    let manifest_json =
        serde_json::to_string(&root).map_err(|e| LiteBoxCoreError::InvalidManifest {
            reason: format!("failed to serialize normalized manifest: {e}"),
        })?;

    Ok(ValidatedManifest {
        manifest_json,
        step1_icon_path,
    })
}

fn resolve_icon(
    files: &mut HashMap<String, Vec<u8>>,
    step1_path: Option<&str>,
) -> (Option<Vec<u8>>, Option<u8>) {
    let candidates: [(u8, Option<&str>); 5] = [
        (1, step1_path),
        (2, Some("icon.png")),
        (3, Some("icons/custom.png")),
        (4, Some("icons/favicon.png")),
        (5, Some("icons/monogram.png")),
    ];

    for (step, candidate_path) in candidates {
        if let Some(path) = candidate_path {
            if let Some(bytes) = files.remove(path).filter(|b| !b.is_empty()) {
                return (Some(bytes), Some(step));
            }
        }
    }

    (None, None)
}

fn derive_key(
    passphrase: &str,
    salt: &[u8; SALT_LEN],
    out_key: &mut [u8; AES_KEY_LEN],
) -> Result<(), argon2::Error> {
    let params = Params::new(
        ARGON2_M_COST_KIB,
        ARGON2_T_COST,
        ARGON2_P_COST,
        Some(AES_KEY_LEN),
    )?;
    let argon2 = Argon2::new(Algorithm::Argon2id, Version::V0x13, params);
    argon2.hash_password_into(passphrase.as_bytes(), salt, out_key)
}

fn derive_cipher(passphrase: &str, salt: &[u8; SALT_LEN]) -> Result<Aes256Gcm, String> {
    let mut key = [0u8; AES_KEY_LEN];
    let res = derive_key(passphrase, salt, &mut key)
        .map_err(|e| format!("Argon2id key derivation failed: {e}"))
        .and_then(|()| {
            Aes256Gcm::new_from_slice(&key).map_err(|_| "invalid AES-256-GCM key size".to_string())
        });
    key.fill(0);
    std::hint::black_box(&key);
    res
}

fn encrypt_container(plaintext: &[u8], passphrase: &str) -> Result<Vec<u8>, LiteBoxCoreError> {
    let mut salt = [0u8; SALT_LEN];
    SysRng
        .try_fill_bytes(&mut salt)
        .map_err(|e| LiteBoxCoreError::ParseError {
            reason: format!("OS CSPRNG failure for salt: {e}"),
        })?;

    let mut nonce_bytes = [0u8; NONCE_LEN];
    SysRng
        .try_fill_bytes(&mut nonce_bytes)
        .map_err(|e| LiteBoxCoreError::ParseError {
            reason: format!("OS CSPRNG failure for nonce: {e}"),
        })?;

    let mut aad = [0u8; AAD_LEN];
    let (magic_slot, salt_slot) = aad.split_at_mut(ENCRYPTED_MAGIC.len());
    magic_slot.copy_from_slice(ENCRYPTED_MAGIC);
    salt_slot.copy_from_slice(&salt);

    let cipher = derive_cipher(passphrase, &salt)
        .map_err(|reason| LiteBoxCoreError::ParseError { reason })?;

    let nonce = Nonce::from(nonce_bytes);
    let total_len = HEADER_LEN + plaintext.len() + GCM_TAG_LEN;
    let mut container = Vec::with_capacity(total_len);
    container.extend_from_slice(&aad);
    container.extend_from_slice(&nonce_bytes);
    container.extend_from_slice(plaintext);

    let tag = cipher
        .encrypt_inout_detached(&nonce, &aad, (&mut container[HEADER_LEN..]).into())
        .map_err(|_| LiteBoxCoreError::ParseError {
            reason: "AES-256-GCM encryption failed".to_string(),
        })?;
    container.extend_from_slice(tag.as_slice());
    Ok(container)
}

fn decrypt_container_in_place(
    mut container: Vec<u8>,
    passphrase: &str,
) -> Result<Vec<u8>, LiteBoxCoreError> {
    if container.len() as u64 > MAX_ENCRYPTED_CONTAINER_BYTES {
        return Err(LiteBoxCoreError::ArchiveSecurityViolation {
            reason: format!(
                "encrypted container size {} exceeds hard limit {MAX_ENCRYPTED_CONTAINER_BYTES}",
                container.len()
            ),
        });
    }
    if container.len() < MIN_ENCRYPTED_LEN {
        return Err(LiteBoxCoreError::DecryptionFailed);
    }

    if container.get(..ENCRYPTED_MAGIC.len()) != Some(ENCRYPTED_MAGIC.as_slice()) {
        return Err(LiteBoxCoreError::DecryptionFailed);
    }
    let salt: [u8; SALT_LEN] = container[ENCRYPTED_MAGIC.len()..AAD_LEN]
        .try_into()
        .map_err(|_| LiteBoxCoreError::DecryptionFailed)?;
    let nonce_bytes: [u8; NONCE_LEN] = container[AAD_LEN..HEADER_LEN]
        .try_into()
        .map_err(|_| LiteBoxCoreError::DecryptionFailed)?;
    let aad: [u8; AAD_LEN] = container[..AAD_LEN]
        .try_into()
        .map_err(|_| LiteBoxCoreError::DecryptionFailed)?;

    let tag_start = container.len() - GCM_TAG_LEN;
    let tag_bytes: [u8; GCM_TAG_LEN] = container[tag_start..]
        .try_into()
        .map_err(|_| LiteBoxCoreError::DecryptionFailed)?;
    let tag = aes_gcm::Tag::from(tag_bytes);

    let cipher =
        derive_cipher(passphrase, &salt).map_err(|_| LiteBoxCoreError::DecryptionFailed)?;
    let nonce = Nonce::from(nonce_bytes);

    cipher
        .decrypt_inout_detached(
            &nonce,
            &aad,
            (&mut container[HEADER_LEN..tag_start]).into(),
            &tag,
        )
        .map_err(|_| LiteBoxCoreError::DecryptionFailed)?;

    let plaintext_len = tag_start - HEADER_LEN;
    container.copy_within(HEADER_LEN..tag_start, 0);
    container.truncate(plaintext_len);
    Ok(container)
}

#[cfg(test)]
fn decrypt_container(container: &[u8], passphrase: &str) -> Result<Vec<u8>, LiteBoxCoreError> {
    if container.len() as u64 > MAX_ENCRYPTED_CONTAINER_BYTES {
        return Err(LiteBoxCoreError::ArchiveSecurityViolation {
            reason: format!(
                "encrypted container size {} exceeds hard limit {MAX_ENCRYPTED_CONTAINER_BYTES}",
                container.len()
            ),
        });
    }
    if container.len() < MIN_ENCRYPTED_LEN {
        return Err(LiteBoxCoreError::DecryptionFailed);
    }

    let (Some(magic), Some(salt_slice), Some(nonce_slice), Some(ciphertext), Some(aad)) = (
        container.get(..ENCRYPTED_MAGIC.len()),
        container.get(ENCRYPTED_MAGIC.len()..AAD_LEN),
        container.get(AAD_LEN..HEADER_LEN),
        container.get(HEADER_LEN..),
        container.get(..AAD_LEN),
    ) else {
        return Err(LiteBoxCoreError::DecryptionFailed);
    };

    if magic != ENCRYPTED_MAGIC || ciphertext.len() < GCM_TAG_LEN {
        return Err(LiteBoxCoreError::DecryptionFailed);
    }

    let salt: [u8; SALT_LEN] = salt_slice
        .try_into()
        .map_err(|_| LiteBoxCoreError::DecryptionFailed)?;
    let nonce_bytes: [u8; NONCE_LEN] = nonce_slice
        .try_into()
        .map_err(|_| LiteBoxCoreError::DecryptionFailed)?;

    let cipher =
        derive_cipher(passphrase, &salt).map_err(|_| LiteBoxCoreError::DecryptionFailed)?;

    let nonce = Nonce::from(nonce_bytes);
    cipher
        .decrypt(
            &nonce,
            Payload {
                msg: ciphertext,
                aad,
            },
        )
        .map_err(|_| LiteBoxCoreError::DecryptionFailed)
}

fn hex_nibble(byte: u8) -> Option<u8> {
    match byte {
        b'0'..=b'9' => Some(byte - b'0'),
        b'a'..=b'f' => Some(byte - b'a' + 10),
        b'A'..=b'F' => Some(byte - b'A' + 10),
        _ => None,
    }
}

fn decode_fixed_hex<const N: usize>(input: &str) -> Option<[u8; N]> {
    let bytes = input.trim().as_bytes();
    let (chunks, remainder) = bytes.as_chunks::<2>();
    if !remainder.is_empty() || chunks.len() != N {
        return None;
    }

    let mut out = [0u8; N];
    for (dst, &[hi_byte, lo_byte]) in out.iter_mut().zip(chunks) {
        let hi = hex_nibble(hi_byte)?;
        let lo = hex_nibble(lo_byte)?;
        *dst = (hi << 4) | lo;
    }
    Some(out)
}

fn ct_eq(a: &[u8], b: &[u8]) -> bool {
    if a.len() != b.len() {
        return false;
    }
    let mut diff = 0u8;
    for (&x, &y) in a.iter().zip(b.iter()) {
        diff |= x ^ y;
    }
    std::hint::black_box(diff) == 0
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::{Cursor, Write};
    use zip::{write::SimpleFileOptions, CompressionMethod, ZipWriter};

    fn unique_same_len_placeholder(target: &str, used: &HashSet<String>) -> String {
        let len = target.len();
        assert!(len > 0, "placeholder target must be non-empty");
        for idx in 0..10_000usize {
            let tag = format!("{idx:x}");
            let mut buf = vec![b'_'; len];
            for (dst, &src) in buf.iter_mut().zip(tag.as_bytes()) {
                *dst = src;
            }
            let cand = String::from_utf8(buf).expect("ascii placeholder");
            if cand != target && !used.contains(&cand) {
                return cand;
            }
        }
        panic!("exhausted same-length placeholder candidates");
    }

    fn make_raw_zip(entries: &[(&str, &[u8])]) -> Vec<u8> {
        let mut cursor = Cursor::new(Vec::new());
        let mut used_names: HashSet<String> =
            entries.iter().map(|(n, _)| (*n).to_string()).collect();
        let mut written_names: HashSet<String> = HashSet::new();
        let mut patches: Vec<(usize, String, String)> = Vec::new();

        {
            let mut writer = ZipWriter::new(&mut cursor);
            let opts = SimpleFileOptions::default().compression_method(CompressionMethod::Deflated);
            for (idx, (name, data)) in entries.iter().enumerate() {
                let write_name = if written_names.insert((*name).to_string()) {
                    (*name).to_string()
                } else {
                    let placeholder = unique_same_len_placeholder(name, &used_names);
                    used_names.insert(placeholder.clone());
                    patches.push((idx, placeholder.clone(), (*name).to_string()));
                    placeholder
                };
                writer.start_file(&write_name, opts).expect("start file");
                writer.write_all(data).expect("write data");
            }
            writer.finish().expect("finish zip");
        }

        let mut raw = cursor.into_inner();
        if !patches.is_empty() {
            let offsets: Vec<(usize, usize)> = {
                let mut archive = ZipArchive::new(Cursor::new(&raw)).expect("reopen zip");
                patches
                    .iter()
                    .map(|(idx, _, _)| {
                        let f = archive.by_index(*idx).expect("entry by index");
                        (f.header_start() as usize, f.central_header_start() as usize)
                    })
                    .collect()
            };

            for ((_, placeholder, target), (local_start, central_start)) in
                patches.iter().zip(offsets.iter())
            {
                let len = target.len();
                let local_name = &mut raw[local_start + 30..local_start + 30 + len];
                assert_eq!(local_name, placeholder.as_bytes());
                local_name.copy_from_slice(target.as_bytes());

                let central_name = &mut raw[central_start + 46..central_start + 46 + len];
                assert_eq!(central_name, placeholder.as_bytes());
                central_name.copy_from_slice(target.as_bytes());
            }
        }
        raw
    }

    fn default_opts(passphrase: Option<&str>) -> ArchiveExtractOptions {
        ArchiveExtractOptions {
            passphrase: passphrase.map(str::to_string),
            max_entries: 64,
            max_uncompressed_bytes: 16 * 1024 * 1024,
        }
    }

    #[test]
    fn backup_plain_roundtrip_manifest_validation_and_key_autofill() {
        let manifest_no_key =
            r#"{"manifest_version":5,"name":"Example","start_url":"https://example.com/app"}"#;
        let archive =
            create_litebox_archive(manifest_no_key.into(), Some(b"PNGDATA".to_vec()), None)
                .expect("create plain archive");
        let extracted =
            extract_litebox_archive(archive, default_opts(None)).expect("extract plain archive");
        let parsed: serde_json::Value =
            serde_json::from_str(&extracted.manifest_json).expect("json");
        let key = parsed["key"].as_str().expect("autofilled key");
        assert!(key.starts_with("example.com-"));
        assert_eq!(
            extracted.icon_png_bytes.as_deref(),
            Some(b"PNGDATA".as_slice())
        );
        assert_eq!(extracted.icon_source_step, Some(2));

        let bad_ver = r#"{"manifest_version":2,"name":"Old","start_url":"https://example.com"}"#;
        assert!(matches!(
            create_litebox_archive(bad_ver.into(), None, None),
            Err(LiteBoxCoreError::InvalidManifest { .. })
        ));
        let bad_missing =
            r#"{"manifest_version":4,"name":"   ","start_url":"https://example.com"}"#;
        assert!(matches!(
            create_litebox_archive(bad_missing.into(), None, None),
            Err(LiteBoxCoreError::InvalidManifest { .. })
        ));
    }

    #[test]
    fn backup_icon_lookup_preserves_5_step_priority() {
        let m_with_icon0 = br#"{"manifest_version":5,"key":"k","name":"App","start_url":"https://example.com","icons":[{"src":"icons/hero.png"}]}"#;
        let m_plain =
            br#"{"manifest_version":4,"key":"k","name":"App","start_url":"https://example.com"}"#;

        let z1 = make_raw_zip(&[
            ("manifest.json", m_with_icon0),
            ("icons/hero.png", b"step1"),
            ("icon.png", b"step2"),
        ]);
        let r1 = extract_litebox_archive(z1, default_opts(None)).expect("step 1");
        assert_eq!(r1.icon_source_step, Some(1));
        assert_eq!(r1.icon_png_bytes.as_deref(), Some(b"step1".as_slice()));

        let z3 = make_raw_zip(&[
            ("manifest.json", m_plain),
            ("icons/custom.png", b"step3"),
            ("icons/favicon.png", b"step4"),
        ]);
        let r3 = extract_litebox_archive(z3, default_opts(None)).expect("step 3");
        assert_eq!(r3.icon_source_step, Some(3));
        assert_eq!(r3.icon_png_bytes.as_deref(), Some(b"step3".as_slice()));

        let z4 = make_raw_zip(&[
            ("manifest.json", m_plain),
            ("icons/favicon.png", b"step4"),
            ("icons/monogram.png", b"step5"),
        ]);
        let r4 = extract_litebox_archive(z4, default_opts(None)).expect("step 4");
        assert_eq!(r4.icon_source_step, Some(4));

        let z5 = make_raw_zip(&[("manifest.json", m_plain), ("icons/monogram.png", b"step5")]);
        let r5 = extract_litebox_archive(z5, default_opts(None)).expect("step 5");
        assert_eq!(r5.icon_source_step, Some(5));
        assert_eq!(r5.icon_png_bytes.as_deref(), Some(b"step5".as_slice()));

        let z_none = make_raw_zip(&[("manifest.json", m_plain)]);
        let r_none = extract_litebox_archive(z_none, default_opts(None)).expect("no icon");
        assert_eq!(r_none.icon_source_step, None);
        assert_eq!(r_none.icon_png_bytes, None);
    }

    #[test]
    fn backup_encrypted_lbenc1_roundtrip_and_aad_tamper_detection() {
        let manifest =
            r#"{"manifest_version":5,"key":"k1","name":"App","start_url":"https://example.com"}"#;
        let enc = create_litebox_archive(
            manifest.into(),
            Some(b"IMG".to_vec()),
            Some("correct-horse".into()),
        )
        .expect("create encrypted");
        assert!(enc.starts_with(b"LBENC1\0\0"));

        let dec = extract_litebox_archive(enc.clone(), default_opts(Some("correct-horse")))
            .expect("decrypt ok");
        assert_eq!(dec.icon_png_bytes.as_deref(), Some(b"IMG".as_slice()));

        assert!(matches!(
            extract_litebox_archive(enc.clone(), default_opts(Some("wrong-pass"))),
            Err(LiteBoxCoreError::DecryptionFailed)
        ));
        assert!(matches!(
            extract_litebox_archive(enc.clone(), default_opts(None)),
            Err(LiteBoxCoreError::DecryptionFailed)
        ));
        assert!(matches!(
            create_litebox_archive(manifest.into(), None, Some(String::new())),
            Err(LiteBoxCoreError::ParseError { .. })
        ));
        assert!(matches!(
            extract_litebox_archive(enc.clone(), default_opts(Some(""))),
            Err(LiteBoxCoreError::DecryptionFailed)
        ));

        let mut tampered_salt = enc.clone();
        tampered_salt[10] ^= 0x01;
        assert!(matches!(
            extract_litebox_archive(tampered_salt, default_opts(Some("correct-horse"))),
            Err(LiteBoxCoreError::DecryptionFailed)
        ));

        let mut tampered_ct = enc;
        let last = tampered_ct.len() - 1;
        tampered_ct[last] ^= 0xff;
        assert!(matches!(
            extract_litebox_archive(tampered_ct, default_opts(Some("correct-horse"))),
            Err(LiteBoxCoreError::DecryptionFailed)
        ));

        let plain = create_litebox_archive(manifest.into(), None, None).expect("plain");
        assert!(matches!(
            extract_litebox_archive(plain, default_opts(Some("expected-encrypted"))),
            Err(LiteBoxCoreError::DecryptionFailed)
        ));
    }

    #[test]
    fn backup_rejects_zip_path_traversal_duplicate_entries_and_malicious_manifest_icon_src() {
        let valid_manifest =
            br#"{"manifest_version":5,"key":"k","name":"App","start_url":"https://example.com"}"#;
        for bad_path in ["../evil.txt", "/abs.png", "icons\\win.png", "C:drive.png"] {
            let z = make_raw_zip(&[("manifest.json", valid_manifest), (bad_path, b"x")]);
            assert!(
                matches!(
                    extract_litebox_archive(z, default_opts(None)),
                    Err(LiteBoxCoreError::ArchiveSecurityViolation { .. })
                ),
                "expected ArchiveSecurityViolation for {bad_path}"
            );
        }

        let dup_z = make_raw_zip(&[
            ("manifest.json", valid_manifest),
            ("manifest.json", valid_manifest),
        ]);
        assert!(matches!(
            extract_litebox_archive(dup_z, default_opts(None)),
            Err(LiteBoxCoreError::ArchiveSecurityViolation { .. })
        ));

        let bad_icon_manifest = br#"{"manifest_version":5,"key":"k","name":"App","start_url":"https://example.com","icons":[{"src":"../secret.png"}]}"#;
        let z_bad_icon = make_raw_zip(&[("manifest.json", bad_icon_manifest)]);
        assert!(matches!(
            extract_litebox_archive(z_bad_icon, default_opts(None)),
            Err(LiteBoxCoreError::ArchiveSecurityViolation { .. })
        ));
    }

    #[test]
    fn backup_enforces_entry_count_and_streaming_decompression_zip_bomb_caps() {
        let valid_manifest =
            br#"{"manifest_version":5,"key":"k","name":"App","start_url":"https://example.com"}"#;
        let z_many = make_raw_zip(&[
            ("manifest.json", valid_manifest),
            ("a.txt", b"1"),
            ("b.txt", b"2"),
        ]);
        let strict_entries = ArchiveExtractOptions {
            passphrase: None,
            max_entries: 2,
            max_uncompressed_bytes: 1024 * 1024,
        };
        assert!(matches!(
            extract_litebox_archive(z_many, strict_entries),
            Err(LiteBoxCoreError::ArchiveSecurityViolation { .. })
        ));

        let big_payload = vec![b'A'; 4096];
        let z_big = make_raw_zip(&[("manifest.json", valid_manifest), ("big.bin", &big_payload)]);
        let strict_bytes = ArchiveExtractOptions {
            passphrase: None,
            max_entries: 64,
            max_uncompressed_bytes: 1024,
        };
        assert!(matches!(
            extract_litebox_archive(z_big, strict_bytes),
            Err(LiteBoxCoreError::ArchiveSecurityViolation { .. })
        ));

        let zero_defaults = ArchiveExtractOptions {
            passphrase: None,
            max_entries: 0,
            max_uncompressed_bytes: 0,
        };
        let z_ok = make_raw_zip(&[("manifest.json", valid_manifest)]);
        assert!(extract_litebox_archive(z_ok, zero_defaults).is_ok());

        let uncompressed_over_16mib = vec![0u8; 16 * 1024 * 1024 + 128];
        let z_bomb = make_raw_zip(&[
            ("manifest.json", valid_manifest),
            ("bomb.bin", &uncompressed_over_16mib),
        ]);
        let inflated_cap = ArchiveExtractOptions {
            passphrase: None,
            max_entries: u32::MAX,
            max_uncompressed_bytes: u64::MAX,
        };
        assert!(matches!(
            extract_litebox_archive(z_bomb, inflated_cap),
            Err(LiteBoxCoreError::ArchiveSecurityViolation { .. })
        ));
    }

    #[test]
    fn backup_edge_cases_directories_truncated_header_empty_icon_and_streaming_limit() {
        let valid_manifest =
            br#"{"manifest_version":3,"key":"  ","name":"App","start_url":"https://example.com"}"#;

        assert!(matches!(
            extract_litebox_archive(Vec::new(), default_opts(None)),
            Err(LiteBoxCoreError::ParseError { .. })
        ));

        let truncated = b"LBENC1\0\0short".to_vec();
        assert!(matches!(
            extract_litebox_archive(truncated, default_opts(Some("pass"))),
            Err(LiteBoxCoreError::DecryptionFailed)
        ));

        let no_manifest = make_raw_zip(&[("icon.png", b"img")]);
        assert!(matches!(
            extract_litebox_archive(no_manifest, default_opts(None)),
            Err(LiteBoxCoreError::InvalidManifest { .. })
        ));

        let dup_norm = make_raw_zip(&[
            ("manifest.json", valid_manifest),
            ("./manifest.json", valid_manifest),
        ]);
        assert!(matches!(
            extract_litebox_archive(dup_norm, default_opts(None)),
            Err(LiteBoxCoreError::ArchiveSecurityViolation { .. })
        ));

        for bad in ["", "a\0b.txt", "a/../b.txt", "icons//a.png", "."] {
            assert!(matches!(
                validate_zip_entry_path(bad),
                Err(LiteBoxCoreError::ArchiveSecurityViolation { .. })
            ));
        }

        // Directory entry alongside file entry works cleanly; empty Step-1 icon falls through to Step 2.
        let mut cursor = Cursor::new(Vec::new());
        {
            let mut writer = ZipWriter::new(&mut cursor);
            let opts = SimpleFileOptions::default().compression_method(CompressionMethod::Deflated);
            writer.add_directory("icons/", opts).expect("add dir");
            let m_step1_empty = br#"{"manifest_version":3,"key":" ","name":"App","start_url":"https://example.com","icons":[{"src":"icons/empty.png"}]}"#;
            writer.start_file("manifest.json", opts).expect("manifest");
            writer.write_all(m_step1_empty).expect("write manifest");
            writer.start_file("icons/empty.png", opts).expect("empty");
            writer.start_file("icon.png", opts).expect("step2");
            writer.write_all(b"fallback-step2").expect("write step2");
            writer.finish().expect("finish");
        }
        let extracted =
            extract_litebox_archive(cursor.into_inner(), default_opts(None)).expect("dir + fall");
        assert_eq!(extracted.icon_source_step, Some(2));
        assert_eq!(
            extracted.icon_png_bytes.as_deref(),
            Some(b"fallback-step2".as_slice())
        );

        // Verify streaming reader stops and rejects payloads larger than remaining budget.
        let mut stream = Cursor::new(vec![b'Z'; 100]);
        assert!(matches!(
            read_entry_bounded(&mut stream, 99, "spoofed.bin"),
            Err(LiteBoxCoreError::ArchiveSecurityViolation { .. })
        ));

        // End-to-end spoofed-header zip bomb: declared uncompressed size = 10, actual stream = 4096.
        let mut spoofed_zip = make_raw_zip(&[
            ("manifest.json", valid_manifest),
            ("bomb.bin", &vec![b'B'; 4096]),
        ]);
        let (local_off, central_off) = {
            let mut archive = ZipArchive::new(Cursor::new(&spoofed_zip)).expect("open spoofed");
            let f = archive.by_index(1).expect("bomb entry");
            (f.header_start() as usize, f.central_header_start() as usize)
        };
        let spoofed_size = 10u32.to_le_bytes();
        spoofed_zip[local_off + 22..local_off + 26].copy_from_slice(&spoofed_size);
        spoofed_zip[central_off + 24..central_off + 28].copy_from_slice(&spoofed_size);
        assert!(matches!(
            extract_litebox_archive(
                spoofed_zip,
                ArchiveExtractOptions {
                    passphrase: None,
                    max_entries: 64,
                    max_uncompressed_bytes: 1024,
                },
            ),
            Err(LiteBoxCoreError::ArchiveSecurityViolation { .. })
        ));
    }

    #[test]
    fn verify_sha256_and_verify_md5_constant_time_valid_and_invalid_hex() {
        assert!(verify_sha256(
            b"abc".to_vec(),
            "BA7816BF8F01CFEA414140DE5DAE2223B00361A396177A9CB410FF61F20015AD".into()
        ));
        assert!(verify_sha256(
            b"abc".to_vec(),
            "  ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad\n".into()
        ));
        assert!(!verify_sha256(
            b"abc".to_vec(),
            "0000000000000000000000000000000000000000000000000000000000000000".into()
        ));
        assert!(!verify_sha256(b"abc".to_vec(), "not-hex".into()));
        assert!(verify_md5(
            b"abc".to_vec(),
            "900150983cd24fb0d6963f7d28e17f72".into()
        ));
        assert!(!verify_md5(
            b"abc".to_vec(),
            "900150983cd24fb0d6963f7d28e17f73".into()
        ));
        assert!(!verify_md5(b"abc".to_vec(), "0000".into()));
    }

    #[test]
    fn backup_rejects_oversized_encrypted_and_plain_payloads_before_kdf() {
        let mut oversized_enc = vec![0u8; MAX_ENCRYPTED_CONTAINER_BYTES as usize + 1];
        oversized_enc[..ENCRYPTED_MAGIC.len()].copy_from_slice(ENCRYPTED_MAGIC);
        assert!(matches!(
            extract_litebox_archive(oversized_enc.clone(), default_opts(Some("wrong-pass"))),
            Err(LiteBoxCoreError::ArchiveSecurityViolation { .. })
        ));
        assert!(matches!(
            decrypt_container(&oversized_enc, "wrong-pass"),
            Err(LiteBoxCoreError::ArchiveSecurityViolation { .. })
        ));

        let oversized_plain = vec![0u8; HARD_MAX_UNCOMPRESSED_BYTES as usize + 1];
        assert!(matches!(
            extract_litebox_archive(oversized_plain, default_opts(Some("wrong-pass"))),
            Err(LiteBoxCoreError::ArchiveSecurityViolation { .. })
        ));
    }

    #[test]
    fn backup_accepts_manifest_v6_with_sandbox_fields_and_rejects_v2_and_v7() {
        let v6_manifest = r#"{
            "manifest_version": 6,
            "key": "example.com-deadbeef",
            "name": "Sandboxed App",
            "start_url": "https://example.com/",
            "custom_sandbox_profile": {"id": "custom:work", "name": "Work"},
            "sandbox_policy": {"proxy": {"scheme": "SOCKS5"}},
            "sandbox_domain_rules": [{"domain": "example.com"}]
        }"#;

        let archive = create_litebox_archive(v6_manifest.into(), None, None)
            .expect("v6 manifest archive creation succeeds");
        let extracted =
            extract_litebox_archive(archive, default_opts(None)).expect("v6 extraction succeeds");
        let parsed: serde_json::Value =
            serde_json::from_str(&extracted.manifest_json).expect("valid json");
        assert_eq!(parsed["manifest_version"].as_i64(), Some(6));
        assert_eq!(parsed["custom_sandbox_profile"]["id"], "custom:work");
        assert_eq!(parsed["sandbox_policy"]["proxy"]["scheme"], "SOCKS5");
        assert_eq!(parsed["sandbox_domain_rules"][0]["domain"], "example.com");

        for version in [3, 4, 5] {
            let m = format!(
                r#"{{"manifest_version":{version},"key":"k","name":"App","start_url":"https://example.com/"}}"#
            );
            let z = create_litebox_archive(m, None, None).expect("v3-v5 create");
            assert!(extract_litebox_archive(z, default_opts(None)).is_ok());
        }

        for bad_version in [2, 7] {
            let bad = format!(
                r#"{{"manifest_version":{bad_version},"key":"k","name":"App","start_url":"https://example.com/"}}"#
            );
            let err = create_litebox_archive(bad, None, None).unwrap_err();
            assert!(
                matches!(err, LiteBoxCoreError::InvalidManifest { ref reason } if reason.contains("expected 3..=6")),
                "unexpected error for version {bad_version}: {err:?}"
            );
        }
    }

    #[test]
    fn verify_checksums_and_file_checksums_validate_streaming_dual_digests_and_reject_symlinks() {
        let payload = vec![b'A'; 140_000]; // Spans > 2x 64 KiB read chunks
        let expected_sha: String = Sha256::digest(&payload)
            .iter()
            .map(|b| format!("{b:02x}"))
            .collect();
        let expected_md5: String = Md5::digest(&payload)
            .iter()
            .map(|b| format!("{b:02x}"))
            .collect();

        assert!(verify_checksums(
            payload.clone(),
            Some(expected_sha.clone()),
            Some(expected_md5.clone())
        ));
        assert!(!verify_checksums(
            payload.clone(),
            Some("not-hex".into()),
            Some(expected_md5.clone())
        ));
        assert!(!verify_checksums(
            payload.clone(),
            Some(expected_sha.clone()),
            Some("00".repeat(16))
        ));

        let temp_dir = std::env::temp_dir().join(format!("litebox-chk-{}", std::process::id()));
        std::fs::create_dir_all(&temp_dir).expect("mkdir");
        let file_path = temp_dir.join("payload.bin");
        std::fs::write(&file_path, &payload).expect("write payload");
        let path_str = file_path.to_string_lossy().into_owned();

        assert!(verify_file_checksums(
            path_str.clone(),
            Some(expected_sha.clone()),
            Some(expected_md5.clone())
        ));
        assert!(verify_file_checksums(path_str.clone(), None, None));
        assert!(!verify_file_checksums(
            path_str.clone(),
            Some("00".repeat(32)),
            None
        ));
        assert!(!verify_file_checksums(
            temp_dir.to_string_lossy().into_owned(),
            None,
            None
        ));
        assert!(!verify_file_checksums(
            temp_dir
                .join("../payload.bin")
                .to_string_lossy()
                .into_owned(),
            Some(expected_sha.clone()),
            None
        ));

        #[cfg(unix)]
        {
            let link_path = temp_dir.join("payload.link");
            std::os::unix::fs::symlink(&file_path, &link_path).expect("symlink");
            assert!(!verify_file_checksums(
                link_path.to_string_lossy().into_owned(),
                Some(expected_sha),
                Some(expected_md5)
            ));
        }

        let _ = std::fs::remove_dir_all(&temp_dir);
    }

    #[test]
    fn extract_litebox_archive_reads_step1_icon_before_manifest_and_drains_unrelated_entries() {
        let custom_icon = b"step1-icon-before-manifest";
        let extra_blob = vec![b'X'; 32_768];
        let manifest = br#"{"manifest_version":6,"key":"app","name":"App","start_url":"https://example.com/","icons":[{"src":"assets/logo.png"}]}"#;
        let zip = make_raw_zip(&[
            ("assets/logo.png", custom_icon),
            ("unused/large.bin", &extra_blob),
            ("manifest.json", manifest),
        ]);
        let extracted = extract_litebox_archive(zip, default_opts(None)).expect("extract ok");
        assert_eq!(extracted.icon_source_step, Some(1));
        assert_eq!(
            extracted.icon_png_bytes.as_deref(),
            Some(custom_icon.as_slice())
        );
    }
}
