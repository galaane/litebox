use std::sync::OnceLock;

use feed_rs::model::{Entry, Link};
use regex::Regex;
use scraper::{ElementRef, Html, Node, Selector};
use url::Url;

use crate::error::LiteBoxCoreError;
use crate::readability::resolve_http_url;
use crate::utils::parse_http_url;

#[derive(Debug, Clone, uniffi::Record)]
pub struct FeedArticleItem {
    pub title: String,
    pub description: Option<String>,
    pub url: String,
    pub image_url: Option<String>,
    pub published_at_ms: i64,
}

/// Parses an RSS 1.0/2.0, Atom, or JSON Feed byte payload into normalized [`FeedArticleItem`]s.
///
/// Validates `source_url` as HTTP(S) and resolves relative entry/image links against it.
#[uniffi::export]
pub fn parse_syndication_feed(
    feed_bytes: Vec<u8>,
    source_url: String,
    now_ms: i64,
) -> Result<Vec<FeedArticleItem>, LiteBoxCoreError> {
    let base_url = parse_http_url(&source_url, "URL")?;
    if feed_bytes.is_empty() {
        return Err(LiteBoxCoreError::ParseError {
            reason: "feed payload is empty".to_string(),
        });
    }

    let feed = feed_rs::parser::Builder::new()
        .base_uri(Some(base_url.as_str()))
        .build()
        .parse(feed_bytes.as_slice())
        .map_err(|e| LiteBoxCoreError::ParseError {
            reason: format!("failed to parse syndication feed: {e}"),
        })?;

    let mut items = Vec::with_capacity(feed.entries.len());
    for entry in &feed.entries {
        if let Some(item) = convert_feed_entry(entry, &base_url, now_ms) {
            items.push(item);
        }
    }
    Ok(items)
}

/// Extracts web monitor entries from `html` using `css_selector` (defaulting to `"*"`).
///
/// Validates `page_url` as HTTP(S) and resolves entry and image URLs strictly to HTTP(S).
#[uniffi::export]
pub fn extract_monitor_entries(
    html: String,
    page_url: String,
    css_selector: Option<String>,
    now_ms: i64,
) -> Result<Vec<FeedArticleItem>, LiteBoxCoreError> {
    let base_url = parse_http_url(&page_url, "URL")?;
    let custom_selector_str = css_selector
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty() && *s != "*");
    let parsed_selector;
    let selector = match custom_selector_str {
        Some(selector_str) => {
            parsed_selector =
                Selector::parse(selector_str).map_err(|e| LiteBoxCoreError::ParseError {
                    reason: format!("invalid CSS selector '{selector_str}': {e:?}"),
                })?;
            &parsed_selector
        }
        None => wildcard_selector(),
    };

    let doc = Html::parse_document(&html);
    let mut items = Vec::new();
    for el in doc.select(selector) {
        let Some(text) = extract_visible_text(el) else {
            continue;
        };
        let url = resolve_monitor_entry_url(el, &base_url);
        let image_url = resolve_monitor_image_url(el, &base_url);
        items.push(FeedArticleItem {
            title: text.clone(),
            description: Some(text),
            url,
            image_url,
            published_at_ms: now_ms,
        });
    }
    Ok(items)
}

fn deduplicate_title_indices_slice(
    candidate_titles: &[String],
    existing_titles: Vec<String>,
) -> Vec<u32> {
    let mut seen_titles: Vec<Vec<char>> = existing_titles
        .into_iter()
        .map(|t| t.trim().chars().collect::<Vec<char>>())
        .filter(|chars| !chars.is_empty())
        .collect();

    let mut kept_indices = Vec::with_capacity(candidate_titles.len());
    let mut prev_buf = Vec::new();
    let mut curr_buf = Vec::new();
    let mut cand_chars = Vec::new();

    for (idx, title) in candidate_titles.iter().enumerate() {
        cand_chars.clear();
        cand_chars.extend(title.trim().chars());
        let is_dup = !cand_chars.is_empty()
            && seen_titles.iter().any(|target| {
                bounded_levenshtein_match_with_buf(
                    target,
                    &cand_chars,
                    &mut prev_buf,
                    &mut curr_buf,
                )
            });
        if !is_dup {
            if let Ok(idx_u32) = u32::try_from(idx) {
                kept_indices.push(idx_u32);
            }
            if !cand_chars.is_empty() {
                seen_titles.push(std::mem::take(&mut cand_chars));
            }
        }
    }
    kept_indices
}

