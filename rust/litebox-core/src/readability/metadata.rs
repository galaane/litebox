use std::sync::OnceLock;

use scraper::{ElementRef, Html, Selector};
use serde_json::Value;
use url::Url;

use crate::error::LiteBoxCoreError;
use crate::utils::parse_icon_size_ref;

use super::dom::resolve_http_url;
use super::{PageMetadata, WebManifestResult};

fn sel_link() -> Option<&'static Selector> {
    static SEL: OnceLock<Option<Selector>> = OnceLock::new();
    SEL.get_or_init(|| Selector::parse("link").ok()).as_ref()
}

fn sel_meta() -> Option<&'static Selector> {
    static SEL: OnceLock<Option<Selector>> = OnceLock::new();
    SEL.get_or_init(|| Selector::parse("meta").ok()).as_ref()
}

fn sel_h1() -> Option<&'static Selector> {
    static SEL: OnceLock<Option<Selector>> = OnceLock::new();
    SEL.get_or_init(|| Selector::parse("h1").ok()).as_ref()
}

fn sel_h1_h2() -> Option<&'static Selector> {
    static SEL: OnceLock<Option<Selector>> = OnceLock::new();
    SEL.get_or_init(|| Selector::parse("h1, h2").ok()).as_ref()
}

fn sel_title() -> Option<&'static Selector> {
    static SEL: OnceLock<Option<Selector>> = OnceLock::new();
    SEL.get_or_init(|| Selector::parse("title").ok()).as_ref()
}

fn sel_id_title() -> Option<&'static Selector> {
    static SEL: OnceLock<Option<Selector>> = OnceLock::new();
    SEL.get_or_init(|| Selector::parse("#title").ok()).as_ref()
}

const TITLE_SEPARATORS: [&str; 5] = [" | ", " - ", " / ", " > ", " » "];

fn find_first_and_last_title_separator(title: &str) -> (Option<usize>, Option<usize>, bool) {
    let mut first_end: Option<usize> = None;
    let mut last_start: Option<usize> = None;
    let mut hierarchical = false;
    let mut pos = 0usize;

    while pos < title.len() {
        let Some(slice) = title.get(pos..) else {
            break;
        };
        if let Some((idx, sep)) = TITLE_SEPARATORS
            .iter()
            .filter_map(|&sep| slice.find(sep).map(|offset| (offset, sep)))
            .min_by_key(|&(offset, _)| offset)
        {
            let match_start = pos + idx;
            let match_end = match_start + sep.len();
            if first_end.is_none() {
                first_end = Some(match_end);
            }
            last_start = Some(match_start);
            if matches!(sep, " / " | " > " | " » ") {
                hierarchical = true;
            }
            pos = match_end;
        } else {
            break;
        }
    }
    (first_end, last_start, hierarchical)
}

#[derive(Default)]
pub(super) struct MetaFields {
    name_title: Option<String>,
    prop_og_title: Option<String>,
    name_twitter_title: Option<String>,
    name_description: Option<String>,
    prop_og_description: Option<String>,
    name_twitter_description: Option<String>,
    prop_og_site_name: Option<String>,
    name_application_name: Option<String>,
    name_theme_color: Option<String>,
    itemprop_date_created: Option<String>,
    prop_article_published_time: Option<String>,
    prop_og_image: Option<String>,
    name_twitter_image: Option<String>,
    prop_twitter_image: Option<String>,
    name_author: Option<String>,
    prop_author: Option<String>,
}

fn fill_meta_slot(slot: &mut Option<String>, content: &str) {
    if slot.is_none() {
        *slot = Some(content.to_string());
    }
}

