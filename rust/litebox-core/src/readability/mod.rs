mod blocks;
mod dom;
mod metadata;
mod scorer;

use scraper::Html;

use crate::error::LiteBoxCoreError;
use crate::utils::parse_http_url;

pub(crate) use dom::resolve_http_url;

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct TextSpan {
    pub text: String,
    pub bold: bool,
    pub italic: bool,
    pub underline: bool,
    pub strikethrough: bool,
    pub monospace: bool,
    pub link_url: Option<String>,
}

#[derive(Debug, Clone, uniffi::Enum)]
pub enum ArticleBlock {
    Text {
        heading_level: u8,
        is_preformatted: bool,
        spans: Vec<TextSpan>,
    },
    ListItem {
        is_ordered: bool,
        ordinal: u32,
        spans: Vec<TextSpan>,
    },
    Blockquote {
        spans: Vec<TextSpan>,
    },
    Image {
        url: String,
        alt_text: Option<String>,
    },
    Divider,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct ExtractedArticle {
    pub url: String,
    pub title: String,
    pub byline: Option<String>,
    pub banner_image_url: Option<String>,
    pub favicon_url: Option<String>,
    pub word_count: u32,
    pub reading_time_minutes: u32,
    pub blocks: Vec<ArticleBlock>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct PageMetadata {
    pub title: Option<String>,
    pub description: Option<String>,
    pub site_name: Option<String>,
    pub theme_color_hex: Option<String>,
    pub published_at: Option<String>,
    pub canonical_url: Option<String>,
    pub favicon_url: Option<String>,
    pub rss_feed_urls: Vec<String>,
    pub atom_feed_urls: Vec<String>,
    pub manifest_url: Option<String>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct WebManifestResult {
    pub name: Option<String>,
    pub theme_color_hex: Option<String>,
    pub background_color_hex: Option<String>,
    pub lang: Option<String>,
    pub display: Option<String>,
    pub orientation: Option<String>,
    pub best_icon_url: Option<String>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct PageSourceBundle {
    pub metadata: PageMetadata,
    pub article: Option<ExtractedArticle>,
}

fn extract_article_from_doc(
    doc: &Html,
    parsed_base: url::Url,
    meta: &metadata::MetaFields,
    favicon_url: Option<String>,
) -> Result<ExtractedArticle, LiteBoxCoreError> {
    let title = metadata::extract_article_title(doc, meta, &parsed_base);
    let banner_image_url = metadata::extract_banner_image_url(meta, &parsed_base);
    let meta_author = metadata::extract_author_meta(meta);

    let mut precleaned = dom::DomTree::from_document(doc);
    precleaned.pre_clean();

    let Some(scored) = scorer::score_and_clean(precleaned, &parsed_base, &title) else {
        return Err(LiteBoxCoreError::ParseError {
            reason: "no readable article content found".to_string(),
        });
    };

    let (blocks, word_count, reading_time_minutes) =
        blocks::convert_to_blocks(&scored.tree, scored.root, &parsed_base);
    if word_count == 0 || blocks.is_empty() {
        return Err(LiteBoxCoreError::ParseError {
            reason: "extracted article contains no readable text".to_string(),
        });
    }

    Ok(ExtractedArticle {
        url: parsed_base.into(),
        title,
        byline: scored.byline.or(meta_author),
        banner_image_url,
        favicon_url,
        word_count,
        reading_time_minutes,
        blocks,
    })
}

/// Extracts Reader Mode content from `html` resolved against `base_url`.
#[uniffi::export]
pub fn extract_article(
    html: String,
    base_url: String,
) -> Result<ExtractedArticle, LiteBoxCoreError> {
    let parsed_base = parse_http_url(&base_url, "base URL")?;

    let doc = Html::parse_document(&html);
    let meta = metadata::collect_meta_fields(&doc);
    let favicon_url = metadata::extract_best_favicon_url(&doc, &parsed_base);
    extract_article_from_doc(&doc, parsed_base, &meta, favicon_url)
}

/// Extracts both `PageMetadata` and optional `ExtractedArticle` from `html` in a single HTML parse.
#[uniffi::export]
pub fn extract_page_source_bundle(
    html: String,
    base_url: String,
    extract_reader_article: bool,
) -> PageSourceBundle {
    let doc = Html::parse_document(&html);
    let parsed_base = url::Url::parse(base_url.trim()).ok();
    let meta = metadata::collect_meta_fields(&doc);
    let page_metadata = metadata::extract_page_metadata_from_doc(&doc, parsed_base.as_ref(), &meta);
    let favicon_url = page_metadata.favicon_url.clone();

    let article = if extract_reader_article {
        parsed_base
            .filter(crate::utils::is_http_url)
            .and_then(|http_base| {
                extract_article_from_doc(&doc, http_base, &meta, favicon_url).ok()
            })
    } else {
        None
    };

    PageSourceBundle {
        metadata: page_metadata,
        article,
    }
}

/// Extracts page metadata (title, description, feeds, favicon, manifest) from `html`.
#[uniffi::export]
pub fn extract_page_metadata(html: String, base_url: String) -> PageMetadata {
    metadata::extract_page_metadata_impl(&html, &base_url)
}

/// Parses a W3C Web App Manifest JSON payload resolved against `manifest_url`.
#[uniffi::export]
pub fn parse_web_manifest(
    manifest_json: String,
    manifest_url: String,
) -> Result<WebManifestResult, LiteBoxCoreError> {
    metadata::parse_web_manifest_impl(&manifest_json, &manifest_url)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn dom_preclean_removes_noise_unwraps_unique_noscript_img_normalizes_br_and_font() {
        let html = r#"<html><body>
            <script>evil();</script><!-- secret --><style>.a{}</style><form><input/></form>
            <noscript><img src="https://example.com/lazy.jpg" alt="Hero"/></noscript>
            <noscript><img src="https://example.com/existing.jpg"/></noscript>
            <noscript><p>Enable JS</p></noscript>
            <img src="https://example.com/existing.jpg"/>
            <div>Line 1<br>   <br>Line 2 <font color="red">Highlighted</font></div>
        </body></html>"#;
        let mut tree = dom::DomTree::from_html(html);
        tree.pre_clean();
        let text = tree.inner_text(tree.root());
        assert!(!text.contains("evil()"));
        assert!(!text.contains("Enable JS"));
        assert!(text.contains("Line 1"));
        assert!(text.contains("Highlighted"));
        let mut imgs = Vec::new();
        let mut p_count = 0usize;
        let mut font_count = 0usize;
        for id in 0..tree.node_count() {
            if let Some(el) = tree.element(id) {
                if el.tag == "img" {
                    if let Some(src) = el.attr("src") {
                        imgs.push(src.to_string());
                    }
                } else if el.tag == "p" {
                    p_count += 1;
                } else if el.tag == "font" {
                    font_count += 1;
                }
            }
        }
        assert_eq!(
            imgs.iter()
                .filter(|s| s.as_str() == "https://example.com/lazy.jpg")
                .count(),
            1
        );
        assert_eq!(
            imgs.iter()
                .filter(|s| s.as_str() == "https://example.com/existing.jpg")
                .count(),
            1
        );
        assert!(p_count >= 1);
        assert_eq!(font_count, 0);
    }

    #[test]
    fn dom_deeply_nested_400_divs_caps_depth_without_panic() {
        let mut html = String::from("<html><body>");
        for _ in 0..400 {
            html.push_str("<div>");
        }
        html.push_str("<p>Inside</p>");
        for _ in 0..400 {
            html.push_str("</div>");
        }
        html.push_str("</body></html>");
        let tree = dom::DomTree::from_html(&html);
        assert!(tree.max_depth() <= dom::MAX_DOM_DEPTH);
    }

    #[test]
    fn metadata_extracts_canonical_feeds_manifest_favicons_and_pipe_title_trim() {
        let html = r#"<!doctype html><html><head>
            <title>Breaking News Story Title Example | Daily Gazette</title>
            <meta name="description" content="Summary text"/>
            <meta property="og:site_name" content="Daily Gazette"/>
            <meta name="theme-color" content=" #123456 "/>
            <meta itemprop="dateCreated" content="2026-12-07T10:00:00Z"/>
            <link rel="canonical" href="/news/story"/>
            <link rel="manifest" href="/app.webmanifest"/>
            <link rel="alternate" type="application/rss+xml" href="/rss.xml"/>
            <link rel="alternate" type="application/atom+xml" href="https://cdn.example.com/atom.xml"/>
            <link rel="alternate" type="application/rss+xml" href="javascript:alert(1)"/>
            <link rel="icon" sizes="48x48 96x96" href="/icon-96.png"/>
            <link rel="apple-touch-icon" sizes="192x192" href="/icon-192.png"/>
            <link rel="icon" sizes="any" href="data:image/svg+xml,AAA"/>
        </head><body></body></html>"#;
        let meta = extract_page_metadata(html.into(), "https://example.com/post/1".into());
        assert_eq!(
            meta.canonical_url.as_deref(),
            Some("https://example.com/news/story")
        );
        assert_eq!(
            meta.title.as_deref(),
            Some("Breaking News Story Title Example")
        );
        assert_eq!(meta.description.as_deref(), Some("Summary text"));
        assert_eq!(meta.site_name.as_deref(), Some("Daily Gazette"));
        assert_eq!(meta.theme_color_hex.as_deref(), Some("#123456"));
        assert_eq!(meta.published_at.as_deref(), Some("2026-12-07T10:00:00Z"));
        assert_eq!(
            meta.favicon_url.as_deref(),
            Some("https://example.com/icon-192.png")
        );
        assert_eq!(meta.rss_feed_urls, vec!["https://example.com/rss.xml"]);
        assert_eq!(
            meta.atom_feed_urls,
            vec!["https://cdn.example.com/atom.xml"]
        );
        assert_eq!(
            meta.manifest_url.as_deref(),
            Some("https://example.com/app.webmanifest")
        );

        let fallback_html =
            r#"<html><head><title>A | Detailed Guide 🚀 to Rust</title></head></html>"#;
        let fallback_meta =
            extract_page_metadata(fallback_html.into(), "https://example.com/sub/page".into());
        assert_eq!(
            fallback_meta.title.as_deref(),
            Some("A | Detailed Guide 🚀 to Rust")
        );
        assert_eq!(
            fallback_meta.favicon_url.as_deref(),
            Some("https://example.com/favicon.ico")
        );
    }

    #[test]
    fn web_manifest_parses_all_fields_and_picks_largest_http_icon() {
        let json = r##"{
            "name": "LiteBox News",
            "theme_color": "#007FEF",
            "background_color": "#FFFFFF",
            "lang": "id",
            "display": "standalone",
            "orientation": "portrait",
            "icons": [
                { "src": "javascript:evil()", "sizes": "512x512" },
                { "src": "/icons/48.png", "sizes": "48x48" },
                { "src": "../assets/192.png", "sizes": "96x96 192x192" }
            ]
        }"##;
        let res = parse_web_manifest(json.into(), "https://example.com/app/manifest.json".into())
            .expect("valid manifest");
        assert_eq!(res.name.as_deref(), Some("LiteBox News"));
        assert_eq!(res.theme_color_hex.as_deref(), Some("#007FEF"));
        assert_eq!(res.background_color_hex.as_deref(), Some("#FFFFFF"));
        assert_eq!(res.lang.as_deref(), Some("id"));
        assert_eq!(res.display.as_deref(), Some("standalone"));
        assert_eq!(res.orientation.as_deref(), Some("portrait"));
        assert_eq!(
            res.best_icon_url.as_deref(),
            Some("https://example.com/assets/192.png")
        );
    }

    #[test]
    fn web_manifest_rejects_invalid_url_and_non_object_json() {
        assert!(matches!(
            parse_web_manifest("{}".into(), "ftp://example.com/m.json".into()),
            Err(LiteBoxCoreError::InvalidUrl { .. })
        ));
        assert!(matches!(
            parse_web_manifest("[]".into(), "https://example.com/m.json".into()),
            Err(LiteBoxCoreError::InvalidManifest { .. })
        ));
        assert!(matches!(
            parse_web_manifest("{bad json".into(), "https://example.com/m.json".into()),
            Err(LiteBoxCoreError::InvalidManifest { .. })
        ));
    }

    #[test]
    fn dom_tree_helpers_and_resolve_http_url_enforce_invariants() {
        let base = url::Url::parse("https://example.com/blog/post").expect("valid url");
        assert_eq!(
            resolve_http_url(&base, "/img.png").as_deref(),
            Some("https://example.com/img.png")
        );
        assert_eq!(
            resolve_http_url(&base, "//cdn.example.com/a.js").as_deref(),
            Some("https://cdn.example.com/a.js")
        );
        for blocked in [
            "",
            "   ",
            "javascript:alert(1)",
            "JAVASCRIPT:void(0)",
            "data:text/plain,hi",
            "file:///etc/passwd",
            "vbscript:msgbox(1)",
            "ftp://example.com/a",
        ] {
            assert_eq!(resolve_http_url(&base, blocked), None, "for {blocked}");
        }

        let mut tree = dom::DomTree::from_html(
            r#"<html><body><div id="wrap"><p>Hello <a href="/x">world</a>!</p></div></body></html>"#,
        );
        let body = tree.body().expect("body");
        let div = tree.children(body)[0];
        let p = tree.children(div)[0];
        assert!(tree.ancestors(p).contains(&body));
        assert!(tree.link_density(p) > 0.3 && tree.link_density(p) < 0.6);
        tree.set_attr(div, "data-test", "1".into());
        assert_eq!(tree.attr(div, "DATA-TEST"), Some("1"));
        tree.remove_attr(div, "data-test");
        assert_eq!(tree.attr(div, "data-test"), None);

        let mut deep = String::from("<html><body>");
        for _ in 0..400 {
            deep.push_str("<div>");
        }
        deep.push_str("</body></html>");
        assert_eq!(
            dom::DomTree::from_html(&deep).max_depth(),
            dom::MAX_DOM_DEPTH
        );
    }

    #[test]
    fn metadata_fallbacks_dedup_and_manifest_short_name() {
        let html = r#"<html><head>
            <meta property="og:title" content="OG Headline | Site Name"/>
            <meta property="og:description" content="OG desc"/>
            <meta name="application-name" content="AppName"/>
            <meta property="article:published_time" content="2026-01-01"/>
            <link rel="ICON" href="/upper.ico"/>
            <link rel="alternate" type="application/rss+xml; charset=utf-8" href="/rss.xml"/>
            <link rel="alternate" type="application/rss+xml" href="https://example.com/rss.xml"/>
        </head><body></body></html>"#;
        let meta = extract_page_metadata(html.into(), "https://example.com/p".into());
        assert_eq!(meta.title.as_deref(), Some("OG Headline"));
        assert_eq!(meta.description.as_deref(), Some("OG desc"));
        assert_eq!(meta.site_name.as_deref(), Some("AppName"));
        assert_eq!(meta.published_at.as_deref(), Some("2026-01-01"));
        assert_eq!(
            meta.favicon_url.as_deref(),
            Some("https://example.com/upper.ico")
        );
        assert_eq!(meta.rss_feed_urls, vec!["https://example.com/rss.xml"]);

        let manifest = parse_web_manifest(
            r#"{"short_name": "ShortApp"}"#.into(),
            "https://example.com/manifest.json".into(),
        )
        .expect("short_name fallback");
        assert_eq!(manifest.name.as_deref(), Some("ShortApp"));
        assert_eq!(manifest.best_icon_url, None);
    }

    #[test]
    fn extract_article_golden_news_page_extracts_article_byline_blocks_and_spans() {
        let html = r#"<!doctype html><html><head>
            <title>Rust Performance Guide | TechBlog</title>
            <meta property="og:image" content="/banner.jpg"/>
            <link rel="icon" sizes="64x64" href="/icon.png"/>
        </head><body>
            <header class="site-header"><nav>Home About Contact</nav></header>
            <article class="post-content">
                <h1>Rust Performance Guide</h1>
                <div class="byline">By Jane Doe</div>
                <h2>Zero-Cost Abstractions</h2>
                <p>Writing <b>fast</b>, <em>safe</em>, <u>clean</u>, <del>buggy</del> and <code>inline</code> code with <a href="/docs">documentation links</a> ensures predictable latency across mobile devices, readers, and embedded libraries.</p>
                <blockquote>Safety and speed work together cleanly across every subsystem in this mobile engine architecture.</blockquote>
                <pre>fn main() {
    println!("hi");
}</pre>
                <ol><li>First ordered item here</li><li>Second ordered item here</li></ol>
                <hr/>
                <amp-img src="/diagram.webp" alt="Diagram"></amp-img>
            </article>
            <aside class="sidebar">Related links and sponsors</aside>
        </body></html>"#;

        let art = extract_article(html.into(), "https://example.com/posts/1".into())
            .expect("golden article extracted");
        assert_eq!(art.url, "https://example.com/posts/1");
        assert_eq!(art.title, "Rust Performance Guide");
        assert_eq!(art.byline.as_deref(), Some("By Jane Doe"));
        assert_eq!(
            art.banner_image_url.as_deref(),
            Some("https://example.com/banner.jpg")
        );
        assert_eq!(
            art.favicon_url.as_deref(),
            Some("https://example.com/icon.png")
        );
        assert!(art.word_count > 20);
        assert_eq!(art.reading_time_minutes, 1);

        assert!(art.blocks.iter().any(|b| matches!(
            b,
            ArticleBlock::Text {
                heading_level: 2,
                ..
            }
        )));
        assert!(art.blocks.iter().any(|b| matches!(
            b,
            ArticleBlock::Text {
                is_preformatted: true,
                ..
            }
        )));
        assert!(art
            .blocks
            .iter()
            .any(|b| matches!(b, ArticleBlock::Blockquote { .. })));
        assert!(art
            .blocks
            .iter()
            .any(|b| matches!(b, ArticleBlock::Divider)));
        assert!(art.blocks.iter().any(|b| matches!(
            b,
            ArticleBlock::ListItem {
                is_ordered: true,
                ordinal: 2,
                ..
            }
        )));
        assert!(art.blocks.iter().any(|b| matches!(
            b,
            ArticleBlock::Image { url, alt_text }
                if url == "https://example.com/diagram.webp" && alt_text.as_deref() == Some("Diagram")
        )));

        let has_inline_link = art.blocks.iter().any(|b| match b {
            ArticleBlock::Text { spans, .. } => spans
                .iter()
                .any(|s| s.link_url.as_deref() == Some("https://example.com/docs")),
            _ => false,
        });
        assert!(has_inline_link);
        let has_bold = art.blocks.iter().any(|b| match b {
            ArticleBlock::Text { spans, .. } => {
                spans.iter().any(|s| s.bold && s.text.contains("fast"))
            }
            _ => false,
        });
        assert!(has_bold);
    }

    #[test]
    fn extract_article_three_pass_fallback_recovers_unlikely_classed_and_short_articles() {
        let html = r#"<html><body>
            <div class="sidebar-wrapper">
                <p>Short valid article rescued on pass two when unlikely stripping turns off, complete with enough prose.</p>
            </div>
        </body></html>"#;
        let art = extract_article(html.into(), "https://example.com/pass2".into())
            .expect("rescued by 3-pass fallback");
        assert!(art.word_count >= 10);
    }

    #[test]
    fn extract_article_reading_time_275_wpm_exact_boundaries() {
        assert_eq!(blocks::calculate_reading_time_minutes(0), 0);
        assert_eq!(blocks::calculate_reading_time_minutes(1), 1);
        assert_eq!(blocks::calculate_reading_time_minutes(275), 1);
        assert_eq!(blocks::calculate_reading_time_minutes(276), 2);
        assert_eq!(blocks::calculate_reading_time_minutes(550), 2);
        assert_eq!(blocks::calculate_reading_time_minutes(551), 3);

        let words_276 = vec!["word"; 276].join(" ");
        let html = format!("<html><body><article><p>{words_276}</p></article></body></html>");
        let art = extract_article(html, "https://example.com/wpm".into()).expect("276 words");
        assert_eq!(art.word_count, 276);
        assert_eq!(art.reading_time_minutes, 2);
    }

    #[test]
    fn extract_article_hostile_400_depth_and_unsafe_urls_sanitized_without_panic() {
        let mut nested = String::from("<html><body><article>");
        for _ in 0..400 {
            nested.push_str("<div>");
        }
        nested.push_str("<span>Deep text</span>");
        for _ in 0..400 {
            nested.push_str("</div>");
        }
        nested.push_str(
            r#"<p>Click <a href="javascript:alert(1)">here</a> safely in this article paragraph today.</p>"#,
        );
        nested.push_str(r#"<img src="data:image/png;base64,AAAA" alt="bad"/>"#);
        nested.push_str(r#"<img data-src="/hero.jpg" alt="Hero"/>"#);
        nested.push_str("</article></body></html>");

        let art = extract_article(nested, "https://example.com/safe".into())
            .expect("hostile HTML handled cleanly");
        let has_unsafe_link = art.blocks.iter().any(|b| match b {
            ArticleBlock::Text { spans, .. }
            | ArticleBlock::ListItem { spans, .. }
            | ArticleBlock::Blockquote { spans } => spans.iter().any(|s| {
                s.link_url
                    .as_deref()
                    .is_some_and(|u| u.starts_with("javascript:") || u.starts_with("data:"))
            }),
            ArticleBlock::Image { url, .. } => !url.starts_with("http"),
            ArticleBlock::Divider => false,
        });
        assert!(!has_unsafe_link);
        assert!(art.blocks.iter().any(|b| matches!(
            b,
            ArticleBlock::Image { url, .. } if url == "https://example.com/hero.jpg"
        )));
    }

    #[test]
    fn extract_article_rejects_invalid_base_url_and_empty_content() {
        assert!(matches!(
            extract_article("<p>Hello world</p>".into(), "not-a-url".into()),
            Err(LiteBoxCoreError::InvalidUrl { .. })
        ));
        assert!(matches!(
            extract_article(
                "<html><body>   </body></html>".into(),
                "https://example.com/".into()
            ),
            Err(LiteBoxCoreError::ParseError { .. })
        ));
    }

    #[test]
    fn extract_article_handles_nested_p_from_br_normalization_blockquote_p_and_nested_lists() {
        let html = r#"<html><head><title>Nested Blocks Test Article</title></head><body>
            <article class="article-body">
                <p>First paragraph line with enough words to score properly.<br><br>Second paragraph line with enough words to score properly.</p>
                <blockquote><p>Quoted paragraph inside blockquote block.</p></blockquote>
                <ol>
                    <li><p>First ordered item</p><ul><li>Nested bullet item</li></ul></li>
                    <li>Second ordered item</li>
                </ol>
            </article>
        </body></html>"#;

        let art = extract_article(html.into(), "https://example.com/nested".into())
            .expect("nested blocks extracted");

        let text_blocks: Vec<String> = art
            .blocks
            .iter()
            .filter_map(|b| match b {
                ArticleBlock::Text {
                    heading_level: 0,
                    is_preformatted: false,
                    spans,
                } => Some(spans.iter().map(|s| s.text.as_str()).collect::<String>()),
                _ => None,
            })
            .collect();

        assert!(text_blocks
            .iter()
            .any(|t| t.contains("First paragraph line")));
        assert!(text_blocks
            .iter()
            .any(|t| t.contains("Second paragraph line")));
        assert!(art.blocks.iter().any(|b| matches!(
            b,
            ArticleBlock::Blockquote { spans } if spans.iter().any(|s| s.text.contains("Quoted paragraph"))
        )));
        assert!(art.blocks.iter().any(|b| matches!(
            b,
            ArticleBlock::ListItem { is_ordered: true, ordinal: 1, spans }
                if spans.iter().any(|s| s.text.contains("First ordered item"))
        )));
        assert!(art.blocks.iter().any(|b| matches!(
            b,
            ArticleBlock::ListItem { is_ordered: false, ordinal: 1, spans }
                if spans.iter().any(|s| s.text.contains("Nested bullet item"))
        )));
        assert!(art.blocks.iter().any(|b| matches!(
            b,
            ArticleBlock::ListItem { is_ordered: true, ordinal: 2, spans }
                if spans.iter().any(|s| s.text.contains("Second ordered item"))
        )));
        // Verify no double-counting of words across nested <p><p>...</p><p>...</p></p>
        assert_eq!(art.word_count, 32);
    }

    #[test]
    fn extract_article_preserves_data_tables_and_drops_layout_link_tables() {
        let filler = "Detailed benchmark comparison results across mobile and desktop platforms, ";
        let long_prose = filler.repeat(8);
        let html = format!(
            r#"<html><body><article class="content">
            <p>{long_prose}showing clear latency and memory behavior.</p>
            <table>
                <tr><th>Language</th><th>Latency</th></tr>
                <tr><td>Rust</td><td>Low</td></tr>
            </table>
            <table>
                <tr><td><a href="/nav1">Nav1</a></td><td><a href="/nav2">Nav2</a></td></tr>
            </table>
        </article></body></html>"#
        );

        let art = extract_article(html, "https://example.com/tables".into())
            .expect("table article extracted");
        let joined: String = art
            .blocks
            .iter()
            .filter_map(|b| match b {
                ArticleBlock::Text { spans, .. } => {
                    Some(spans.iter().map(|s| s.text.as_str()).collect::<String>())
                }
                _ => None,
            })
            .collect::<Vec<_>>()
            .join("\n");
        assert!(joined.contains("Language Latency"));
        assert!(joined.contains("Rust Low"));
        assert!(!joined.contains("Nav1"));
    }

    #[test]
    fn extract_article_author_meta_fallback_lazy_images_dedup_and_span_coalescing() {
        let html = r#"<html><head>
            <title>Coalesce & Lazy Test</title>
            <meta name="author" content="Meta Author"/>
        </head><body><article class="story">
            <p><span>Hello </span><span>world</span> from a clean paragraph with enough text, commas, and detail.</p>
            <img src="data:image/gif;base64,R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7" data-lazy-src="/lazy-one.jpg" alt="Lazy One"/>
            <img data-original="/lazy-one.jpg" alt="Duplicate Lazy One"/>
            <img data-pagespeed-lazy-src="/lazy-two.png" alt="Lazy Two"/>
            <pre><code>let  x = 1;
let  y = 2;</code></pre>
        </article></body></html>"#;

        let art = extract_article(html.into(), "https://example.com/lazy".into())
            .expect("lazy article extracted");
        assert_eq!(art.byline.as_deref(), Some("Meta Author"));

        let first_p_spans = art
            .blocks
            .iter()
            .find_map(|b| match b {
                ArticleBlock::Text {
                    heading_level: 0,
                    is_preformatted: false,
                    spans,
                } => Some(spans),
                _ => None,
            })
            .expect("first paragraph");
        assert_eq!(first_p_spans.len(), 1);
        assert!(first_p_spans[0].text.starts_with("Hello world"));

        let images: Vec<&str> = art
            .blocks
            .iter()
            .filter_map(|b| match b {
                ArticleBlock::Image { url, .. } => Some(url.as_str()),
                _ => None,
            })
            .collect();
        assert_eq!(
            images,
            vec![
                "https://example.com/lazy-one.jpg",
                "https://example.com/lazy-two.png"
            ]
        );

        assert!(art.blocks.iter().any(|b| matches!(
            b,
            ArticleBlock::Text { is_preformatted: true, spans, .. }
                if spans.iter().any(|s| s.monospace && s.text.contains("let  x = 1;\nlet  y = 2;"))
        )));
    }

    #[test]
    fn extract_article_rejects_non_http_schemes_and_image_only_articles() {
        assert!(matches!(
            extract_article("<p>Hello</p>".into(), "ftp://example.com/a".into()),
            Err(LiteBoxCoreError::InvalidUrl { .. })
        ));
        assert!(matches!(
            extract_article("<p>Hello</p>".into(), "javascript:alert(1)".into()),
            Err(LiteBoxCoreError::InvalidUrl { .. })
        ));
        assert!(matches!(
            extract_article(
                r#"<html><body><article><img src="/only.png" alt="No prose"/></article></body></html>"#
                    .into(),
                "https://example.com/img".into()
            ),
            Err(LiteBoxCoreError::ParseError { .. })
        ));
    }

    #[test]
    fn extract_article_merges_matching_class_and_clean_p_siblings() {
        let long_p1 = "Detailed architectural paragraph with commas, analysis, benchmarks, and technical prose across subsystems, ";
        let long_p2 = "Second detailed paragraph in the main section with commas, timings, and measurements across devices, ";
        let html = format!(
            r#"<html><body><main>
                <div class="chapter-block">
                    <p>{p1}{p1}</p>
                    <p>{p2}{p2}</p>
                </div>
                <div class="chapter-block">
                    <p>Second matching chapter block, with enough commas, length, and prose to join via sibling score threshold.</p>
                </div>
                <p>Clean trailing sibling paragraph exceeding eighty characters without links that must be merged into output.</p>
            </main></body></html>"#,
            p1 = long_p1,
            p2 = long_p2
        );

        let art = extract_article(html, "https://example.com/siblings".into())
            .expect("merged siblings extracted");
        let combined: String = art
            .blocks
            .iter()
            .filter_map(|b| match b {
                ArticleBlock::Text { spans, .. } => {
                    Some(spans.iter().map(|s| s.text.as_str()).collect::<String>())
                }
                _ => None,
            })
            .collect::<Vec<_>>()
            .join("\n");
        assert!(combined.contains("Second matching chapter block"));
        assert!(combined.contains("Clean trailing sibling paragraph"));
    }

    #[test]
    fn metadata_rejects_non_http_base_urls_and_handles_case_insensitive_favicon_priority() {
        let rel_html = r#"<html><head>
            <link rel="canonical" href="/canonical"/>
            <link rel="icon" href="/icon.png"/>
        </head><body></body></html>"#;
        for bad_base in [
            "javascript:alert(1)",
            "file:///etc/passwd",
            "data:text/html,<p>hello</p>",
        ] {
            for html in ["<html><head></head></html>", rel_html] {
                let meta = extract_page_metadata(html.into(), bad_base.into());
                assert_eq!(meta.canonical_url, None, "for base {bad_base}");
                assert_eq!(meta.favicon_url, None, "for base {bad_base}");
            }
        }

        let case_html = r#"<html><head>
            <link rel="icon" href="/basic.png"/>
            <link rel="Apple-Touch-Icon-Precomposed" href="/precomposed.png"/>
            <link rel="APPLE-TOUCH-ICON" href="/apple.png"/>
        </head></html>"#;
        let case_meta = extract_page_metadata(case_html.into(), "https://example.com/p".into());
        assert_eq!(
            case_meta.favicon_url.as_deref(),
            Some("https://example.com/apple.png")
        );

        let precomposed_html = r#"<html><head>
            <link rel="icon" href="/basic.png"/>
            <link rel="APPLE-TOUCH-ICON-PRECOMPOSED" href="/precomposed.png"/>
        </head></html>"#;
        let precomposed_meta =
            extract_page_metadata(precomposed_html.into(), "https://example.com/p".into());
        assert_eq!(
            precomposed_meta.favicon_url.as_deref(),
            Some("https://example.com/precomposed.png")
        );
    }

    #[test]
    fn extract_article_preserves_trailing_space_after_nested_blocks_in_li_heading_and_cells() {
        let filler = "Detailed narrative context with commas, measurements, and observations across paragraphs, ";
        let long_prose = filler.repeat(8);
        let html = format!(
            r#"<html><body><article class="content">
                <p>{long_prose}ensuring readability selection works cleanly.</p>
                <h2><span>Title</span><div>Sub</div>Tail</h2>
                <ul>
                    <li><p>First</p>Second</li>
                    <li><div>Lead</div> text</li>
                </ul>
                <table>
                    <tr><th>ColA</th><th>ColB</th></tr>
                    <tr><td>Val1</td><td>Val2</td></tr>
                </table>
            </article></body></html>"#
        );

        let art =
            extract_article(html, "https://example.com/spacing".into()).expect("article extracted");
        let list_texts: Vec<String> = art
            .blocks
            .iter()
            .filter_map(|b| match b {
                ArticleBlock::ListItem { spans, .. } => {
                    Some(spans.iter().map(|s| s.text.as_str()).collect::<String>())
                }
                _ => None,
            })
            .collect();
        assert_eq!(list_texts, vec!["First Second", "Lead text"]);

        assert!(art.blocks.iter().any(|b| matches!(
            b,
            ArticleBlock::Text { heading_level: 2, spans, .. }
                if spans.iter().map(|s| s.text.as_str()).collect::<String>() == "Title Sub Tail"
        )));

        let table_texts: Vec<String> = art
            .blocks
            .iter()
            .filter_map(|b| match b {
                ArticleBlock::Text {
                    heading_level: 0,
                    spans,
                    ..
                } => Some(spans.iter().map(|s| s.text.as_str()).collect::<String>()),
                _ => None,
            })
            .collect();
        assert!(table_texts.iter().any(|t| t == "ColA ColB"));
        assert!(table_texts.iter().any(|t| t == "Val1 Val2"));
        assert_eq!(
            art.word_count,
            table_texts
                .iter()
                .chain(list_texts.iter())
                .map(|t| t.split_whitespace().count() as u32)
                .sum::<u32>()
                + 3 // "Title Sub Tail"
        );
    }

    #[test]
    fn dom_twenty_thousand_siblings_appends_in_linear_time_with_tail_invariants() {
        let mut html = String::from("<html><body><div id=\"flat\">");
        for i in 0..20_000 {
            html.push_str(&format!("<span>{i}</span>"));
        }
        html.push_str("</div></body></html>");

        let mut tree = dom::DomTree::from_html(&html);
        let body = tree.body().expect("body");
        let flat = tree.children(body)[0];
        let children = tree.children(flat);
        assert_eq!(children.len(), 20_000);
        assert_eq!(
            tree.node(flat).and_then(|n| n.first_child),
            children.first().copied()
        );
        assert_eq!(
            tree.node(flat).and_then(|n| n.last_child),
            children.last().copied()
        );

        // Verify detach updates last_child when detaching tail.
        let last_id = *children.last().expect("last child");
        let second_last_id = children[19_998];
        tree.detach(last_id);
        assert_eq!(
            tree.node(flat).and_then(|n| n.last_child),
            Some(second_last_id)
        );
    }

    #[test]
    fn dom_preclean_splits_double_br_inside_p_in_place_without_nested_p() {
        let html = r#"<html><body><article><p>Alpha</p><p>First<br><br>Second</p><p>Omega</p></article></body></html>"#;
        let mut tree = dom::DomTree::from_html(html);
        tree.pre_clean();

        for id in 0..tree.node_count() {
            if tree.element(id).is_some_and(|el| el.tag == "p") {
                let has_p_ancestor = tree
                    .ancestors(id)
                    .into_iter()
                    .any(|anc| tree.element(anc).is_some_and(|el| el.tag == "p"));
                assert!(!has_p_ancestor, "nested <p> found at node {id}");
            }
        }

        let body = tree.body().expect("body");
        let article = tree.children(body)[0];
        let p_texts: Vec<String> = tree
            .children(article)
            .into_iter()
            .filter(|&id| tree.element(id).is_some_and(|el| el.tag == "p"))
            .map(|id| tree.inner_text(id))
            .collect();
        assert_eq!(p_texts, vec!["Alpha", "First", "Second", "Omega"]);
    }

    #[test]
    fn extract_page_source_bundle_returns_single_parse_metadata_and_optional_article() {
        let prose = "This detailed architectural analysis explains caching, zero-copy parsing, and mobile rendering latency across subsystems, ".repeat(6);
        let html = format!(
            r#"<!doctype html><html><head>
                <title>Architecture Notes | TechDaily</title>
                <meta name="description" content="Short summary"/>
                <link rel="manifest" href="/app.webmanifest"/>
                <link rel="icon" sizes="192x192" href="/icon-192.png"/>
            </head><body>
                <article class="post-content">
                    <h1>Architecture Notes</h1>
                    <p>{prose}</p>
                </article>
            </body></html>"#
        );

        let full =
            extract_page_source_bundle(html.clone(), "https://example.com/post/1".into(), true);
        assert_eq!(full.metadata.title.as_deref(), Some("Architecture Notes"));
        assert_eq!(full.metadata.description.as_deref(), Some("Short summary"));
        assert_eq!(
            full.metadata.favicon_url.as_deref(),
            Some("https://example.com/icon-192.png")
        );
        let article = full.article.expect("article extracted");
        assert_eq!(article.favicon_url, full.metadata.favicon_url);
        assert!(!article.blocks.is_empty());

        let meta_only =
            extract_page_source_bundle(html, "https://example.com/post/1".into(), false);
        assert_eq!(
            meta_only.metadata.title.as_deref(),
            Some("Architecture Notes")
        );
        assert!(meta_only.article.is_none());

        let empty_bundle = extract_page_source_bundle(
            "<html><head><title>Empty Page</title></head><body></body></html>".into(),
            "https://example.com/".into(),
            true,
        );
        assert_eq!(empty_bundle.metadata.title.as_deref(), Some("Empty Page"));
        assert!(empty_bundle.article.is_none());
    }
}