/// Returns indices of `candidate_titles` not matching any `existing_titles` or earlier accepted
/// titles within Levenshtein distance `min(floor(len * 0.5), 20)`.
#[uniffi::export]
pub fn deduplicate_title_indices(
    candidate_titles: Vec<String>,
    existing_titles: Vec<String>,
) -> Vec<u32> {
    deduplicate_title_indices_slice(&candidate_titles, existing_titles)
}

/// Filters `candidates` by excluding titles within Levenshtein distance `min(floor(len * 0.5), 20)`
/// of `existing_titles` or previously accepted candidates in the same batch.
#[uniffi::export]
pub fn deduplicate_entries(
    candidates: Vec<FeedArticleItem>,
    existing_titles: Vec<String>,
) -> Vec<FeedArticleItem> {
    let mut seen_titles: Vec<Vec<char>> = existing_titles
        .into_iter()
        .map(|t| t.trim().chars().collect::<Vec<char>>())
        .filter(|chars| !chars.is_empty())
        .collect();

    let mut kept = Vec::with_capacity(candidates.len());
    let mut prev_buf = Vec::new();
    let mut curr_buf = Vec::new();
    let mut cand_chars = Vec::new();

    for item in candidates {
        cand_chars.clear();
        cand_chars.extend(item.title.trim().chars());
        let is_dup = !cand_chars.is_empty()
            && seen_titles.iter().any(|target| {
                bounded_levenshtein_match_with_buf(
                    target,
                    &cand_chars,
                    &mut prev_buf,
                    &mut curr_buf,
                )
            });
        if !is_dup {
            if !cand_chars.is_empty() {
                seen_titles.push(std::mem::take(&mut cand_chars));
            }
            kept.push(item);
        }
    }
    kept
}

fn convert_feed_entry(entry: &Entry, base_url: &Url, now_ms: i64) -> Option<FeedArticleItem> {
    let raw_summary = entry
        .summary
        .as_ref()
        .map(|t| t.content.as_str())
        .filter(|s| !s.trim().is_empty());
    let raw_content = entry
        .content
        .as_ref()
        .and_then(|c| c.body.as_deref())
        .filter(|s| !s.trim().is_empty());

    let description = raw_summary
        .and_then(html_fragment_to_text)
        .or_else(|| raw_content.and_then(html_fragment_to_text));
    let title = match entry
        .title
        .as_ref()
        .and_then(|t| html_fragment_to_text(&t.content))
    {
        Some(t) => t,
        None if description.is_some() => "(Untitled)".to_string(),
        None => return None,
    };

    let url = resolve_entry_link(&entry.links, base_url);
    let image_url = resolve_entry_image(entry, base_url, raw_summary, raw_content);
    let published_at_ms = entry
        .published
        .as_ref()
        .or(entry.updated.as_ref())
        .map(|dt| dt.timestamp().as_millisecond())
        .unwrap_or(now_ms);

    Some(FeedArticleItem {
        title,
        description,
        url,
        image_url,
        published_at_ms,
    })
}

fn resolve_entry_link(links: &[Link], base_url: &Url) -> String {
    let is_primary_rel = |link: &Link| {
        link.rel
            .as_deref()
            .is_none_or(|rel| rel.eq_ignore_ascii_case("alternate"))
    };

    links
        .iter()
        .filter(|link| is_primary_rel(link))
        .find_map(|link| resolve_http_url(base_url, &link.href))
        .or_else(|| {
            links
                .iter()
                .find_map(|link| resolve_http_url(base_url, &link.href))
        })
        .unwrap_or_else(|| base_url.as_str().to_string())
}