pub(super) fn collect_meta_fields(doc: &Html) -> MetaFields {
    let mut fields = MetaFields::default();
    let Some(sel) = sel_meta() else {
        return fields;
    };
    for el in doc.select(sel) {
        let Some(content) = el
            .value()
            .attr("content")
            .map(str::trim)
            .filter(|s| !s.is_empty())
        else {
            continue;
        };
        if let Some(name) = el.value().attr("name").map(str::trim) {
            if name.eq_ignore_ascii_case("title") {
                fill_meta_slot(&mut fields.name_title, content);
            } else if name.eq_ignore_ascii_case("twitter:title") {
                fill_meta_slot(&mut fields.name_twitter_title, content);
            } else if name.eq_ignore_ascii_case("description") {
                fill_meta_slot(&mut fields.name_description, content);
            } else if name.eq_ignore_ascii_case("twitter:description") {
                fill_meta_slot(&mut fields.name_twitter_description, content);
            } else if name.eq_ignore_ascii_case("application-name") {
                fill_meta_slot(&mut fields.name_application_name, content);
            } else if name.eq_ignore_ascii_case("theme-color") {
                fill_meta_slot(&mut fields.name_theme_color, content);
            } else if name.eq_ignore_ascii_case("twitter:image") {
                fill_meta_slot(&mut fields.name_twitter_image, content);
            } else if name.eq_ignore_ascii_case("author") {
                fill_meta_slot(&mut fields.name_author, content);
            }
        }
        if let Some(prop) = el.value().attr("property").map(str::trim) {
            if prop.eq_ignore_ascii_case("og:title") {
                fill_meta_slot(&mut fields.prop_og_title, content);
            } else if prop.eq_ignore_ascii_case("og:description") {
                fill_meta_slot(&mut fields.prop_og_description, content);
            } else if prop.eq_ignore_ascii_case("og:site_name") {
                fill_meta_slot(&mut fields.prop_og_site_name, content);
            } else if prop.eq_ignore_ascii_case("article:published_time") {
                fill_meta_slot(&mut fields.prop_article_published_time, content);
            } else if prop.eq_ignore_ascii_case("og:image") {
                fill_meta_slot(&mut fields.prop_og_image, content);
            } else if prop.eq_ignore_ascii_case("twitter:image") {
                fill_meta_slot(&mut fields.prop_twitter_image, content);
            } else if prop.eq_ignore_ascii_case("author") {
                fill_meta_slot(&mut fields.prop_author, content);
            }
        }
        if let Some(itemprop) = el.value().attr("itemprop").map(str::trim) {
            if itemprop.eq_ignore_ascii_case("dateCreated") {
                fill_meta_slot(&mut fields.itemprop_date_created, content);
            }
        }
    }
    fields
}

fn resolve_http_url_opt(base: Option<&Url>, raw: &str) -> Option<String> {
    if let Some(base_url) = base {
        return resolve_http_url(base_url, raw);
    }
    crate::utils::parse_http_url_opt(raw).map(Into::into)
}

fn rel_has_token(rel: Option<&str>, token: &str) -> bool {
    rel.is_some_and(|val| {
        val.split_whitespace()
            .any(|part| part.eq_ignore_ascii_case(token))
    })
}

fn collapse_element_text(el: ElementRef<'_>) -> String {
    let mut out = String::new();
    let mut pending_space = false;
    let mut seen_chunk = false;
    for chunk in el.text() {
        if seen_chunk && !out.is_empty() {
            pending_space = true;
        }
        seen_chunk = true;
        for ch in chunk.chars() {
            if ch.is_whitespace() {
                if !out.is_empty() {
                    pending_space = true;
                }
            } else {
                if pending_space {
                    out.push(' ');
                    pending_space = false;
                }
                out.push(ch);
            }
        }
    }
    out
}

fn first_selector_text(doc: &Html, selector: Option<&Selector>) -> Option<String> {
    let sel = selector?;
    for el in doc.select(sel) {
        let collapsed = collapse_element_text(el);
        if !collapsed.is_empty() {
            return Some(collapsed);
        }
    }
    None
}

fn push_unique(vec: &mut Vec<String>, item: String) {
    if !vec.iter().any(|existing| existing == &item) {
        vec.push(item);
    }
}

fn trim_trailing_pipe_site_suffix(title: &str) -> String {
    let mut char_len = 0usize;
    let mut last_pipe_idx: Option<(usize, usize)> = None;
    for (byte_idx, c) in title.char_indices() {
        if c == '|' {
            last_pipe_idx = Some((char_len, byte_idx));
        }
        char_len += 1;
    }
    if let Some((pipe_char_idx, pipe_byte_idx)) = last_pipe_idx {
        if pipe_char_idx > char_len / 2 {
            let trimmed = title[..pipe_byte_idx].trim();
            if !trimmed.is_empty() {
                return trimmed.to_string();
            }
        }
    }
    title.to_string()
}

fn favicon_rel_priority(rel: Option<&str>) -> u8 {
    if rel_has_token(rel, "apple-touch-icon") {
        3
    } else if rel_has_token(rel, "apple-touch-icon-precomposed") {
        2
    } else if rel_has_token(rel, "icon") {
        1
    } else {
        0
    }
}

fn fallback_favicon_url(base_url: Option<&Url>) -> Option<String> {
    base_url
        .filter(|u| crate::utils::is_http_url(u))
        .and_then(|u| u.join("/favicon.ico").ok())
        .map(Into::into)
}

