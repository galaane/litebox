use std::borrow::Cow;
use std::fmt::Write as _;
use std::net::{Ipv4Addr, Ipv6Addr};
use std::sync::Arc;

use md5::{Digest, Md5};
use url::Url;

use crate::blocker::ContentBlockerEngine;
use crate::error::LiteBoxCoreError;

const NON_HTTP_ALLOWED_PREFIXES: [&str; 12] = [
    "about:",
    "chrome://",
    "content://",
    "data:",
    "file://",
    "ftp://",
    "geo:",
    "javascript:",
    "mailto:",
    "rtsp://",
    "sms:",
    "tel:",
];

const ALL_ALLOWED_PREFIXES: [&str; 14] = [
    "http://",
    "https://",
    "about:",
    "chrome://",
    "content://",
    "data:",
    "file://",
    "ftp://",
    "geo:",
    "javascript:",
    "mailto:",
    "rtsp://",
    "sms:",
    "tel:",
];

fn is_invalid_filename_char(c: char) -> bool {
    matches!(
        c,
        '&' | '|' | '\\' | '?' | '*' | '<' | '"' | ':' | '>' | '[' | ']' | '/' | '\'' | '\x00'
            ..='\x1f' | '\x7f'
    )
}

fn is_url_terminator(c: char) -> bool {
    c.is_whitespace()
        || matches!(
            c,
            '<' | '>' | '"' | '{' | '}' | '|' | '\\' | '^' | '`' | '\x00'..='\x1f' | '\x7f'
        )
}

/// Generates an 8-character lowercase hexadecimal CSPRNG identifier.
pub(crate) fn random_hex_8() -> String {
    format!("{:08x}", rand::random::<u32>())
}

/// Returns whether `url` uses `http` or `https` and has a host.
pub(crate) fn is_http_url(url: &Url) -> bool {
    matches!(url.scheme(), "http" | "https") && url.has_host()
}

/// Trims `raw` and parses it only if it is an `http` or `https` URL with a host.
pub(crate) fn parse_http_url_opt(raw: &str) -> Option<Url> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return None;
    }
    let parsed = Url::parse(trimmed).ok()?;
    is_http_url(&parsed).then_some(parsed)
}

/// Trims `raw` and parses it as an `http` or `https` URL with a host, returning `InvalidUrl` with `label` otherwise.
pub(crate) fn parse_http_url(raw: &str, label: &str) -> Result<Url, LiteBoxCoreError> {
    let parsed = Url::parse(raw.trim()).map_err(|e| LiteBoxCoreError::InvalidUrl {
        reason: format!("invalid {label}: {e}"),
    })?;
    if !is_http_url(&parsed) {
        return Err(LiteBoxCoreError::InvalidUrl {
            reason: format!("{label} must use http or https: {}", parsed.scheme()),
        });
    }
    Ok(parsed)
}

/// Generates a unique Lite-App storage key (`"{host}-{hex8}"` or `"{hex8}"`).
#[uniffi::export]
pub fn generate_lite_app_key(start_url: String) -> String {
    let short_id = random_hex_8();
    if let Ok(parsed) = Url::parse(start_url.trim()) {
        if let Some(host) = parsed.host_str() {
            if !host.is_empty() {
                return format!("{host}-{short_id}");
            }
        }
    }
    short_id
}

/// Sanitizes an arbitrary label into a safe filename capped at 128 Unicode scalar values.
#[uniffi::export]
pub fn sanitize_filename(name: String) -> String {
    let mut cleaned = String::with_capacity(name.len().min(128));
    let mut prev_ascii_space = false;
    for ch in name.chars().take(128) {
        if ch == ' ' || is_invalid_filename_char(ch) {
            if !prev_ascii_space {
                cleaned.push(' ');
                prev_ascii_space = true;
            }
        } else {
            cleaned.push(ch);
            prev_ascii_space = false;
        }
    }
    cleaned
        .trim_matches(|c: char| c <= ' ' || c == '.')
        .to_string()
}

fn trim_extracted_url(mut s: &str) -> &str {
    while let Some(last) = s.chars().next_back() {
        let should_trim = match last {
            '.' | ',' | ';' | '!' | '?' | '\'' | '"' => true,
            ')' => {
                let opens = s.bytes().filter(|&b| b == b'(').count();
                let closes = s.bytes().filter(|&b| b == b')').count();
                closes > opens
            }
            ']' => {
                let opens = s.bytes().filter(|&b| b == b'[').count();
                let closes = s.bytes().filter(|&b| b == b']').count();
                closes > opens
            }
            _ => false,
        };
        if should_trim {
            s = &s[..s.len() - last.len_utf8()];
        } else {
            break;
        }
    }
    s
}