fn resolve_entry_image(
    entry: &Entry,
    base_url: &Url,
    raw_summary: Option<&str>,
    raw_content: Option<&str>,
) -> Option<String> {
    for media_obj in &entry.media {
        for thumb in &media_obj.thumbnails {
            if let Some(url) = resolve_http_url(base_url, &thumb.image.uri) {
                return Some(url);
            }
        }
        for content in &media_obj.content {
            let is_image = content
                .content_type
                .as_ref()
                .is_some_and(|ct| starts_with_image_mime(ct.as_str()));
            if is_image {
                if let Some(raw_url) = content.url.as_ref() {
                    if let Some(url) = resolve_http_url(base_url, raw_url.as_str()) {
                        return Some(url);
                    }
                }
            }
        }
    }

    for link in &entry.links {
        let is_image_type = link
            .media_type
            .as_deref()
            .is_some_and(starts_with_image_mime);
        if is_image_type {
            if let Some(url) = resolve_http_url(base_url, &link.href) {
                return Some(url);
            }
        }
    }

    raw_summary
        .and_then(|html| extract_first_html_image(html, base_url))
        .or_else(|| raw_content.and_then(|html| extract_first_html_image(html, base_url)))
}

fn extract_first_html_image(html: &str, base_url: &Url) -> Option<String> {
    let fragment = Html::parse_fragment(html);
    for img in fragment.select(img_selector()) {
        for attr in ["src", "data-src", "data-original", "data-lazy-src"] {
            if let Some(raw) = img.attr(attr) {
                if let Some(resolved) = resolve_http_url(base_url, raw) {
                    return Some(resolved);
                }
            }
        }
    }
    None
}

fn resolve_monitor_entry_url(el: ElementRef<'_>, base_url: &Url) -> String {
    if let Some(resolved) = el
        .attr("href")
        .and_then(|raw| resolve_http_url(base_url, raw))
    {
        return resolved;
    }

    if let Some(resolved) = el
        .select(anchor_href_selector())
        .filter_map(|a| a.attr("href"))
        .find_map(|raw| resolve_http_url(base_url, raw))
    {
        return resolved;
    }

    if let Some(resolved) = el
        .ancestors()
        .filter_map(ElementRef::wrap)
        .filter(|anc| anc.value().name().eq_ignore_ascii_case("a"))
        .filter_map(|a| a.attr("href"))
        .find_map(|raw| resolve_http_url(base_url, raw))
    {
        return resolved;
    }

    base_url.as_str().to_string()
}

fn resolve_monitor_image_url(el: ElementRef<'_>, base_url: &Url) -> Option<String> {
    const IMAGE_ATTRS: [&str; 4] = ["src", "data-src", "data-original", "data-lazy-src"];

    for attr in IMAGE_ATTRS {
        if let Some(raw) = el.attr(attr) {
            if let Some(resolved) = resolve_http_url(base_url, raw) {
                return Some(resolved);
            }
        }
    }

    for img in el.select(img_selector()) {
        for attr in IMAGE_ATTRS {
            if let Some(raw) = img.attr(attr) {
                if let Some(resolved) = resolve_http_url(base_url, raw) {
                    return Some(resolved);
                }
            }
        }
    }

    if let Some(style) = el.attr("style") {
        for caps in css_url_regex().captures_iter(style) {
            if let Some(raw) = caps.get(1) {
                if let Some(resolved) = resolve_http_url(base_url, raw.as_str()) {
                    return Some(resolved);
                }
            }
        }
    }

    None
}

fn starts_with_image_mime(mime: &str) -> bool {
    mime.trim()
        .get(..6)
        .is_some_and(|prefix| prefix.eq_ignore_ascii_case("image/"))
}

