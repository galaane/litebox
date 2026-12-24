use std::fmt::Write as _;

const DEFAULT_CHROME_MAJOR: &str = "131";

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct UserAgentBrandVersion {
    pub brand: String,
    pub major_version: String,
    pub full_version: String,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct UserAgentResolution {
    pub user_agent: String,
    pub sec_ch_ua_mobile: String,
    pub sec_ch_ua_platform: String,
    pub sec_ch_ua: String,
    pub send_client_hints: bool,
    pub brands: Vec<UserAgentBrandVersion>,
    pub full_version: String,
    pub platform: String,
    pub platform_version: String,
    pub architecture: String,
    pub model: String,
    pub is_mobile: bool,
    pub bitness: u32,
    pub wow64: bool,
    pub needs_js_sync: bool,
    pub js_platform: String,
    pub js_vendor: String,
    pub js_max_touch_points: u32,
    pub hide_user_agent_data: bool,
}

fn sanitize_header_value(value: &str) -> String {
    let mut out = String::with_capacity(value.len());
    for ch in value.chars() {
        out.push(if ch.is_ascii_control() { ' ' } else { ch });
    }
    let trimmed_end_len = out.trim_end().len();
    out.truncate(trimmed_end_len);
    let leading = out.len() - out.trim_start().len();
    if leading > 0 {
        out.drain(..leading);
    }
    out
}

fn sanitize_major_version(chrome_major_version: &str) -> String {
    let trimmed =
        chrome_major_version.trim_matches(|c: char| c.is_whitespace() || c.is_ascii_control());
    let digit_len = trimmed
        .as_bytes()
        .iter()
        .take_while(|b| b.is_ascii_digit())
        .count();
    if digit_len == 0 {
        DEFAULT_CHROME_MAJOR.to_string()
    } else {
        trimmed[..digit_len].to_string()
    }
}

fn make_brand(brand: &str, major_version: &str, full_version: &str) -> UserAgentBrandVersion {
    UserAgentBrandVersion {
        brand: brand.to_string(),
        major_version: major_version.to_string(),
        full_version: full_version.to_string(),
    }
}

fn default_chrome_brands(major: &str) -> Vec<UserAgentBrandVersion> {
    let full = format!("{major}.0.0.0");
    vec![
        make_brand("Google Chrome", major, &full),
        make_brand("Chromium", major, &full),
        make_brand("Not?A_Brand", "99", "99.0.0.0"),
    ]
}

fn format_sec_ch_ua(brands: &[UserAgentBrandVersion]) -> String {
    let est = brands
        .iter()
        .map(|b| b.brand.len() + b.major_version.len() + 8)
        .sum();
    let mut out = String::with_capacity(est);
    for (idx, b) in brands.iter().enumerate() {
        if idx > 0 {
            out.push_str(", ");
        }
        let _ = write!(out, "\"{}\";v=\"{}\"", b.brand, b.major_version);
    }
    out
}

fn find_token_after<'a>(ua: &'a str, prefix: &str) -> Option<&'a str> {
    let bytes = ua.as_bytes();
    for (idx, _) in ua.match_indices(prefix) {
        let valid_boundary = idx == 0
            || bytes
                .get(idx - 1)
                .is_some_and(|&b| !b.is_ascii_alphanumeric() && b != b'_' && b != b'-');
        if valid_boundary {
            return ua.get(idx + prefix.len()..);
        }
    }
    None
}

fn extract_token_version(ua: &str, prefix: &str) -> Option<(String, String)> {
    let rest = find_token_after(ua, prefix)?;
    let end = rest
        .as_bytes()
        .iter()
        .take_while(|&&b| b.is_ascii_digit() || b == b'.')
        .count();
    let trimmed = rest[..end].trim_end_matches('.');
    if !trimmed.as_bytes().first().is_some_and(u8::is_ascii_digit) {
        return None;
    }
    let major = trimmed.split('.').next().filter(|s| !s.is_empty())?;
    Some((major.to_string(), trimmed.to_string()))
}