fn find_extracted_url(text: &str) -> Option<String> {
    let mut search_from = 0usize;
    while let Some(rel) = text.get(search_from..)?.find("http") {
        let start = search_from + rel;
        let tail = text.get(start..)?;
        let prefix_len = if tail.starts_with("https://") {
            8
        } else if tail.starts_with("http://") {
            7
        } else {
            search_from = start + 4;
            continue;
        };
        let after_prefix = &tail[prefix_len..];
        let body_len = after_prefix
            .char_indices()
            .find(|&(_, c)| is_url_terminator(c))
            .map_or(after_prefix.len(), |(idx, _)| idx);
        if body_len == 0 {
            search_from = start + prefix_len;
            continue;
        }
        let candidate = &tail[..prefix_len + body_len];
        let trimmed = trim_extracted_url(candidate);
        if Url::parse(trimmed).is_ok_and(|parsed| parsed.host().is_some()) {
            return Some(trimmed.to_string());
        }
        search_from = start + prefix_len + body_len;
    }
    None
}

/// Extracts the first `http://` or `https://` URL substring from text, if present.
#[uniffi::export]
pub fn extract_first_url(text: String) -> Option<String> {
    find_extracted_url(&text)
}

pub(crate) fn starts_with_any_ascii_ci(s: &str, prefixes: &[&str]) -> bool {
    prefixes.iter().any(|prefix| {
        s.get(..prefix.len())
            .is_some_and(|head| head.eq_ignore_ascii_case(prefix))
    })
}

fn normalize_scheme_slashes(trimmed: &str) -> Cow<'_, str> {
    if let Some(rest) = trimmed.strip_prefix("://") {
        let mut out = String::with_capacity(8 + rest.len());
        out.push_str("https://");
        out.push_str(rest);
        return Cow::Owned(out);
    }
    if trimmed.starts_with("//") {
        let mut out = String::with_capacity(6 + trimmed.len());
        out.push_str("https:");
        out.push_str(trimmed);
        return Cow::Owned(out);
    }
    let bytes = trimmed.as_bytes();
    if bytes.first().is_some_and(u8::is_ascii_alphabetic) {
        let mut idx = 1usize;
        while let Some(&b) = bytes.get(idx) {
            if b.is_ascii_alphanumeric() || matches!(b, b'+' | b'-' | b'.') {
                idx += 1;
            } else {
                break;
            }
        }
        if bytes.get(idx) == Some(&b':') && bytes.get(idx + 1) == Some(&b'/') {
            let mut slash_end = idx + 1;
            while bytes.get(slash_end) == Some(&b'/') {
                slash_end += 1;
            }
            let rest = &trimmed[slash_end..];
            // Match `scheme_slash_re` single-line `.` semantics.
            if !rest.contains('\n') {
                let scheme = &trimmed[..idx];
                let slash_count = slash_end - (idx + 1);
                let is_authority_scheme = ["http", "https", "ftp", "rtsp", "chrome", "content"]
                    .into_iter()
                    .find(|&s| scheme.eq_ignore_ascii_case(s));
                if let Some(canonical_scheme) = is_authority_scheme {
                    if slash_count == 2 && scheme == canonical_scheme {
                        return Cow::Borrowed(trimmed);
                    }
                    let mut out = String::with_capacity(canonical_scheme.len() + 3 + rest.len());
                    out.push_str(canonical_scheme);
                    out.push_str("://");
                    out.push_str(rest);
                    return Cow::Owned(out);
                }
                if scheme.eq_ignore_ascii_case("file") {
                    // Preserve `file://host/path` (2 slashes) and `file:///` (3+ slashes),
                    // while normalizing single-slash `file:/path` to `file:///path`.
                    if (slash_count == 2 || slash_count >= 3) && scheme == "file" {
                        return Cow::Borrowed(trimmed);
                    }
                    let mut out = String::with_capacity(8 + rest.len());
                    out.push_str(if slash_count == 2 {
                        "file://"
                    } else {
                        "file:///"
                    });
                    out.push_str(rest);
                    return Cow::Owned(out);
                }
            }
        }
    }
    Cow::Borrowed(trimmed)
}

