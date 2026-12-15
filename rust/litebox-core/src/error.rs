#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum LiteBoxCoreError {
    #[error("Invalid URL: {reason}")]
    InvalidUrl { reason: String },
    #[error("Invalid PSL data: {reason}")]
    InvalidPublicSuffixList { reason: String },
    #[error("Parse failure: {reason}")]
    ParseError { reason: String },
    #[error("Archive security violation: {reason}")]
    ArchiveSecurityViolation { reason: String },
    #[error("Archive decryption failed or invalid passphrase")]
    DecryptionFailed,
    #[error("Invalid manifest: {reason}")]
    InvalidManifest { reason: String },
    #[error("Unsupported UserScript directives")]
    UnsupportedUserScript,
    #[error("Regex error: {reason}")]
    RegexError { reason: String },
    #[error("Invalid content blocker snapshot: {reason}")]
    InvalidSnapshot { reason: String },
    #[error("Snapshot I/O error: {reason}")]
    SnapshotIo { reason: String },
}