fn extract_os_platform_version(ua: &str, prefix: &str, allow_underscore: bool) -> String {
    let Some(rest) = find_token_after(ua, prefix) else {
        return String::new();
    };
    let trimmed_rest = rest.trim_start_matches(' ');
    if !trimmed_rest
        .as_bytes()
        .first()
        .is_some_and(u8::is_ascii_digit)
    {
        return String::new();
    }
    let end = trimmed_rest
        .as_bytes()
        .iter()
        .take_while(|&&b| b.is_ascii_digit() || b == b'.' || (allow_underscore && b == b'_'))
        .count();
    let raw = &trimmed_rest[..end];
    let mut parts = ["0"; 3];
    let mut count = 0usize;
    for seg in raw
        .split(|c| c == '.' || (allow_underscore && c == '_'))
        .filter(|s| !s.is_empty())
    {
        if count == 3 {
            break;
        }
        parts[count] = seg;
        count += 1;
    }
    if count == 0 {
        return String::new();
    }
    let mut out = String::with_capacity(parts[0].len() + parts[1].len() + parts[2].len() + 2);
    out.push_str(parts[0]);
    out.push('.');
    out.push_str(parts[1]);
    out.push('.');
    out.push_str(parts[2]);
    out
}

fn has_arm_arch_token(ua: &str) -> bool {
    let bytes = ua.as_bytes();
    ua.match_indices("arm").any(|(idx, _)| {
        idx == 0
            || bytes
                .get(idx - 1)
                .is_some_and(|&b| !b.is_ascii_alphabetic())
    })
}

struct ParsedOsInfo {
    platform: &'static str,
    platform_version: String,
    architecture: &'static str,
    bitness: u32,
    wow64: bool,
    is_mobile: bool,
    js_platform: &'static str,
    js_max_touch_points: u32,
}

fn ios_os_info(js_platform: &'static str, is_mobile: bool) -> ParsedOsInfo {
    ParsedOsInfo {
        platform: "iOS",
        platform_version: String::new(),
        architecture: "arm",
        bitness: 64,
        wow64: false,
        is_mobile,
        js_platform,
        js_max_touch_points: 5,
    }
}

fn windows_os_info(ua: &str, is_mobile: bool) -> ParsedOsInfo {
    let wow64 = ua.contains("WOW64");
    let bitness = if ua.contains("Win64") || ua.contains("x64") || wow64 {
        64
    } else {
        32
    };
    ParsedOsInfo {
        platform: "Windows",
        platform_version: if ua.contains("Windows NT 10.0") {
            "15.0.0".to_string()
        } else {
            String::new()
        },
        architecture: "x86",
        bitness,
        wow64,
        is_mobile,
        js_platform: "Win32",
        js_max_touch_points: 0,
    }
}

fn linux_os_info(ua: &str, is_mobile: bool) -> ParsedOsInfo {
    let is_aarch64 = ua.contains("aarch64");
    let is_arm = is_aarch64 || has_arm_arch_token(ua);
    ParsedOsInfo {
        platform: "Linux",
        platform_version: "6.6.0".to_string(),
        architecture: if is_arm { "arm" } else { "x86" },
        bitness: if ua.contains("i686") || ua.contains("i386") {
            32
        } else {
            64
        },
        wow64: false,
        is_mobile,
        js_platform: if is_aarch64 {
            "Linux aarch64"
        } else {
            "Linux x86_64"
        },
        js_max_touch_points: 0,
    }
}

fn parse_os_info(ua: &str) -> ParsedOsInfo {
    let mobile_token = ua.contains("Mobile");
    if ua.contains("iPhone") {
        ios_os_info("iPhone", true)
    } else if ua.contains("iPod") {
        ios_os_info("iPod", true)
    } else if ua.contains("iPad") {
        ios_os_info("iPad", false)
    } else if ua.contains("Android") {
        ParsedOsInfo {
            platform: "Android",
            platform_version: extract_os_platform_version(ua, "Android ", false),
            architecture: "",
            bitness: 0,
            wow64: false,
            is_mobile: mobile_token,
            js_platform: "Linux armv81",
            js_max_touch_points: 5,
        }
    } else if ua.contains("CrOS") {
        ParsedOsInfo {
            platform: "Chrome OS",
            platform_version: String::new(),
            architecture: "x86",
            bitness: 64,
            wow64: false,
            is_mobile: mobile_token,
            js_platform: "Linux x86_64",
            js_max_touch_points: 0,
        }
    } else if ua.contains("Windows") {
        windows_os_info(ua, mobile_token)
    } else if ua.contains("Macintosh") || ua.contains("Mac OS X") {
        ParsedOsInfo {
            platform: "macOS",
            platform_version: extract_os_platform_version(ua, "Mac OS X ", true),
            architecture: if ua.contains("Intel") { "x86" } else { "arm" },
            bitness: 64,
            wow64: false,
            is_mobile: mobile_token,
            js_platform: "MacIntel",
            js_max_touch_points: 0,
        }
    } else if ua.contains("Linux") || ua.contains("X11") {
        linux_os_info(ua, mobile_token)
    } else {
        ParsedOsInfo {
            platform: "",
            platform_version: String::new(),
            architecture: "",
            bitness: 0,
            wow64: false,
            is_mobile: mobile_token,
            js_platform: "",
            js_max_touch_points: if mobile_token { 5 } else { 0 },
        }
    }
}