fn is_ignored_html_tag(tag: &str, skip_noscript: bool) -> bool {
    tag.eq_ignore_ascii_case("script")
        || tag.eq_ignore_ascii_case("style")
        || (skip_noscript && tag.eq_ignore_ascii_case("noscript"))
}

fn is_block_html_tag(tag: &str) -> bool {
    const BLOCK_TAGS: [&str; 17] = [
        "p",
        "div",
        "br",
        "li",
        "tr",
        "td",
        "th",
        "h1",
        "h2",
        "h3",
        "h4",
        "h5",
        "h6",
        "blockquote",
        "section",
        "article",
        "hr",
    ];
    BLOCK_TAGS.iter().any(|&b| tag.eq_ignore_ascii_case(b))
}

fn collect_block_aware_text(root: ElementRef<'_>, skip_noscript: bool) -> Option<String> {
    enum Step<T> {
        Visit(T),
        Space,
    }

    let mut out = String::new();
    let mut stack = vec![Step::Visit(*root)];

    while let Some(step) = stack.pop() {
        match step {
            Step::Space => {
                if !out.is_empty() && !out.ends_with(' ') {
                    out.push(' ');
                }
            }
            Step::Visit(node) => match node.value() {
                Node::Text(text) => out.push_str(text.as_ref()),
                Node::Element(elem) => {
                    let tag = elem.name();
                    if is_ignored_html_tag(tag, skip_noscript) {
                        continue;
                    }
                    let is_block = is_block_html_tag(tag);
                    if is_block && !out.is_empty() && !out.ends_with(' ') {
                        out.push(' ');
                    }
                    if is_block {
                        stack.push(Step::Space);
                    }
                    for child in node.children().rev() {
                        stack.push(Step::Visit(child));
                    }
                }
                _ => {}
            },
        }
    }

    normalize_non_empty(&out)
}

fn extract_visible_text(el: ElementRef<'_>) -> Option<String> {
    collect_block_aware_text(el, true)
}

fn html_fragment_to_text(raw: &str) -> Option<String> {
    let fragment = Html::parse_fragment(raw);
    collect_block_aware_text(fragment.root_element(), false)
}

fn normalize_non_empty(raw: &str) -> Option<String> {
    let mut out = String::with_capacity(raw.len());
    for word in raw.split_whitespace() {
        if !out.is_empty() {
            out.push(' ');
        }
        out.push_str(word);
    }
    if out.is_empty() {
        None
    } else {
        Some(out)
    }
}

// 2-row DP Levenshtein over Unicode scalars with max_dist = min(floor(len * 0.5), 20).
fn bounded_levenshtein_match_with_buf(
    target: &[char],
    cand: &[char],
    prev: &mut Vec<usize>,
    curr: &mut Vec<usize>,
) -> bool {
    let max_dist = (target.len() / 2).min(20);
    if target.len().abs_diff(cand.len()) > max_dist {
        return false;
    }
    if target.is_empty() {
        return cand.is_empty();
    }
    if cand.is_empty() {
        return target.len() <= max_dist;
    }

    prev.clear();
    prev.extend(0..=cand.len());
    curr.resize(cand.len() + 1, 0);

    for (i, &tc) in target.iter().enumerate() {
        let mut row_min = i + 1;
        if let Some(first) = curr.first_mut() {
            *first = i + 1;
        }
        for (j, &cc) in cand.iter().enumerate() {
            let cost = usize::from(tc != cc);
            let del = prev.get(j + 1).copied().unwrap_or(usize::MAX);
            let ins = curr.get(j).copied().unwrap_or(usize::MAX);
            let sub = prev.get(j).copied().unwrap_or(usize::MAX);
            let val = del
                .saturating_add(1)
                .min(ins.saturating_add(1))
                .min(sub.saturating_add(cost));
            if let Some(slot) = curr.get_mut(j + 1) {
                *slot = val;
            }
            row_min = row_min.min(val);
        }
        if row_min > max_dist {
            return false;
        }
        std::mem::swap(prev, curr);
    }

    prev.last().copied().is_some_and(|dist| dist <= max_dist)
}