pub(super) fn extract_page_metadata_from_doc(
    doc: &Html,
    parsed_base: Option<&Url>,
    meta: &MetaFields,
) -> PageMetadata {
    let mut canonical_url = None;
    let mut rss_feed_urls = Vec::new();
    let mut atom_feed_urls = Vec::new();
    let mut manifest_url = None;
    let mut best_favicon: Option<(u32, u8, String)> = None;

    if let Some(link_sel) = sel_link() {
        for el in doc.select(link_sel) {
            let rel = el.value().attr("rel");
            let Some(raw_href) = el.value().attr("href") else {
                continue;
            };
            if canonical_url.is_none() && rel_has_token(rel, "canonical") {
                canonical_url = resolve_http_url_opt(parsed_base, raw_href);
            }
            if manifest_url.is_none() && rel_has_token(rel, "manifest") {
                manifest_url = resolve_http_url_opt(parsed_base, raw_href);
            }
            if let Some(link_type) = el.value().attr("type") {
                let mime = link_type.split(';').next().unwrap_or("").trim();
                if mime.eq_ignore_ascii_case("application/rss+xml") {
                    if let Some(resolved) = resolve_http_url_opt(parsed_base, raw_href) {
                        push_unique(&mut rss_feed_urls, resolved);
                    }
                } else if mime.eq_ignore_ascii_case("application/atom+xml") {
                    if let Some(resolved) = resolve_http_url_opt(parsed_base, raw_href) {
                        push_unique(&mut atom_feed_urls, resolved);
                    }
                }
            }
            let priority = favicon_rel_priority(rel);
            if priority > 0 {
                if let Some(resolved) = resolve_http_url_opt(parsed_base, raw_href) {
                    let size = parse_icon_size_ref(el.value().attr("sizes"));
                    let rank = (size, priority);
                    if best_favicon
                        .as_ref()
                        .is_none_or(|(best_size, best_prio, _)| rank > (*best_size, *best_prio))
                    {
                        best_favicon = Some((size, priority, resolved));
                    }
                }
            }
        }
    }

    if canonical_url.is_none() {
        canonical_url = parsed_base
            .filter(|u| crate::utils::is_http_url(u))
            .map(|u| u.as_str().to_string());
    }

    let title = first_selector_text(doc, sel_h1())
        .or_else(|| first_selector_text(doc, sel_title()))
        .or_else(|| meta.name_title.clone())
        .or_else(|| meta.prop_og_title.clone())
        .or_else(|| meta.name_twitter_title.clone())
        .map(|t| trim_trailing_pipe_site_suffix(&t));

    let description = meta
        .name_description
        .as_ref()
        .or(meta.prop_og_description.as_ref())
        .or(meta.name_twitter_description.as_ref())
        .cloned();

    let site_name = meta
        .prop_og_site_name
        .as_ref()
        .or(meta.name_application_name.as_ref())
        .cloned();

    let theme_color_hex = meta.name_theme_color.clone();

    let published_at = meta
        .itemprop_date_created
        .as_ref()
        .or(meta.prop_article_published_time.as_ref())
        .cloned();

    let favicon_url = best_favicon
        .map(|(_, _, url)| url)
        .or_else(|| fallback_favicon_url(parsed_base));

    PageMetadata {
        title,
        description,
        site_name,
        theme_color_hex,
        published_at,
        canonical_url,
        favicon_url,
        rss_feed_urls,
        atom_feed_urls,
        manifest_url,
    }
}

pub(super) fn extract_best_favicon_url(doc: &Html, base_url: &Url) -> Option<String> {
    let mut best: Option<(u32, u8, String)> = None;
    if let Some(link_sel) = sel_link() {
        for el in doc.select(link_sel) {
            let priority = favicon_rel_priority(el.value().attr("rel"));
            if priority == 0 {
                continue;
            }
            let Some(raw_href) = el.value().attr("href") else {
                continue;
            };
            let Some(resolved) = resolve_http_url_opt(Some(base_url), raw_href) else {
                continue;
            };
            let size = parse_icon_size_ref(el.value().attr("sizes"));
            let rank = (size, priority);
            if best
                .as_ref()
                .is_none_or(|(best_size, best_prio, _)| rank > (*best_size, *best_prio))
            {
                best = Some((size, priority, resolved));
            }
        }
    }
    best.map(|(_, _, url)| url)
        .or_else(|| fallback_favicon_url(Some(base_url)))
}

pub(super) fn extract_page_metadata_impl(html: &str, base_url: &str) -> PageMetadata {
    let doc = Html::parse_document(html);
    let parsed_base = Url::parse(base_url.trim()).ok();
    let meta = collect_meta_fields(&doc);
    extract_page_metadata_from_doc(&doc, parsed_base.as_ref(), &meta)
}