struct BrowserEngineInfo {
    send_client_hints: bool,
    brands: Vec<UserAgentBrandVersion>,
    full_version: String,
    js_vendor: &'static str,
}

fn classify_browser_engine(ua: &str, platform: &str, fallback_major: &str) -> BrowserEngineInfo {
    let chrome_ver = extract_token_version(ua, "Chrome/");
    if platform == "iOS"
        || find_token_after(ua, "CriOS/").is_some()
        || find_token_after(ua, "EdgiOS/").is_some()
        || find_token_after(ua, "FxiOS/").is_some()
    {
        let js_vendor = if platform == "iOS"
            || find_token_after(ua, "CriOS/").is_some()
            || find_token_after(ua, "EdgiOS/").is_some()
        {
            "Apple Computer, Inc."
        } else {
            ""
        };
        return BrowserEngineInfo {
            send_client_hints: false,
            brands: Vec::new(),
            full_version: String::new(),
            js_vendor,
        };
    }
    if find_token_after(ua, "Firefox/").is_some() && chrome_ver.is_none() {
        return BrowserEngineInfo {
            send_client_hints: false,
            brands: Vec::new(),
            full_version: String::new(),
            js_vendor: "",
        };
    }

    let edge_ver = extract_token_version(ua, "Edg/").or_else(|| extract_token_version(ua, "EdgA/"));
    let opr_ver = extract_token_version(ua, "OPR/");
    let samsung_ver = extract_token_version(ua, "SamsungBrowser/");
    let chromium_ver = extract_token_version(ua, "Chromium/");

    let fork = edge_ver
        .map(|v| ("Microsoft Edge", v))
        .or_else(|| opr_ver.map(|v| ("Opera", v)))
        .or_else(|| samsung_ver.map(|v| ("Samsung Internet", v)));

    let brands = if let Some((primary_brand, (m, f))) = fork {
        let (chrome_major, chrome_full) = chrome_ver.unwrap_or_else(|| {
            (
                fallback_major.to_string(),
                format!("{fallback_major}.0.0.0"),
            )
        });
        vec![
            make_brand(primary_brand, &m, &f),
            make_brand("Chromium", &chrome_major, &chrome_full),
            make_brand("Not?A_Brand", "99", "99.0.0.0"),
        ]
    } else if let Some((cm, cf)) = chrome_ver {
        vec![
            make_brand("Google Chrome", &cm, &cf),
            make_brand("Chromium", &cm, &cf),
            make_brand("Not?A_Brand", "99", "99.0.0.0"),
        ]
    } else if let Some((m, f)) = chromium_ver {
        vec![
            make_brand("Chromium", &m, &f),
            make_brand("Not?A_Brand", "99", "99.0.0.0"),
        ]
    } else {
        let js_vendor = if find_token_after(ua, "Safari/").is_some() {
            "Apple Computer, Inc."
        } else {
            ""
        };
        return BrowserEngineInfo {
            send_client_hints: false,
            brands: Vec::new(),
            full_version: String::new(),
            js_vendor,
        };
    };

    let full_version = brands
        .first()
        .map(|b| b.full_version.clone())
        .unwrap_or_default();
    BrowserEngineInfo {
        send_client_hints: true,
        brands,
        full_version,
        js_vendor: "Google Inc.",
    }
}

