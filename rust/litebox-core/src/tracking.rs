use std::collections::HashSet;
use url::Url;

const MAX_UNWRAP_HOPS: usize = 16;

// 88 case-sensitive tracking query parameters in ASCII sorted order.
const TRACKING_PARAMS: [&str; 88] = [
    "ICID",
    "__hsfp",
    "__hssc",
    "__hstc",
    "__s",
    "_hsenc",
    "_hsmi",
    "_openstat",
    "action_object_map",
    "action_ref_map",
    "action_type_map",
    "cvid",
    "dclid",
    "fb_action_ids",
    "fb_action_types",
    "fb_ref",
    "fb_source",
    "fbclid",
    "ga_campaign",
    "ga_content",
    "ga_medium",
    "ga_place",
    "ga_source",
    "ga_term",
    "gbraid",
    "gclid",
    "gs_l",
    "hsCtaTracking",
    "hsa_acc",
    "hsa_ad",
    "hsa_cam",
    "hsa_grp",
    "hsa_kw",
    "hsa_mt",
    "hsa_net",
    "hsa_src",
    "hsa_tgt",
    "hsa_ver",
    "igshid",
    "mc_cid",
    "mc_eid",
    "mkt_tok",
    "ml_subscriber",
    "ml_subscriber_hash",
    "msclkid",
    "oicd",
    "oly_anon_id",
    "oly_enc_id",
    "otc",
    "rb_clickid",
    "s_cid",
    "soc_src",
    "soc_trk",
    "stm_campaign",
    "stm_cid",
    "stm_content",
    "stm_medium",
    "stm_name",
    "stm_reader",
    "stm_referrer",
    "stm_social",
    "stm_social-type",
    "stm_source",
    "stm_term",
    "twclid",
    "utm_brand",
    "utm_campaign",
    "utm_cid",
    "utm_content",
    "utm_id",
    "utm_medium",
    "utm_name",
    "utm_place",
    "utm_pubreferrer",
    "utm_reader",
    "utm_referrer",
    "utm_social",
    "utm_social-type",
    "utm_source",
    "utm_swu",
    "utm_term",
    "utm_userid",
    "utm_viz_id",
    "vero_conv",
    "vero_id",
    "wbraid",
    "wickedid",
    "yclid",
];

#[derive(Debug, Clone, uniffi::Record)]
pub struct CleanedUrlResult {
    pub cleaned_url: String,
    pub changed: bool,
    pub removed_param_count: u32,
    pub final_host: Option<String>,
}

fn extract_redirect_target(url: &Url) -> Option<String> {
    let host = url.host_str()?;
    let path = url.path();

    if (host == "google.com" || host.ends_with(".google.com")) && path == "/url" {
        let mut q_val: Option<String> = None;
        let mut url_val: Option<String> = None;
        for (k, v) in url.query_pairs() {
            if k == "q" && q_val.is_none() && !v.is_empty() {
                q_val = Some(v.into_owned());
                break;
            } else if k == "url" && url_val.is_none() && !v.is_empty() {
                url_val = Some(v.into_owned());
            }
        }
        return q_val.or(url_val);
    }

    if (host == "facebook.com" || host.ends_with(".facebook.com")) && path == "/l.php" {
        for (k, v) in url.query_pairs() {
            if k == "u" && !v.is_empty() {
                return Some(v.into_owned());
            }
        }
    }

    None
}

fn unwrap_redirects(mut current: Url) -> (Url, bool) {
    let mut visited: Option<HashSet<String>> = None;
    let mut unwrapped = false;
    for _ in 0..MAX_UNWRAP_HOPS {
        let Some(target) = extract_redirect_target(&current) else {
            break;
        };
        let seen = visited.get_or_insert_with(HashSet::new);
        if seen.is_empty() {
            seen.insert(current.as_str().to_string());
        }
        let Some(next_url) = crate::utils::parse_http_url_opt(&target) else {
            break;
        };
        if !seen.insert(next_url.as_str().to_string()) {
            break;
        }
        current = next_url;
        unwrapped = true;
    }
    (current, unwrapped)
}