fn wildcard_selector() -> &'static Selector {
    static SEL: OnceLock<Selector> = OnceLock::new();
    SEL.get_or_init(|| Selector::parse("*").expect("valid * selector"))
}

fn css_url_regex() -> &'static Regex {
    static REGEX: OnceLock<Regex> = OnceLock::new();
    REGEX.get_or_init(|| {
        Regex::new(r#"(?i)url\(\s*['"]?([^'")\s]+)['"]?\s*\)"#).expect("valid css url regex")
    })
}

fn img_selector() -> &'static Selector {
    static SEL: OnceLock<Selector> = OnceLock::new();
    SEL.get_or_init(|| Selector::parse("img").expect("valid img selector"))
}

fn anchor_href_selector() -> &'static Selector {
    static SEL: OnceLock<Selector> = OnceLock::new();
    SEL.get_or_init(|| Selector::parse("a[href]").expect("valid a[href] selector"))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn make_item(title: &str) -> FeedArticleItem {
        FeedArticleItem {
            title: title.to_string(),
            description: Some(title.to_string()),
            url: "https://example.com/item".to_string(),
            image_url: None,
            published_at_ms: 1_700_000_000_000,
        }
    }

    #[test]
    fn parse_syndication_feed_rss2_atom_and_json_extracts_timestamps_links_text_and_images() {
        let rss = br#"<?xml version="1.0" encoding="UTF-8"?>
        <rss version="2.0" xmlns:media="http://search.yahoo.com/mrss/">
          <channel>
            <title>Feed</title>
            <item>
              <title><![CDATA[<b>Breaking</b> &amp; <i>News</i>]]></title>
              <link>/articles/1</link>
              <description><![CDATA[<p>Summary &amp; details</p><img src="/fallback.png"/>]]></description>
              <media:thumbnail url="https://cdn.example.com/thumb.jpg"/>
              <pubDate>Mon, 07 Dec 2026 10:00:00 +0000</pubDate>
            </item>
            <item>
              <title>No Date Item</title>
              <link>https://example.com/articles/2</link>
              <description><![CDATA[<img src="/img2.png"/><p>Plain body</p>]]></description>
            </item>
          </channel>
        </rss>"#;

        let items = parse_syndication_feed(rss.to_vec(), "https://example.com/rss.xml".into(), 999)
            .expect("valid rss");
        assert_eq!(items.len(), 2);
        assert_eq!(items[0].title, "Breaking & News");
        assert_eq!(items[0].url, "https://example.com/articles/1");
        assert_eq!(items[0].description.as_deref(), Some("Summary & details"));
        assert_eq!(
            items[0].image_url.as_deref(),
            Some("https://cdn.example.com/thumb.jpg")
        );
        assert_ne!(items[0].published_at_ms, 999);

        assert_eq!(items[1].title, "No Date Item");
        assert_eq!(items[1].published_at_ms, 999);
        assert_eq!(
            items[1].image_url.as_deref(),
            Some("https://example.com/img2.png")
        );

        let atom = br#"<?xml version="1.0" encoding="UTF-8"?>
        <feed xmlns="http://www.w3.org/2005/Atom">
          <title>Atom Feed</title>
          <entry>
            <id>urn:uuid:1</id>
            <title>Atom Entry</title>
            <link rel="alternate" href="/atom/1"/>
            <updated>2026-12-07T10:00:00Z</updated>
            <summary>Atom summary</summary>
          </entry>
        </feed>"#;
        let atom_items =
            parse_syndication_feed(atom.to_vec(), "https://example.com/atom.xml".into(), 500)
                .expect("valid atom");
        assert_eq!(atom_items.len(), 1);
        assert_eq!(atom_items[0].url, "https://example.com/atom/1");
        assert_eq!(atom_items[0].description.as_deref(), Some("Atom summary"));
    }

    #[test]
    fn parse_syndication_feed_json_feed_and_media_content_enclosures_work_safely() {
        let json_feed = br#"{
            "version": "https://jsonfeed.org/version/1.1",
            "title": "JSON News",
            "items": [
                {
                    "id": "1",
                    "url": "/posts/json-1",
                    "title": "JSON Feed Story",
                    "summary": "<p>Short <b>JSON</b> summary</p>",
                    "date_published": "2026-12-07T10:00:00Z",
                    "attachments": [
                        {
                            "url": "/hero-json.webp",
                            "mime_type": "image/webp"
                        }
                    ]
                },
                {
                    "id": "2",
                    "url": "javascript:alert(1)",
                    "summary": "Body without explicit title"
                },
                {
                    "id": "3",
                    "title": "   ",
                    "summary": "   "
                }
            ]
        }"#;

        let json_items = parse_syndication_feed(
            json_feed.to_vec(),
            "https://example.com/feed.json".into(),
            777,
        )
        .expect("valid json feed");
        assert_eq!(json_items.len(), 2);
        assert_eq!(json_items[0].title, "JSON Feed Story");
        assert_eq!(json_items[0].url, "https://example.com/posts/json-1");
        assert_eq!(
            json_items[0].description.as_deref(),
            Some("Short JSON summary")
        );
        assert_eq!(
            json_items[0].image_url.as_deref(),
            Some("https://example.com/hero-json.webp")
        );
        assert_ne!(json_items[0].published_at_ms, 777);

        // Blank title with valid description uses "(Untitled)" and rejects javascript: link
        assert_eq!(json_items[1].title, "(Untitled)");
        assert_eq!(json_items[1].url, "https://example.com/feed.json");
        assert_eq!(
            json_items[1].description.as_deref(),
            Some("Body without explicit title")
        );

        let rss_media = br#"<?xml version="1.0" encoding="UTF-8"?>
        <rss version="2.0" xmlns:media="http://search.yahoo.com/mrss/">
          <channel>
            <title>Media Feed</title>
            <item>
              <title>Media Content Item</title>
              <link>https://example.com/media/1</link>
              <media:content url="https://cdn.example.com/photo.jpg" type="image/jpeg"/>
            </item>
          </channel>
        </rss>"#;
        let media_items =
            parse_syndication_feed(rss_media.to_vec(), "https://example.com/rss.xml".into(), 10)
                .expect("media:content rss");
        assert_eq!(media_items.len(), 1);
        assert_eq!(
            media_items[0].image_url.as_deref(),
            Some("https://cdn.example.com/photo.jpg")
        );
    }

    #[test]
    fn parse_syndication_feed_rejects_empty_invalid_url_and_corrupt_xml() {
        assert!(matches!(
            parse_syndication_feed(Vec::new(), "https://example.com/f.xml".into(), 0),
            Err(LiteBoxCoreError::ParseError { .. })
        ));
        assert!(matches!(
            parse_syndication_feed(b"<rss/>".to_vec(), "mailto:user@example.com".into(), 0),
            Err(LiteBoxCoreError::InvalidUrl { .. })
        ));
        assert!(matches!(
            parse_syndication_feed(
                b"<not valid xml".to_vec(),
                "https://example.com/f.xml".into(),
                0
            ),
            Err(LiteBoxCoreError::ParseError { .. })
        ));
    }

    #[test]
    fn extract_monitor_entries_selector_and_default_wildcard_with_image_and_url_resolution() {
        let html = r#"<html><body>
            <a href="/cards/1" class="card" style="background-image: url('/bg1.jpg')">Headline One</a>
            <div class="card"><img data-src="/thumb2.png"/><a href="https://other.example.com/2">Headline Two</a></div>
            <div class="card" style="background-image: url('javascript:alert(1)')"><span>No Link Headline</span></div>
        </body></html>"#;

        let items = extract_monitor_entries(
            html.into(),
            "https://example.com/news".into(),
            Some(".card".into()),
            1234,
        )
        .expect("selector entries");
        assert_eq!(items.len(), 3);
        assert_eq!(items[0].title, "Headline One");
        assert_eq!(items[0].description.as_deref(), Some("Headline One"));
        assert_eq!(items[0].url, "https://example.com/cards/1");
        assert_eq!(
            items[0].image_url.as_deref(),
            Some("https://example.com/bg1.jpg")
        );
        assert_eq!(items[0].published_at_ms, 1234);

        assert_eq!(items[1].url, "https://other.example.com/2");
        assert_eq!(
            items[1].image_url.as_deref(),
            Some("https://example.com/thumb2.png")
        );

        assert_eq!(items[2].url, "https://example.com/news");
        assert_eq!(items[2].image_url, None);

        let wildcard = extract_monitor_entries(
            "<p>Single item</p>".into(),
            "https://example.com/".into(),
            Some("   ".into()),
            42,
        )
        .expect("wildcard fallback");
        assert!(!wildcard.is_empty());
    }

    #[test]
    fn extract_monitor_entries_resolves_ancestor_anchor_and_skips_script_style() {
        let html = r#"<html><head><style>.x{color:red}</style><script>var a=1;</script></head>
            <body>
                <a href="/wrapped/post"><span class="headline">Wrapped Headline</span></a>
            </body></html>"#;
        let ancestor_items = extract_monitor_entries(
            html.into(),
            "https://example.com/".into(),
            Some(".headline".into()),
            55,
        )
        .expect("ancestor anchor");
        assert_eq!(ancestor_items.len(), 1);
        assert_eq!(ancestor_items[0].url, "https://example.com/wrapped/post");

        let wildcard =
            extract_monitor_entries(html.into(), "https://example.com/".into(), None, 55)
                .expect("wildcard skips script/style");
        assert!(!wildcard.iter().any(|i| i.title.contains("var a=1")));
        assert!(!wildcard.iter().any(|i| i.title.contains("color:red")));
    }

    #[test]
    fn extract_monitor_entries_rejects_invalid_selector_and_invalid_url() {
        assert!(matches!(
            extract_monitor_entries("<p>a</p>".into(), "ftp://example.com".into(), None, 0),
            Err(LiteBoxCoreError::InvalidUrl { .. })
        ));
        assert!(matches!(
            extract_monitor_entries(
                "<p>a</p>".into(),
                "https://example.com".into(),
                Some("[[[invalid".into()),
                0
            ),
            Err(LiteBoxCoreError::ParseError { .. })
        ));
    }

    #[test]
    fn deduplicate_entries_levenshtein_threshold_unicode_cap_20_and_intra_batch() {
        // target length 10 -> max_dist = min(floor(10*0.5), 20) = 5
        // target length 50 -> max_dist = min(floor(50*0.5), 20) = 20 (cap)
        let target_50 = "A".repeat(50);
        let dist_20 = format!("{}{}", "B".repeat(20), "A".repeat(30));
        let dist_21 = format!("{}{}", "B".repeat(21), "A".repeat(29));
        let emoji_target = "Berita 🚀 Hari Ini";
        let emoji_similar = "Berita 🚀 Hari Ini!";

        let candidates = vec![
            make_item(&dist_20),
            make_item(&dist_21),
            make_item(emoji_similar),
            make_item("Unique Breaking Update"),
            make_item("Unique Breaking Updates"),
        ];
        let existing = vec![target_50, emoji_target.to_string()];

        let kept = deduplicate_entries(candidates, existing);
        let kept_titles: Vec<&str> = kept.iter().map(|i| i.title.as_str()).collect();
        assert_eq!(
            kept_titles,
            vec![dist_21.as_str(), "Unique Breaking Update"]
        );
    }

    #[test]
    fn deduplicate_entries_respects_exact_half_length_boundary() {
        // target length 10 -> max_dist = 5
        let existing = vec!["abcdefghij".to_string()];
        let candidates = vec![
            make_item("abcdeXXXXX"), // dist 5 -> filtered
            make_item("abcdXXXXXX"), // dist 6 -> kept
        ];
        let kept = deduplicate_entries(candidates, existing);
        let titles: Vec<&str> = kept.iter().map(|i| i.title.as_str()).collect();
        assert_eq!(titles, vec!["abcdXXXXXX"]);
    }

    #[test]
    fn parse_syndication_feed_falls_back_to_content_when_summary_is_markup_only() {
        let atom = br#"<?xml version="1.0" encoding="UTF-8"?>
        <feed xmlns="http://www.w3.org/2005/Atom">
          <title>Image Summary Feed</title>
          <entry>
            <id>urn:uuid:titled</id>
            <title>Titled Story</title>
            <link rel="alternate" href="/posts/1"/>
            <summary type="html">&lt;img src="/hero.jpg"/&gt;</summary>
            <content type="html">&lt;p&gt;Body text&lt;/p&gt;</content>
          </entry>
          <entry>
            <id>urn:uuid:untitled</id>
            <link rel="alternate" href="/posts/2"/>
            <summary type="html">&lt;img src="/hero.jpg"/&gt;</summary>
            <content type="html">&lt;p&gt;Body text&lt;/p&gt;</content>
          </entry>
        </feed>"#;

        let items =
            parse_syndication_feed(atom.to_vec(), "https://example.com/atom.xml".into(), 100)
                .expect("valid atom feed");
        assert_eq!(items.len(), 2);
        assert_eq!(items[0].title, "Titled Story");
        assert_eq!(items[0].description.as_deref(), Some("Body text"));
        assert_eq!(
            items[0].image_url.as_deref(),
            Some("https://example.com/hero.jpg")
        );

        assert_eq!(items[1].title, "(Untitled)");
        assert_eq!(items[1].description.as_deref(), Some("Body text"));
        assert_eq!(
            items[1].image_url.as_deref(),
            Some("https://example.com/hero.jpg")
        );
    }

    #[test]
    fn extract_monitor_entries_preserves_inline_text_joins_and_block_spacing() {
        let html = r#"<html><body>
            <div class="price"><span>$10</span><span>.99</span></div>
            <div class="multi"><p>First</p><p>Second</p><noscript>Hidden</noscript></div>
        </body></html>"#;

        let price_items = extract_monitor_entries(
            html.into(),
            "https://example.com/shop".into(),
            Some(".price".into()),
            42,
        )
        .expect("price items");
        assert_eq!(price_items.len(), 1);
        assert_eq!(price_items[0].title, "$10.99");

        let multi_items = extract_monitor_entries(
            html.into(),
            "https://example.com/shop".into(),
            Some(".multi".into()),
            42,
        )
        .expect("multi items");
        assert_eq!(multi_items.len(), 1);
        assert_eq!(multi_items[0].title, "First Second");
    }

    #[test]
    fn deduplicate_title_indices_matches_deduplicate_entries_and_preserves_blanks() {
        let candidates = vec![
            make_item("Breaking News Today"),
            make_item("   "),
            make_item("Breaking News Today!"),
            make_item("Completely Unique Story"),
            make_item("Completely Unique Stories"),
        ];
        let existing = vec!["Breaking News Today".to_string()];

        let expected = deduplicate_entries(candidates.clone(), existing.clone());
        let indices = deduplicate_title_indices(
            candidates.iter().map(|c| c.title.clone()).collect(),
            existing,
        );
        let projected: Vec<FeedArticleItem> = indices
            .into_iter()
            .filter_map(|idx| candidates.get(idx as usize).cloned())
            .collect();
        assert_eq!(
            projected.iter().map(|i| &i.title).collect::<Vec<_>>(),
            expected.iter().map(|i| &i.title).collect::<Vec<_>>()
        );
        assert_eq!(
            projected
                .iter()
                .map(|i| i.title.as_str())
                .collect::<Vec<_>>(),
            vec!["   ", "Completely Unique Story"]
        );
    }
}