fn build_default_mobile_resolution(major: &str) -> UserAgentResolution {
    let brands = default_chrome_brands(major);
    let sec_ch_ua = format_sec_ch_ua(&brands);
    UserAgentResolution {
        user_agent: format!(
            "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/{major}.0.0.0 Mobile Safari/537.36"
        ),
        sec_ch_ua_mobile: "?1".to_string(),
        sec_ch_ua_platform: "\"Android\"".to_string(),
        sec_ch_ua,
        send_client_hints: true,
        brands,
        full_version: format!("{major}.0.0.0"),
        platform: "Android".to_string(),
        platform_version: String::new(),
        architecture: String::new(),
        model: String::new(),
        is_mobile: true,
        bitness: 0,
        wow64: false,
        needs_js_sync: false,
        js_platform: String::new(),
        js_vendor: "Google Inc.".to_string(),
        js_max_touch_points: 5,
        hide_user_agent_data: false,
    }
}

fn build_builtin_desktop_resolution(major: &str) -> UserAgentResolution {
    let brands = default_chrome_brands(major);
    let sec_ch_ua = format_sec_ch_ua(&brands);
    UserAgentResolution {
        user_agent: format!(
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/{major}.0.0.0 Safari/537.36"
        ),
        sec_ch_ua_mobile: "?0".to_string(),
        sec_ch_ua_platform: "\"Linux\"".to_string(),
        sec_ch_ua,
        send_client_hints: true,
        brands,
        full_version: format!("{major}.0.0.0"),
        platform: "Linux".to_string(),
        platform_version: "6.6.0".to_string(),
        architecture: "x86".to_string(),
        model: String::new(),
        is_mobile: false,
        bitness: 64,
        wow64: false,
        needs_js_sync: true,
        js_platform: "Linux x86_64".to_string(),
        js_vendor: "Google Inc.".to_string(),
        js_max_touch_points: 0,
        hide_user_agent_data: false,
    }
}

fn build_custom_resolution(ua: String, fallback_major: &str) -> UserAgentResolution {
    let os = parse_os_info(&ua);
    let engine = classify_browser_engine(&ua, os.platform, fallback_major);
    let hide_user_agent_data = !engine.send_client_hints;
    let (sec_ch_ua, sec_ch_ua_mobile, sec_ch_ua_platform) = if engine.send_client_hints {
        let ch_ua = format_sec_ch_ua(&engine.brands);
        let ch_mobile = if os.is_mobile { "?1" } else { "?0" }.to_string();
        let ch_platform = if os.platform.is_empty() {
            String::new()
        } else {
            format!("\"{}\"", os.platform)
        };
        (ch_ua, ch_mobile, ch_platform)
    } else {
        (String::new(), String::new(), String::new())
    };
    let needs_js_sync = !(engine.send_client_hints
        && os.platform == "Android"
        && os.is_mobile
        && !hide_user_agent_data);

    UserAgentResolution {
        user_agent: ua,
        sec_ch_ua_mobile,
        sec_ch_ua_platform,
        sec_ch_ua,
        send_client_hints: engine.send_client_hints,
        brands: engine.brands,
        full_version: engine.full_version,
        platform: os.platform.to_string(),
        platform_version: os.platform_version,
        architecture: os.architecture.to_string(),
        model: String::new(),
        is_mobile: os.is_mobile,
        bitness: os.bitness,
        wow64: os.wow64,
        needs_js_sync,
        js_platform: os.js_platform.to_string(),
        js_vendor: engine.js_vendor.to_string(),
        js_max_touch_points: os.js_max_touch_points,
        hide_user_agent_data,
    }
}

/// Resolves `User-Agent`, structured Client Hints metadata, and adaptive JS sync directives with desktop mode support.
#[uniffi::export]
pub fn resolve_user_agent_with_mode(
    chrome_major_version: String,
    setting_value: Option<String>,
    desktop_mode: bool,
) -> UserAgentResolution {
    let major = sanitize_major_version(&chrome_major_version);
    let normalized = setting_value
        .as_deref()
        .map(sanitize_header_value)
        .unwrap_or_default();
    let effective = if normalized.is_empty() {
        "mobile"
    } else {
        normalized.as_str()
    };

    match effective {
        "mobile" => {
            if desktop_mode {
                build_builtin_desktop_resolution(&major)
            } else {
                build_default_mobile_resolution(&major)
            }
        }
        "desktop" => build_builtin_desktop_resolution(&major),
        custom => {
            let expanded = sanitize_header_value(&custom.replace("{CHROME_MAJOR}", &major));
            if expanded.is_empty() {
                if desktop_mode {
                    build_builtin_desktop_resolution(&major)
                } else {
                    build_default_mobile_resolution(&major)
                }
            } else {
                let parsed = build_custom_resolution(expanded, &major);
                if desktop_mode && parsed.is_mobile {
                    build_builtin_desktop_resolution(&major)
                } else {
                    parsed
                }
            }
        }
    }
}