fn strip_tracking_query(current: &mut Url) -> u32 {
    let Some(raw_query) = current.query() else {
        return 0;
    };
    let mut removed_param_count: u32 = 0;
    let mut kept_count: usize = 0;
    let mut rebuilt: Option<String> = None;
    let mut offset: usize = 0;

    for segment in raw_query.split('&') {
        let seg_start = offset;
        offset = offset.saturating_add(segment.len()).saturating_add(1);
        let raw_key = match segment.split_once('=') {
            Some((k, _)) => k,
            None => segment,
        };
        let is_tracker = if !raw_key.bytes().any(|b| b == b'%' || b == b'+') {
            TRACKING_PARAMS.binary_search(&raw_key).is_ok()
        } else {
            url::form_urlencoded::parse(raw_key.as_bytes())
                .next()
                .is_some_and(|(decoded_key, _)| {
                    TRACKING_PARAMS.binary_search(&decoded_key.as_ref()).is_ok()
                })
        };
        if is_tracker {
            if rebuilt.is_none() {
                let mut buf = String::with_capacity(raw_query.len());
                if seg_start > 0 {
                    buf.push_str(&raw_query[..seg_start - 1]);
                }
                rebuilt = Some(buf);
            }
            removed_param_count = removed_param_count.saturating_add(1);
        } else {
            if let Some(buf) = rebuilt.as_mut() {
                if kept_count > 0 {
                    buf.push('&');
                }
                buf.push_str(segment);
            }
            kept_count += 1;
        }
    }

    if let Some(new_query) = rebuilt {
        if kept_count == 0 {
            current.set_query(None);
        } else {
            current.set_query(Some(&new_query));
        }
    }
    removed_param_count
}