fn extract_raw_host(candidate: &str) -> &str {
    let after_scheme = candidate
        .split_once("://")
        .map_or(candidate, |(_, rest)| rest);
    let authority = after_scheme.split(['/', '?', '#']).next().unwrap_or("");
    let host_port = authority.rsplit_once('@').map_or(authority, |(_, hp)| hp);
    if host_port.starts_with('[') {
        host_port.find(']').map_or("", |end| &host_port[..=end])
    } else {
        host_port.split_once(':').map_or(host_port, |(h, _)| h)
    }
}

fn parse_bracketed_ipv6(raw_host: &str) -> Option<Ipv6Addr> {
    let inner = raw_host.strip_prefix('[')?.strip_suffix(']')?;
    inner.parse::<Ipv6Addr>().ok()
}

fn is_valid_fallback_domain(host: &str) -> bool {
    let stripped = host.strip_suffix('.').unwrap_or(host);
    if stripped.is_empty() {
        return false;
    }
    let mut count = 0usize;
    let mut last = "";
    for label in stripped.split('.') {
        if label.is_empty() {
            return false;
        }
        count += 1;
        last = label;
    }
    if count < 2 || last.len() < 2 {
        return false;
    }
    last.bytes().all(|b| b.is_ascii_alphabetic())
        || (last.len() > 4
            && last
                .get(..4)
                .is_some_and(|p| p.eq_ignore_ascii_case("xn--"))
            && last
                .bytes()
                .skip(4)
                .all(|b| b.is_ascii_alphanumeric() || b == b'-'))
}

fn rfc3986_encode(input: &str) -> String {
    let mut out = String::with_capacity(input.len());
    for &b in input.as_bytes() {
        if b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_' | b'.' | b'~') {
            out.push(b as char);
        } else {
            let _ = write!(out, "%{b:02X}");
        }
    }
    out
}

/// Normalizes omnibox input into a navigable URL or search query URL using `search_template`.
#[uniffi::export]
pub fn normalize_url_or_search(
    input: String,
    search_template: String,
    blocker: Option<Arc<ContentBlockerEngine>>,
) -> Option<String> {
    let trimmed = input.trim_matches(|c: char| c <= ' ');
    if trimmed.is_empty() {
        return None;
    }

    // Step 1: scheme-aware slash normalization and non-HTTP(S) allowlist pass-through.
    let normalized = normalize_scheme_slashes(trimmed);
    if starts_with_any_ascii_ci(&normalized, &NON_HTTP_ALLOWED_PREFIXES) {
        return Some(normalized.into_owned());
    }

    // Step 2: single-token HTTP(S) URL / IPv4 / IPv6 / explicit localhost / PSL domain validation.
    if !trimmed.chars().any(char::is_whitespace) {
        let has_explicit_http_scheme =
            starts_with_any_ascii_ci(&normalized, &["http://", "https://"]);
        let candidate = if normalized.contains("://")
            || starts_with_any_ascii_ci(&normalized, &ALL_ALLOWED_PREFIXES)
        {
            normalized.into_owned()
        } else if normalized.parse::<Ipv6Addr>().is_ok() {
            format!("https://[{normalized}]")
        } else {
            format!("https://{normalized}")
        };

        if let Ok(parsed) = Url::parse(&candidate) {
            if matches!(parsed.scheme(), "http" | "https") {
                let raw_host = extract_raw_host(&candidate);
                let host_accepted = match parsed.host() {
                    Some(url::Host::Ipv4(_)) => raw_host.parse::<Ipv4Addr>().is_ok(),
                    Some(url::Host::Ipv6(_)) => parse_bracketed_ipv6(raw_host).is_some(),
                    Some(url::Host::Domain(host_str)) => {
                        (has_explicit_http_scheme && host_str.eq_ignore_ascii_case("localhost"))
                            || match blocker.as_deref() {
                                Some(engine) => engine.has_known_public_suffix(host_str),
                                None => is_valid_fallback_domain(host_str),
                            }
                    }
                    None => false,
                };
                if host_accepted {
                    return Some(candidate);
                }
            }
        }
    } else if !starts_with_any_ascii_ci(trimmed, &["http:///", "https:///"]) {
        // Step 3: extract embedded HTTP(S) URL from multi-word prose.
        if let Some(found) = find_extracted_url(trimmed) {
            return Some(found);
        }
    }

    // Step 4: RFC 3986 UTF-8 search query fallback.
    if search_template.trim().is_empty() {
        return None;
    }
    let encoded = rfc3986_encode(trimmed);
    if search_template.contains("%s") {
        Some(search_template.replace("%s", &encoded))
    } else {
        Some(format!("{search_template}{encoded}"))
    }
}