/// Resolves `User-Agent`, structured Client Hints metadata, and adaptive JS sync directives with `desktop_mode = false`.
#[uniffi::export]
pub fn resolve_user_agent(
    chrome_major_version: String,
    setting_value: Option<String>,
) -> UserAgentResolution {
    resolve_user_agent_with_mode(chrome_major_version, setting_value, false)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn resolve_user_agent_default_mobile_uses_ua_reduction_and_zero_js_sync() {
        let m = resolve_user_agent("".into(), None);
        assert_eq!(
            m.user_agent,
            "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        );
        assert!(m.send_client_hints);
        assert_eq!(m.sec_ch_ua_mobile, "?1");
        assert_eq!(m.sec_ch_ua_platform, "\"Android\"");
        assert_eq!(
            m.sec_ch_ua,
            "\"Google Chrome\";v=\"131\", \"Chromium\";v=\"131\", \"Not?A_Brand\";v=\"99\""
        );
        assert_eq!(m.brands.len(), 3);
        assert_eq!(m.full_version, "131.0.0.0");
        assert_eq!(m.platform, "Android");
        assert_eq!(m.platform_version, "");
        assert_eq!(m.architecture, "");
        assert_eq!(m.model, "");
        assert!(m.is_mobile);
        assert_eq!(m.bitness, 0);
        assert!(!m.wow64);
        assert!(!m.needs_js_sync);
        assert_eq!(m.js_platform, "");
        assert_eq!(m.js_vendor, "Google Inc.");
        assert_eq!(m.js_max_touch_points, 5);
        assert!(!m.hide_user_agent_data);

        // Leading digits extracted even when WebView version string has dots or CRLF injection
        let dirty = resolve_user_agent("134.0.6998.1\r\nX-Inject: 1".into(), Some("mobile".into()));
        assert!(dirty.user_agent.contains("Chrome/134.0.0.0 Mobile"));
        assert_eq!(dirty.full_version, "134.0.0.0");
        assert!(!dirty.user_agent.chars().any(|c| c.is_ascii_control()));

        // Non-digit chrome_major_version falls back to "131", blank setting falls back to mobile
        let fallback = resolve_user_agent("not-a-version".into(), Some("  \r\n\t ".into()));
        assert_eq!(fallback, m);
    }

    #[test]
    fn resolve_user_agent_desktop_and_desktop_mode_matrix() {
        let d = resolve_user_agent("135".into(), Some("desktop".into()));
        assert_eq!(
            d.user_agent,
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/135.0.0.0 Safari/537.36"
        );
        assert!(d.send_client_hints);
        assert!(!d.is_mobile);
        assert_eq!(d.platform, "Linux");
        assert_eq!(d.platform_version, "6.6.0");
        assert_eq!(d.architecture, "x86");
        assert_eq!(d.bitness, 64);
        assert!(d.needs_js_sync);
        assert_eq!(d.js_platform, "Linux x86_64");
        assert_eq!(d.js_vendor, "Google Inc.");
        assert_eq!(d.js_max_touch_points, 0);
        assert!(!d.hide_user_agent_data);

        // desktop_mode=true on mobile sentinel -> built-in desktop
        assert_eq!(
            resolve_user_agent_with_mode("135".into(), Some("mobile".into()), true),
            d
        );
        // desktop_mode=true on None or whitespace/control setting -> built-in desktop
        assert_eq!(resolve_user_agent_with_mode("135".into(), None, true), d);
        assert_eq!(
            resolve_user_agent_with_mode("135".into(), Some("\r\n ".into()), true),
            d
        );
        // desktop_mode=true on custom mobile UA -> built-in desktop override
        let mobile_custom = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 Mobile/15E148 Safari/604.1";
        assert_eq!(
            resolve_user_agent_with_mode("135".into(), Some(mobile_custom.into()), true),
            d
        );
        // desktop_mode=true on custom desktop UA (Firefox) -> preserved as Firefox
        let ff = "Mozilla/5.0 (X11; Linux x86_64; rv:136.0) Gecko/20100101 Firefox/136.0";
        let ff_desktop = resolve_user_agent_with_mode("135".into(), Some(ff.into()), true);
        assert_eq!(ff_desktop.user_agent, ff);
        assert!(!ff_desktop.send_client_hints);
    }

    #[test]
    fn resolve_user_agent_non_chromium_and_unknown_suppress_client_hints_and_hide_uadata() {
        let ff = resolve_user_agent(
            "135".into(),
            Some("Mozilla/5.0 (X11; Linux x86_64; rv:136.0) Gecko/20100101 Firefox/136.0".into()),
        );
        assert!(!ff.send_client_hints);
        assert!(ff.brands.is_empty());
        assert_eq!(ff.sec_ch_ua, "");
        assert_eq!(ff.sec_ch_ua_mobile, "");
        assert_eq!(ff.sec_ch_ua_platform, "");
        assert_eq!(ff.full_version, "");
        assert_eq!(ff.platform, "Linux");
        assert_eq!(ff.js_platform, "Linux x86_64");
        assert_eq!(ff.js_vendor, "");
        assert_eq!(ff.js_max_touch_points, 0);
        assert!(ff.needs_js_sync);
        assert!(ff.hide_user_agent_data);

        let safari = resolve_user_agent(
            "135".into(),
            Some("Mozilla/5.0 (Macintosh; Intel Mac OS X 14_7_1) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.1 Safari/605.1.15".into()),
        );
        assert!(!safari.send_client_hints);
        assert_eq!(safari.platform, "macOS");
        assert_eq!(safari.platform_version, "14.7.1");
        assert_eq!(safari.architecture, "x86");
        assert_eq!(safari.js_platform, "MacIntel");
        assert_eq!(safari.js_vendor, "Apple Computer, Inc.");
        assert!(safari.hide_user_agent_data);

        // iOS Chrome/Firefox/Edge & iPad/iPod suppress Client Hints (WebKit engine on iOS)
        let ios_chrome = resolve_user_agent(
            "135".into(),
            Some("Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) CriOS/135.0.0.0 Mobile/15E148 Safari/604.1".into()),
        );
        assert!(!ios_chrome.send_client_hints);
        assert_eq!(ios_chrome.platform, "iOS");
        assert!(ios_chrome.is_mobile);
        assert_eq!(ios_chrome.architecture, "arm");
        assert_eq!(ios_chrome.bitness, 64);
        assert_eq!(ios_chrome.js_platform, "iPhone");
        assert_eq!(ios_chrome.js_vendor, "Apple Computer, Inc.");
        assert_eq!(ios_chrome.js_max_touch_points, 5);
        assert!(ios_chrome.hide_user_agent_data);

        let ipad = resolve_user_agent_with_mode(
            "135".into(),
            Some("Mozilla/5.0 (iPad; CPU OS 18_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Mobile/15E148 Safari/604.1".into()),
            true,
        );
        assert!(!ipad.send_client_hints);
        assert_eq!(ipad.platform, "iOS");
        assert!(!ipad.is_mobile);
        assert_eq!(ipad.js_platform, "iPad");
        assert_eq!(ipad.js_vendor, "Apple Computer, Inc.");
        assert_eq!(ipad.js_max_touch_points, 5);
        assert!(ipad.hide_user_agent_data);

        let ipod_edgios = resolve_user_agent(
            "135".into(),
            Some("Mozilla/5.0 (iPod touch; CPU iPhone OS 15_0 like Mac OS X) AppleWebKit/605.1.15 EdgiOS/135.0 Mobile/15E148 Safari/605.1.15".into()),
        );
        assert!(!ipod_edgios.send_client_hints);
        assert_eq!(ipod_edgios.platform, "iOS");
        assert!(ipod_edgios.is_mobile);
        assert!(ipod_edgios.hide_user_agent_data);

        let bare_fxios = resolve_user_agent("135".into(), Some("Custom/1.0 FxiOS/136.0".into()));
        assert!(!bare_fxios.send_client_hints);
        assert!(bare_fxios.hide_user_agent_data);

        let bare_crios =
            resolve_user_agent("135".into(), Some("Custom/1.0 CriOS/135.0.0.0".into()));
        assert!(!bare_crios.send_client_hints);
        assert!(bare_crios.hide_user_agent_data);

        // Review Focus #1: unknown custom UA yields empty platform & full_version
        let bot = resolve_user_agent("135".into(), Some("MyCustomBot/1.0\0\x1f".into()));
        assert_eq!(bot.user_agent, "MyCustomBot/1.0");
        assert!(!bot.send_client_hints);
        assert_eq!(bot.platform, "");
        assert_eq!(bot.full_version, "");
        assert_eq!(bot.js_vendor, "");
        assert_eq!(bot.js_max_touch_points, 0);
        assert!(bot.needs_js_sync);
        assert!(bot.hide_user_agent_data);
    }

    #[test]
    fn resolve_user_agent_template_expansion_chromium_brands_and_platforms() {
        // {CHROME_MAJOR} template + Edge on Windows WOW64
        let edge = resolve_user_agent(
            "136".into(),
            Some("Mozilla/5.0 (Windows NT 10.0; WOW64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/{CHROME_MAJOR}.0.0.0 Safari/537.36 Edg/135.0.3179.54".into()),
        );
        assert!(edge.user_agent.contains("Chrome/136.0.0.0"));
        assert!(edge.send_client_hints);
        assert_eq!(edge.brands[0].brand, "Microsoft Edge");
        assert_eq!(edge.brands[0].major_version, "135");
        assert_eq!(edge.brands[0].full_version, "135.0.3179.54");
        assert_eq!(edge.brands[1].brand, "Chromium");
        assert_eq!(edge.brands[1].major_version, "136");
        assert_eq!(edge.brands[1].full_version, "136.0.0.0");
        assert_eq!(edge.full_version, "135.0.3179.54");
        assert_eq!(edge.platform, "Windows");
        assert_eq!(edge.platform_version, "15.0.0");
        assert!(edge.wow64);
        assert_eq!(edge.bitness, 64);
        assert_eq!(edge.js_platform, "Win32");

        // Windows 32-bit legacy NT 6.1
        let win32 = resolve_user_agent(
            "136".into(),
            Some(
                "Mozilla/5.0 (Windows NT 6.1) AppleWebKit/537.36 Chrome/109.0.0.0 Safari/537.36"
                    .into(),
            ),
        );
        assert_eq!(win32.platform, "Windows");
        assert_eq!(win32.platform_version, "");
        assert!(!win32.wow64);
        assert_eq!(win32.bitness, 32);

        // Opera on CrOS
        let opera = resolve_user_agent(
            "136".into(),
            Some("Mozilla/5.0 (X11; CrOS x86_64 14541.0.0) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36 OPR/116.0.0.0".into()),
        );
        assert!(opera.send_client_hints);
        assert_eq!(opera.brands[0].brand, "Opera");
        assert_eq!(opera.brands[0].major_version, "116");
        assert_eq!(opera.brands[1].major_version, "130");
        assert_eq!(opera.platform, "Chrome OS");
        assert_eq!(opera.architecture, "x86");
        assert_eq!(opera.bitness, 64);
        assert_eq!(opera.js_platform, "Linux x86_64");

        // Samsung Internet on Android 15 Mobile
        let samsung = resolve_user_agent(
            "136".into(),
            Some("Mozilla/5.0 (Linux; Android 15; SM-S928B) AppleWebKit/537.36 (KHTML, like Gecko) SamsungBrowser/27.0 Chrome/125.0.0.0 Mobile Safari/537.36".into()),
        );
        assert!(samsung.send_client_hints);
        assert_eq!(samsung.brands[0].brand, "Samsung Internet");
        assert_eq!(samsung.brands[0].major_version, "27");
        assert_eq!(samsung.brands[0].full_version, "27.0");
        assert_eq!(samsung.brands[1].major_version, "125");
        assert_eq!(samsung.platform, "Android");
        assert_eq!(samsung.platform_version, "15.0.0");
        assert!(samsung.is_mobile);
        assert!(!samsung.needs_js_sync);

        // Standalone Chromium without Chrome/ token + Linux aarch64
        let chromium = resolve_user_agent(
            "136".into(),
            Some("Mozilla/5.0 (X11; Linux aarch64) AppleWebKit/537.36 (KHTML, like Gecko) Chromium/132.0.6834.83 Safari/537.36".into()),
        );
        assert!(chromium.send_client_hints);
        assert_eq!(chromium.brands.len(), 2);
        assert_eq!(chromium.brands[0].brand, "Chromium");
        assert_eq!(chromium.brands[0].major_version, "132");
        assert_eq!(chromium.brands[1].brand, "Not?A_Brand");
        assert_eq!(chromium.full_version, "132.0.6834.83");
        assert_eq!(chromium.platform, "Linux");
        assert_eq!(chromium.architecture, "arm");
        assert_eq!(chromium.js_platform, "Linux aarch64");

        // Linux x86_64 with substring "arm" inside custom product name must stay x86; i686 is 32-bit
        let linux_32 = resolve_user_agent(
            "136".into(),
            Some("Mozilla/5.0 (X11; Linux i686) AppleWebKit/537.36 Chrome/130.0.0.0 Safari/537.36 PharmaExt/1.0".into()),
        );
        assert_eq!(linux_32.architecture, "x86");
        assert_eq!(linux_32.bitness, 32);
        assert_eq!(linux_32.js_platform, "Linux x86_64");

        // macOS Apple Silicon (no Intel)
        let mac_arm = resolve_user_agent(
            "136".into(),
            Some("Mozilla/5.0 (Macintosh; ARM Mac OS X 14_7) AppleWebKit/537.36 Chrome/134.0.0.0 Safari/537.36".into()),
        );
        assert_eq!(mac_arm.platform, "macOS");
        assert_eq!(mac_arm.platform_version, "14.7.0");
        assert_eq!(mac_arm.architecture, "arm");
        assert_eq!(mac_arm.js_platform, "MacIntel");

        // Android tablet (no "Mobile") -> is_mobile=false, needs_js_sync=true
        let tablet = resolve_user_agent(
            "136".into(),
            Some("Mozilla/5.0 (Linux; Android 14; Pixel Tablet) AppleWebKit/537.36 Chrome/135.0.0.0 Safari/537.36".into()),
        );
        assert!(!tablet.is_mobile);
        assert_eq!(tablet.sec_ch_ua_mobile, "?0");
        assert_eq!(tablet.platform, "Android");
        assert_eq!(tablet.platform_version, "14.0.0");
        assert_eq!(tablet.js_max_touch_points, 5);
        assert!(tablet.needs_js_sync);

        // Android Firefox mobile -> non-Chromium suppresses Client Hints and forces needs_js_sync=true
        let android_ff = resolve_user_agent(
            "136".into(),
            Some("Mozilla/5.0 (Android 15; Mobile; rv:136.0) Gecko/136.0 Firefox/136.0".into()),
        );
        assert!(!android_ff.send_client_hints);
        assert_eq!(android_ff.platform, "Android");
        assert_eq!(android_ff.platform_version, "15.0.0");
        assert!(android_ff.is_mobile);
        assert!(android_ff.needs_js_sync);
        assert!(android_ff.hide_user_agent_data);

        // Edge Android (EdgA/) with Chrome fallback version + CRLF control chars sanitized
        let edge_android = resolve_user_agent(
            "136".into(),
            Some("Mozilla/5.0 (Linux; Android 14; Pixel 8)\r\nAppleWebKit/537.36 Mobile Safari/537.36 EdgA/135.0.3179.54".into()),
        );
        assert!(!edge_android
            .user_agent
            .chars()
            .any(|c| c.is_ascii_control()));
        assert!(edge_android.send_client_hints);
        assert_eq!(edge_android.brands[0].brand, "Microsoft Edge");
        assert_eq!(edge_android.brands[0].major_version, "135");
        assert_eq!(edge_android.brands[1].major_version, "136");
        assert_eq!(edge_android.sec_ch_ua_platform, "\"Android\"");
        assert_eq!(edge_android.sec_ch_ua_mobile, "?1");
        assert!(!edge_android.needs_js_sync);

        // Android Chrome mobile custom preset matches native Android Chrome -> needs_js_sync == false
        let android_preset = resolve_user_agent(
            "136".into(),
            Some("Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/{CHROME_MAJOR}.0.0.0 Mobile Safari/537.36".into()),
        );
        assert!(android_preset.send_client_hints);
        assert!(!android_preset.needs_js_sync);
        assert_eq!(android_preset.brands[0].major_version, "136");
        assert!(!android_preset
            .user_agent
            .chars()
            .any(|c| c.is_ascii_control()));
    }
}