/// Unwraps Google `/url` and Facebook `/l.php` HTTP(S) redirectors and strips known tracking query
/// parameters while preserving non-tracking raw query encoding and fragments.
#[uniffi::export]
pub fn clean_url(raw_url: String) -> CleanedUrlResult {
    let trimmed = raw_url.trim();
    let Ok(parsed) = Url::parse(trimmed) else {
        return CleanedUrlResult {
            cleaned_url: raw_url,
            changed: false,
            removed_param_count: 0,
            final_host: None,
        };
    };

    if !crate::utils::is_http_url(&parsed) {
        return CleanedUrlResult {
            final_host: parsed.host_str().map(str::to_string),
            cleaned_url: raw_url,
            changed: false,
            removed_param_count: 0,
        };
    }

    let (mut current, unwrapped) = unwrap_redirects(parsed);
    let removed_param_count = strip_tracking_query(&mut current);

    let changed = unwrapped || removed_param_count > 0;
    let final_host = current.host_str().map(str::to_string);
    let cleaned_url = if changed {
        current.to_string()
    } else {
        raw_url
    };

    CleanedUrlResult {
        cleaned_url,
        changed,
        removed_param_count,
        final_host,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn tracking_params_table_has_exact_88_unique_ascii_sorted_entries() {
        assert_eq!(TRACKING_PARAMS.len(), 88);
        for pair in TRACKING_PARAMS.windows(2) {
            assert!(
                pair[0] < pair[1],
                "not strictly sorted: {} >= {}",
                pair[0],
                pair[1]
            );
        }
        for &param in &TRACKING_PARAMS {
            let url = format!("https://example.com/article?keep=1&{param}=val");
            let res = clean_url(url);
            assert_eq!(res.cleaned_url, "https://example.com/article?keep=1");
            assert!(res.changed);
            assert_eq!(res.removed_param_count, 1);
            assert_eq!(res.final_host.as_deref(), Some("example.com"));
        }
    }

    #[test]
    fn clean_url_unwraps_google_and_facebook_redirects_and_strips_trackers() {
        let g_q = "https://www.google.com/url?q=https%3A%2F%2Fexample.com%2Fpost%3Futm_source%3Dgoogle%26id%3D42&sa=t";
        let res = clean_url(g_q.into());
        assert_eq!(res.cleaned_url, "https://example.com/post?id=42");
        assert!(res.changed);
        assert_eq!(res.removed_param_count, 1);
        assert_eq!(res.final_host.as_deref(), Some("example.com"));

        let g_root_url = "https://google.com/url?url=https%3A%2F%2Fexample.org%2Fpage";
        let res = clean_url(g_root_url.into());
        assert_eq!(res.cleaned_url, "https://example.org/page");
        assert!(res.changed);
        assert_eq!(res.removed_param_count, 0);

        let fb = "https://l.facebook.com/l.php?u=https%3A%2F%2Fnews.example.com%2Fitem%3Ffbclid%3Dabc%26k%3Dv&h=xyz";
        let res = clean_url(fb.into());
        assert_eq!(res.cleaned_url, "https://news.example.com/item?k=v");
        assert!(res.changed);
        assert_eq!(res.removed_param_count, 1);

        let fb_root = "https://facebook.com/l.php?u=https%3A%2F%2Fexample.net%2F";
        assert_eq!(
            clean_url(fb_root.into()).cleaned_url,
            "https://example.net/"
        );

        // Non-matching lookalike domain must not unwrap
        let fake = "https://notgoogle.com/url?q=https%3A%2F%2Fexample.com%2F";
        let res = clean_url(fake.into());
        assert!(!res.changed);
        assert_eq!(res.cleaned_url, fake);
    }

    #[test]
    fn clean_url_guards_against_redirect_loops_hop_cap_and_non_http_targets() {
        // Self-loop
        let loop_url = "https://www.google.com/url?q=https%3A%2F%2Fwww.google.com%2Furl%3Fq%3Dhttps%253A%252F%252Fwww.google.com%252Furl";
        let loop_res = clean_url(loop_url.into());
        assert!(loop_res.changed);
        assert_eq!(loop_res.cleaned_url, "https://www.google.com/url");

        // Direct self-reference loop
        let self_loop = "https://www.google.com/url?q=https%3A%2F%2Fwww.google.com%2Furl%3Fq%3D1";
        let res = clean_url(self_loop.into());
        assert!(res.changed);

        // Mutual cycle A -> B -> A via Google and Facebook redirect params
        let mutual_cycle = "https://www.google.com/url?q=https%3A%2F%2Fl.facebook.com%2Fl.php%3Fu%3Dhttps%253A%252F%252Fwww.google.com%252Furl%253Fq%253Dhttps%25253A%25252F%25252Fl.facebook.com%25252Fl.php";
        let mutual_res = clean_url(mutual_cycle.into());
        assert!(mutual_res.changed);
        assert_eq!(mutual_res.cleaned_url, "https://l.facebook.com/l.php");
        assert_eq!(mutual_res.final_host.as_deref(), Some("l.facebook.com"));

        // Chained > 16 hops stops at cap
        let mut chain = "https://target.example/end".to_string();
        for i in 0..20 {
            let encoded: String = url::form_urlencoded::byte_serialize(chain.as_bytes()).collect();
            chain = format!("https://www.google.com/url?q={encoded}&hop={i}");
        }
        let res = clean_url(chain);
        assert!(res.changed);
        assert_eq!(res.final_host.as_deref(), Some("www.google.com"));

        // Non-HTTP(S) unwrap targets rejected
        for evil in [
            "https://www.google.com/url?q=javascript%3Aalert(1)",
            "https://www.google.com/url?q=file%3A%2F%2F%2Fetc%2Fpasswd",
            "https://l.facebook.com/l.php?u=data%3Atext%2Fhtml%2Chi",
        ] {
            let res = clean_url(evil.into());
            assert!(!res.changed);
            assert_eq!(res.cleaned_url, evil);
        }
    }

    #[test]
    fn clean_url_preserves_raw_encoding_fragments_case_sensitivity_and_non_http_schemes() {
        // Review Focus #1: encoded key + duplicate keys + untouched encoding + fragment
        let input = "https://example.com/p?utm%5Fsource=a&utm_medium=1&utm_medium=2&keep=1%202#sec";
        let res = clean_url(input.into());
        assert_eq!(res.cleaned_url, "https://example.com/p?keep=1%202#sec");
        assert!(res.changed);
        assert_eq!(res.removed_param_count, 3);

        // All params stripped drops '?' cleanly and keeps fragment
        let only_tracker = "https://example.com/p?fbclid=123#sec";
        let res = clean_url(only_tracker.into());
        assert_eq!(res.cleaned_url, "https://example.com/p#sec");
        assert!(res.changed);
        assert_eq!(res.removed_param_count, 1);

        // Case-sensitive match: lowercase icid is NOT ICID; untouched URL has changed=false
        let benign = "https://example.com/p?icid=keep&a=1%202";
        let res = clean_url(benign.into());
        assert!(!res.changed);
        assert_eq!(res.cleaned_url, benign);
        assert_eq!(res.removed_param_count, 0);

        // Surrounding whitespace preserved verbatim whenever changed == false
        let padded = "  https://example.com/p?a=1  ";
        let res = clean_url(padded.into());
        assert!(!res.changed);
        assert_eq!(res.cleaned_url, padded);
        assert_eq!(res.removed_param_count, 0);

        // Non-HTTP(S) schemes pass through untouched (HttpUrl parity)
        for non_http in [
            "mailto:user@example.com?utm_source=test",
            "intent://open?fbclid=1#Intent;end",
            "ftp://files.example.com/a?gclid=1",
            "not a valid url",
        ] {
            let res = clean_url(non_http.into());
            assert!(!res.changed);
            assert_eq!(res.cleaned_url, non_http);
            assert_eq!(res.removed_param_count, 0);
        }
    }
}
