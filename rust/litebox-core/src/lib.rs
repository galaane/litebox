uniffi::setup_scaffolding!();

pub mod backup;
pub mod blocker;
pub mod error;
pub mod feeds;
pub mod readability;
pub mod tracking;
pub mod ua;
pub mod userscript;
pub mod utils;

pub use backup::{
    create_litebox_archive, extract_litebox_archive, verify_checksums, verify_file_checksums,
    verify_md5, verify_sha256, ArchiveExtractOptions, ExtractedLiteBoxArchive,
};
pub use blocker::{ContentBlockerEngine, ParsedHostsResult};
pub use error::LiteBoxCoreError;
pub use feeds::{
    deduplicate_entries, deduplicate_title_indices, extract_monitor_entries,
    parse_syndication_feed, FeedArticleItem,
};
pub use readability::{
    extract_article, extract_page_metadata, extract_page_source_bundle, parse_web_manifest,
    ArticleBlock, ExtractedArticle, PageMetadata, PageSourceBundle, TextSpan, WebManifestResult,
};
pub use tracking::{clean_url, CleanedUrlResult};
pub use ua::{
    resolve_user_agent, resolve_user_agent_with_mode, UserAgentBrandVersion, UserAgentResolution,
};
pub use userscript::{
    match_userscript_url, parse_userscript, select_matching_script_indices,
    select_matching_scripts, serialize_userscript, validate_userscript_compatibility,
    UserScriptHeaderEntry, UserScriptMatchDescriptor, UserScriptRecord, UserScriptRunAt,
};
pub use utils::{
    extract_first_url, generate_lite_app_key, normalize_url_or_search, parse_icon_size,
    sanitize_filename, url_cache_md5_32,
};

#[uniffi::export]
pub fn litebox_core_version() -> String {
    env!("CARGO_PKG_VERSION").to_string()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn returns_package_version() {
        assert_eq!(litebox_core_version(), "0.1.0");
    }
}