/// Returns the 32-character lowercase hexadecimal MD5 digest of `url`.
#[uniffi::export]
pub fn url_cache_md5_32(url: String) -> String {
    let digest = Md5::digest(url.as_bytes());
    let mut out = String::with_capacity(32);
    for b in digest {
        let _ = write!(out, "{b:02x}");
    }
    out
}

pub(crate) fn parse_icon_size_ref(sizes_attr: Option<&str>) -> u32 {
    let Some(attr) = sizes_attr else {
        return 0;
    };
    let mut best = 0u32;
    for token in attr.split_whitespace() {
        if let Some((w, h)) = token.split_once(['x', 'X']) {
            if let (Ok(wi), Ok(hi)) = (w.parse::<u32>(), h.parse::<u32>()) {
                best = best.max(wi.max(hi));
            }
        }
    }
    best
}

/// Parses HTML `<link sizes="...">` tokens and returns the maximum edge length in pixels.
#[uniffi::export]
pub fn parse_icon_size(sizes_attr: Option<String>) -> u32 {
    parse_icon_size_ref(sizes_attr.as_deref())
}

#[cfg(test)]
mod tests {
    use super::*;

    const SEARCH: &str = "https://duckduckgo.com/?q=%s";

    fn test_blocker() -> Arc<ContentBlockerEngine> {
        Arc::new(
            ContentBlockerEngine::new(b"com\nco.uk\norg\n*.ck\n!www.ck\n".to_vec())
                .expect("valid psl"),
        )
    }

    #[test]
    fn generate_lite_app_key_uses_random_8_hex_and_host_prefix() {
        let k1 = generate_lite_app_key("https://News.Example.com/path".into());
        let k2 = generate_lite_app_key("https://News.Example.com/path".into());
        let suffix1 = k1.strip_prefix("news.example.com-").expect("host prefix");
        assert_eq!(suffix1.len(), 8);
        assert!(suffix1.chars().all(|c| matches!(c, '0'..='9' | 'a'..='f')));
        assert_ne!(k1, k2);

        let fallback = generate_lite_app_key("not a url".into());
        assert_eq!(fallback.len(), 8);
        assert!(fallback.chars().all(|c| matches!(c, '0'..='9' | 'a'..='f')));
    }

    #[test]
    fn sanitize_filename_extract_url_md5_and_icon_size_match_spec() {
        assert_eq!(
            sanitize_filename("\x01  My: App / v1? [test] 'x'  \x07".into()),
            "My App v1 test x"
        );
        assert_eq!(sanitize_filename("a".repeat(200)).chars().count(), 128);
        assert_eq!(sanitize_filename("???/***".into()), "");
        assert_eq!(sanitize_filename("..".into()), "");
        assert_eq!(sanitize_filename(".".into()), "");
        assert_eq!(sanitize_filename("...".into()), "");
        assert_eq!(sanitize_filename(" . .. . ".into()), "");
        assert_eq!(
            sanitize_filename("..report.tar.gz..".into()),
            "report.tar.gz"
        );
        assert_eq!(sanitize_filename("../etc/passwd".into()), "etc passwd");
        assert_eq!(sanitize_filename("a\x00b\nc.pdf".into()), "a b c.pdf");
        assert_eq!(sanitize_filename("report.pdf".into()), "report.pdf");
        assert_eq!(
            extract_first_url("Check https://example.com/a?b=1&c=2#top now!".into()),
            Some("https://example.com/a?b=1&c=2#top".into())
        );
        assert_eq!(extract_first_url("no url here".into()), None);
        assert_eq!(
            url_cache_md5_32("".into()),
            "d41d8cd98f00b204e9800998ecf8427e"
        );
        assert_eq!(parse_icon_size(Some("48x48 192X128 any bad".into())), 192);
        assert_eq!(parse_icon_size(Some("any".into())), 0);
        assert_eq!(parse_icon_size(None), 0);
    }