pub(super) fn extract_article_title(doc: &Html, meta: &MetaFields, base_url: &Url) -> String {
    let orig_title = first_selector_text(doc, sel_title())
        .or_else(|| first_selector_text(doc, sel_id_title()))
        .unwrap_or_default();

    let mut h1s: Vec<String> = Vec::new();
    let mut headings: Vec<String> = Vec::new();
    if let Some(sel) = sel_h1_h2() {
        for el in doc.select(sel) {
            let collapsed = collapse_element_text(el);
            if collapsed.is_empty() {
                continue;
            }
            if el.value().name().eq_ignore_ascii_case("h1") {
                h1s.push(collapsed.clone());
            }
            headings.push(collapsed);
        }
    }

    let mut cur_title = orig_title.clone();
    if !cur_title.is_empty() {
        let (first_end, last_start, hierarchical_separators) =
            find_first_and_last_title_separator(&cur_title);
        if let Some(last_start_idx) = last_start {
            let candidate = cur_title.get(..last_start_idx).unwrap_or("").trim();
            if candidate.split_whitespace().count() >= 3 {
                cur_title = candidate.to_string();
            } else if let Some(first_end_idx) = first_end {
                let after = cur_title.get(first_end_idx..).unwrap_or("").trim();
                if !after.is_empty() {
                    cur_title = after.to_string();
                }
            }
        } else if cur_title.contains(": ") && !headings.iter().any(|h| h == &cur_title) {
            if let Some((_, after_last)) = cur_title.rsplit_once(": ") {
                let trimmed = after_last.trim();
                if trimmed.split_whitespace().count() >= 3 {
                    cur_title = trimmed.to_string();
                } else if let Some((_, after_first)) = cur_title.split_once(": ") {
                    let trimmed_first = after_first.trim();
                    if trimmed_first.split_whitespace().count() >= 3 {
                        cur_title = trimmed_first.to_string();
                    }
                }
            }
        }

        let char_len = cur_title.chars().count();
        if (!(15..=150).contains(&char_len)
            || (!hierarchical_separators
                && cur_title.split_whitespace().count() <= 4
                && orig_title.split_whitespace().count() > 4))
            && h1s.len() == 1
        {
            if let Some(only_h1) = h1s.first() {
                return only_h1.clone();
            }
        }

        if !cur_title.is_empty() {
            return cur_title;
        }
    }

    meta.prop_og_title
        .clone()
        .or_else(|| meta.name_twitter_title.clone())
        .or_else(|| h1s.into_iter().next())
        .or_else(|| base_url.host_str().map(str::to_string))
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| "Untitled".to_string())
}

pub(super) fn extract_banner_image_url(meta: &MetaFields, base_url: &Url) -> Option<String> {
    meta.prop_og_image
        .as_deref()
        .or(meta.name_twitter_image.as_deref())
        .or(meta.prop_twitter_image.as_deref())
        .and_then(|raw| resolve_http_url(base_url, raw))
}

pub(super) fn extract_author_meta(meta: &MetaFields) -> Option<String> {
    meta.name_author
        .as_ref()
        .or(meta.prop_author.as_ref())
        .cloned()
}

fn non_empty_json_str(map: &serde_json::Map<String, Value>, key: &str) -> Option<String> {
    map.get(key)
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string)
}

pub(super) fn parse_web_manifest_impl(
    manifest_json: &str,
    manifest_url: &str,
) -> Result<WebManifestResult, LiteBoxCoreError> {
    let base = crate::utils::parse_http_url(manifest_url, "manifest URL")?;

    let parsed: Value =
        serde_json::from_str(manifest_json).map_err(|e| LiteBoxCoreError::InvalidManifest {
            reason: format!("invalid JSON manifest: {e}"),
        })?;
    let Some(obj) = parsed.as_object() else {
        return Err(LiteBoxCoreError::InvalidManifest {
            reason: "web manifest root must be a JSON object".to_string(),
        });
    };

    let name = non_empty_json_str(obj, "name").or_else(|| non_empty_json_str(obj, "short_name"));
    let theme_color_hex = non_empty_json_str(obj, "theme_color");
    let background_color_hex = non_empty_json_str(obj, "background_color");
    let lang = non_empty_json_str(obj, "lang");
    let display = non_empty_json_str(obj, "display");
    let orientation = non_empty_json_str(obj, "orientation");

    let mut best_icon: Option<(u32, String)> = None;
    if let Some(icons) = obj.get("icons").and_then(Value::as_array) {
        for icon in icons {
            let Some(icon_obj) = icon.as_object() else {
                continue;
            };
            let Some(raw_src) = icon_obj.get("src").and_then(Value::as_str) else {
                continue;
            };
            let Some(resolved_src) = resolve_http_url(&base, raw_src) else {
                continue;
            };
            let sizes = icon_obj.get("sizes").and_then(Value::as_str);
            let score = parse_icon_size_ref(sizes);
            if best_icon
                .as_ref()
                .is_none_or(|(best_score, _)| score > *best_score)
            {
                best_icon = Some((score, resolved_src));
            }
        }
    }

    Ok(WebManifestResult {
        name,
        theme_color_hex,
        background_color_hex,
        lang,
        display,
        orientation,
        best_icon_url: best_icon.map(|(_, url)| url),
    })
}