    #[test]
    fn normalize_url_or_search_handles_all_14_schemes_and_scheme_aware_slashes() {
        let b = Some(test_blocker());
        assert_eq!(
            normalize_url_or_search("  \t\n ".into(), SEARCH.into(), b.clone()),
            None
        );
        assert_eq!(
            normalize_url_or_search(
                "read https://example.com/x today".into(),
                SEARCH.into(),
                b.clone()
            ),
            Some("https://example.com/x".into())
        );
        assert_eq!(
            normalize_url_or_search("://example.com/a".into(), SEARCH.into(), b.clone()),
            Some("https://example.com/a".into())
        );
        assert_eq!(
            normalize_url_or_search("//example.com/b".into(), SEARCH.into(), b.clone()),
            Some("https://example.com/b".into())
        );
        // Review Focus #2: uppercase authority scheme & wrong slash counts
        assert_eq!(
            normalize_url_or_search(
                "HTTP:///Example.COM:8080/p?q=1".into(),
                SEARCH.into(),
                b.clone()
            ),
            Some("http://Example.COM:8080/p?q=1".into())
        );
        assert_eq!(
            normalize_url_or_search("http:/example.com/path".into(), SEARCH.into(), b.clone()),
            Some("http://example.com/path".into())
        );
        assert_eq!(
            normalize_url_or_search("http:///example.com/path".into(), SEARCH.into(), b.clone()),
            Some("http://example.com/path".into())
        );
        assert_eq!(
            normalize_url_or_search("https:///example.com/path".into(), SEARCH.into(), b.clone()),
            Some("https://example.com/path".into())
        );
        // file:/// preserved, file://host/path preserved, file:/path -> file:///path
        assert_eq!(
            normalize_url_or_search("file:///sdcard/index.html".into(), SEARCH.into(), b.clone()),
            Some("file:///sdcard/index.html".into())
        );
        assert_eq!(
            normalize_url_or_search(
                "file://localhost/sdcard/index.html".into(),
                SEARCH.into(),
                b.clone()
            ),
            Some("file://localhost/sdcard/index.html".into())
        );
        assert_eq!(
            normalize_url_or_search("file:/sdcard/index.html".into(), SEARCH.into(), b.clone()),
            Some("file:///sdcard/index.html".into())
        );
        // Opaque & non-HTTP allowed schemes preserved untouched
        for allowed in [
            "about:blank",
            "chrome://version",
            "content://ai.id.vasperalabs.litebox/doc",
            "data:text/html,<h1>Hi</h1>",
            "ftp://files.example.com/a",
            "geo:37.7,-122.4",
            "javascript:/foo",
            "mailto:user@example.com",
            "rtsp://stream.example.com/live",
            "sms:+12345",
            "tel:+12345",
        ] {
            assert_eq!(
                normalize_url_or_search(allowed.into(), SEARCH.into(), b.clone()),
                Some(allowed.into()),
                "failed for {allowed}"
            );
        }
    }

    #[test]
    fn normalize_url_or_search_classifies_ipv4_psl_unlisted_schemes_and_rfc3986_search() {
        let b = Some(test_blocker());
        assert_eq!(
            normalize_url_or_search("example.com/path?a=1".into(), SEARCH.into(), b.clone()),
            Some("https://example.com/path?a=1".into())
        );
        assert_eq!(
            normalize_url_or_search("192.168.1.1:8080/admin".into(), SEARCH.into(), b.clone()),
            Some("https://192.168.1.1:8080/admin".into())
        );
        // Review Focus #2: shorthand numeric / hex IPs must search, not become IPv4
        assert_eq!(
            normalize_url_or_search("12345".into(), SEARCH.into(), b.clone()),
            Some("https://duckduckgo.com/?q=12345".into())
        );
        assert_eq!(
            normalize_url_or_search("0x7f000001".into(), SEARCH.into(), b.clone()),
            Some("https://duckduckgo.com/?q=0x7f000001".into())
        );
        // Unknown TLD with PSL blocker falls back to search; unlisted scheme falls back to search
        assert_eq!(
            normalize_url_or_search("v1.2".into(), SEARCH.into(), b.clone()),
            Some("https://duckduckgo.com/?q=v1.2".into())
        );
        assert_eq!(
            normalize_url_or_search("foo://example.com".into(), SEARCH.into(), b.clone()),
            Some("https://duckduckgo.com/?q=foo%3A%2F%2Fexample.com".into())
        );
        // RFC 3986 UTF-8 encoding + append template + empty template
        assert_eq!(
            normalize_url_or_search("rust & café ~1".into(), SEARCH.into(), b),
            Some("https://duckduckgo.com/?q=rust%20%26%20caf%C3%A9%20~1".into())
        );
        assert_eq!(
            normalize_url_or_search(
                "hello world".into(),
                "https://search.local/?q=".into(),
                None
            ),
            Some("https://search.local/?q=hello%20world".into())
        );
        assert_eq!(
            normalize_url_or_search("hello world".into(), "  ".into(), None),
            None
        );
        // Blocker = None fallback accepts valid domain TLD
        assert_eq!(
            normalize_url_or_search("example.org".into(), SEARCH.into(), None),
            Some("https://example.org".into())
        );
    }

    #[test]
    fn normalize_url_or_search_and_extract_first_url_preserve_subdelims_utf8_ipv6_and_localhost() {
        let b = Some(test_blocker());

        assert_eq!(
            normalize_url_or_search(
                "https://en.wikipedia.org/wiki/Rust_(programming_language)".into(),
                SEARCH.into(),
                b.clone(),
            ),
            Some("https://en.wikipedia.org/wiki/Rust_(programming_language)".into())
        );
        assert_eq!(
            normalize_url_or_search(
                "https://example.com/news/café".into(),
                SEARCH.into(),
                b.clone(),
            ),
            Some("https://example.com/news/café".into())
        );
        assert_eq!(
            normalize_url_or_search(
                "https://example.com/a'b*c$d[1]".into(),
                SEARCH.into(),
                b.clone(),
            ),
            Some("https://example.com/a'b*c$d[1]".into())
        );

        // IPv6 literals (with scheme, bracketed host+port, and bare IPv6)
        assert_eq!(
            normalize_url_or_search("https://[::1]:8080/health".into(), SEARCH.into(), b.clone(),),
            Some("https://[::1]:8080/health".into())
        );
        assert_eq!(
            normalize_url_or_search("[::1]:8080/health".into(), SEARCH.into(), b.clone()),
            Some("https://[::1]:8080/health".into())
        );
        assert_eq!(
            normalize_url_or_search("::1".into(), SEARCH.into(), b.clone()),
            Some("https://[::1]".into())
        );

        // Explicit http(s)://localhost... is navigable, while bare localhost goes to search
        assert_eq!(
            normalize_url_or_search("http://localhost:8080/api".into(), SEARCH.into(), b.clone()),
            Some("http://localhost:8080/api".into())
        );
        assert_eq!(
            normalize_url_or_search("localhost".into(), SEARCH.into(), b.clone()),
            Some("https://duckduckgo.com/?q=localhost".into())
        );

        // extract_first_url preserves balanced parens & UTF-8 and strips enclosing prose punctuation
        assert_eq!(
            extract_first_url(
                "Check https://en.wikipedia.org/wiki/Rust_(programming_language) now!".into()
            ),
            Some("https://en.wikipedia.org/wiki/Rust_(programming_language)".into())
        );
        assert_eq!(
            extract_first_url("See (https://example.com/foo).".into()),
            Some("https://example.com/foo".into())
        );
        assert_eq!(
            extract_first_url("Read https://example.com/news/café, please.".into()),
            Some("https://example.com/news/café".into())
        );
        assert_eq!(
            extract_first_url("Open https://[::1]:8080/health!".into()),
            Some("https://[::1]:8080/health".into())
        );

        // Shorthand numeric/hex, version tokens, and unlisted schemes still route to search
        assert_eq!(
            normalize_url_or_search("12345".into(), SEARCH.into(), b.clone()),
            Some("https://duckduckgo.com/?q=12345".into())
        );
        assert_eq!(
            normalize_url_or_search("0x7f000001".into(), SEARCH.into(), b.clone()),
            Some("https://duckduckgo.com/?q=0x7f000001".into())
        );
        assert_eq!(
            normalize_url_or_search("v1.2".into(), SEARCH.into(), b.clone()),
            Some("https://duckduckgo.com/?q=v1.2".into())
        );
        assert_eq!(
            normalize_url_or_search("foo://example.com".into(), SEARCH.into(), b),
            Some("https://duckduckgo.com/?q=foo%3A%2F%2Fexample.com".into())
        );
    }
}
