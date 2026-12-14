//! The slice of `declarativeNetRequest` the Electron app applied through
//! `webRequest`, ported to Rust. `web/extension/lib/rules.ts` and
//! `web/desktop/src/dnr.ts` are the reference.
//!
//! Two sets of rules:
//!
//! - **Page rules** (`dynamic`): scoped to requests the site initiates, so the
//!   page's own YouTube, Googlevideo and lyric requests carry YouTube's Origin
//!   and get CORS headers back.
//! - **Own rules** (`session`): scoped to requests the app makes itself
//!   (`tabIds: [-1]`), which is what the bridge's `yt.fetch`, Spotify and
//!   Discord requests are. They are applied by `http.rs` before a request goes
//!   out, not by the proxy.

use std::collections::HashSet;

use http::header::{HeaderMap, HeaderName, HeaderValue};
use regex::Regex;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Operation {
    Set,
    Append,
    Remove,
}

#[derive(Debug, Clone)]
pub struct HeaderInfo {
    pub header: String,
    pub operation: Operation,
    pub value: Option<String>,
}

impl HeaderInfo {
    fn set(header: &str, value: &str) -> Self {
        Self {
            header: header.into(),
            operation: Operation::Set,
            value: Some(value.into()),
        }
    }

    fn remove(header: &str) -> Self {
        Self {
            header: header.into(),
            operation: Operation::Remove,
            value: None,
        }
    }
}

#[derive(Debug, Clone, Default)]
pub struct Condition {
    pub url_filter: Option<String>,
    pub resource_types: Option<Vec<String>>,
    pub tab_ids: Option<Vec<i64>>,
    pub initiator_domains: Option<Vec<String>>,
}

#[derive(Debug, Clone, Default)]
pub struct Action {
    pub request_headers: Vec<HeaderInfo>,
    pub response_headers: Vec<HeaderInfo>,
}

#[derive(Debug, Clone)]
pub struct Rule {
    pub id: u32,
    pub priority: i32,
    pub condition: Condition,
    pub action: Action,
}

#[derive(Debug, Clone)]
pub struct RequestContext {
    pub url: String,
    pub resource_type: String,
    /// The app's own request, as `tabIds: [-1]` means.
    pub own: bool,
    /// The hostname of the page that made it, for `initiatorDomains`.
    pub initiator: Option<String>,
}

#[derive(Debug, Clone)]
struct Compiled {
    rule: Rule,
    url: Option<Regex>,
}

/// `||host/path*part` → a regex over the whole URL (DNR's urlFilter syntax).
pub fn compile_url_filter(filter: &str) -> Regex {
    let mut source = String::new();
    let mut rest = filter;
    if let Some(tail) = rest.strip_prefix("||") {
        source.push_str("^[a-z][a-z0-9+.-]*://(?:[^/?#]*\\.)?");
        rest = tail;
    } else if let Some(tail) = rest.strip_prefix('|') {
        source.push('^');
        rest = tail;
    }
    let anchored_end = rest.ends_with('|');
    if anchored_end {
        rest = &rest[..rest.len() - 1];
    }
    for ch in rest.chars() {
        match ch {
            '*' => source.push_str(".*"),
            '^' => source.push_str("(?:[^a-zA-Z0-9_.%-]|$)"),
            _ => source.push_str(&regex::escape(&ch.to_string())),
        }
    }
    if anchored_end {
        source.push('$');
    }
    Regex::new(&format!("(?i){source}")).expect("a valid urlFilter regex")
}

fn compile(rule: Rule) -> Compiled {
    Compiled {
        url: rule.condition.url_filter.as_deref().map(compile_url_filter),
        rule,
    }
}

/// Every matching rule, highest priority first, session rules before dynamic
/// ones at equal priority (as the Electron engine did).
pub fn matching<'a>(engine: &'a RuleEngine, request: &RequestContext) -> Vec<&'a Rule> {
    let mut found = Vec::new();
    for compiled in engine.session.iter().chain(engine.dynamic.iter()) {
        let rule = &compiled.rule;
        if rule.action.request_headers.is_empty() && rule.action.response_headers.is_empty() {
            continue;
        }
        if let Some(url) = &compiled.url {
            if !url.is_match(&request.url) {
                continue;
            }
        }
        if let Some(types) = &rule.condition.resource_types {
            if !types.iter().any(|t| t == &request.resource_type) {
                continue;
            }
        }
        if let Some(tab_ids) = &rule.condition.tab_ids {
            if !(request.own && tab_ids.contains(&-1)) {
                continue;
            }
        }
        if let Some(domains) = &rule.condition.initiator_domains {
            let Some(host) = request.initiator.as_deref() else {
                continue;
            };
            if request.own || !domains.iter().any(|d| host == d || host.ends_with(&format!(".{d}"))) {
                continue;
            }
        }
        found.push(rule);
    }
    found.sort_by(|a, b| b.priority.cmp(&a.priority));
    found
}

/// Applies `infos` to `headers`, skipping headers a higher-priority rule already
/// changed: DNR lets the first one win.
pub fn apply(headers: &mut HeaderMap, infos: &[HeaderInfo], touched: &mut HashSet<String>) {
    for info in infos {
        let name = info.header.to_ascii_lowercase();
        if touched.contains(&name) {
            continue;
        }
        touched.insert(name.clone());
        let Ok(header_name) = HeaderName::from_bytes(info.header.as_bytes()) else {
            continue;
        };
        headers.remove(&header_name);
        if let Some(value) = &info.value {
            if info.operation != Operation::Remove {
                if let Ok(value) = HeaderValue::from_str(value) {
                    match info.operation {
                        Operation::Append => {
                            headers.append(header_name, value);
                        }
                        _ => {
                            headers.insert(header_name, value);
                        }
                    }
                }
            }
        }
    }
}

#[derive(Debug, Clone, Default)]
pub struct RuleEngine {
    pub session: Vec<Compiled>,
    pub dynamic: Vec<Compiled>,
}

impl RuleEngine {
    pub fn new() -> Self {
        Self {
            session: Vec::new(),
            dynamic: Vec::new(),
        }
    }

    pub fn install_session(&mut self, rules: Vec<Rule>) {
        let ids: HashSet<u32> = rules.iter().map(|r| r.id).collect();
        self.session.retain(|c| !ids.contains(&c.rule.id));
        self.session.extend(rules.into_iter().map(compile));
    }

    pub fn install_dynamic(&mut self, rules: Vec<Rule>) {
        let ids: HashSet<u32> = rules.iter().map(|r| r.id).collect();
        self.dynamic.retain(|c| !ids.contains(&c.rule.id));
        self.dynamic.extend(rules.into_iter().map(compile));
    }

    /// Request headers for a request, after every matching rule.
    pub fn request_headers(&self, request: &RequestContext) -> Vec<HeaderInfo> {
        let mut headers = HeaderMap::new();
        let mut touched = HashSet::new();
        for rule in matching(self, request) {
            apply(&mut headers, &rule.action.request_headers, &mut touched);
        }
        headers
            .iter()
            .map(|(name, value)| HeaderInfo {
                header: name.as_str().to_string(),
                operation: Operation::Set,
                value: value.to_str().ok().map(str::to_string),
            })
            .collect()
    }

    /// Response headers for a request, after every matching rule.
    pub fn response_headers(&self, request: &RequestContext) -> Vec<HeaderInfo> {
        let mut headers = HeaderMap::new();
        let mut touched = HashSet::new();
        for rule in matching(self, request) {
            apply(&mut headers, &rule.action.response_headers, &mut touched);
        }
        headers
            .iter()
            .map(|(name, value)| HeaderInfo {
                header: name.as_str().to_string(),
                operation: Operation::Set,
                value: value.to_str().ok().map(str::to_string),
            })
            .collect()
    }
}

// ---- The rules the extension installs ------------------------------------------------

const XHR: &[&str] = &["xmlhttprequest"];
const XHR_AND_MEDIA: &[&str] = &["xmlhttprequest", "media"];

fn types(values: &'static [&'static str]) -> Option<Vec<String>> {
    Some(values.iter().map(|s| s.to_string()).collect())
}

fn impersonate(origin: &str) -> Vec<HeaderInfo> {
    vec![
        HeaderInfo::set("Origin", origin),
        HeaderInfo::set("Referer", &format!("{origin}/")),
        HeaderInfo::set("X-Origin", origin),
    ]
}

/// Requests are anonymous (no credentials), so `*` is a valid answer for every
/// site origin.
fn cors_response() -> Vec<HeaderInfo> {
    vec![
        HeaderInfo::set("Access-Control-Allow-Origin", "*"),
        HeaderInfo::set("Access-Control-Expose-Headers", "*"),
    ]
}

/// Rule ids 1–99 are the page's; they are replaced on every startup.
pub fn youtube_rules(initiator_domains: Vec<String>) -> Vec<Rule> {
    let rule = |id: u32,
                url_filter: &str,
                request_headers: Option<Vec<HeaderInfo>>,
                resource_types: Option<Vec<String>>,
                priority: i32| Rule {
        id,
        priority,
        condition: Condition {
            url_filter: Some(url_filter.to_string()),
            initiator_domains: Some(initiator_domains.clone()),
            resource_types,
            tab_ids: None,
        },
        action: Action {
            request_headers: request_headers.unwrap_or_default(),
            response_headers: cors_response(),
        },
    };

    vec![
        rule(
            1,
            "||music.youtube.com/youtubei/",
            Some(impersonate("https://music.youtube.com")),
            types(XHR),
            1,
        ),
        rule(
            2,
            "||www.youtube.com/youtubei/",
            Some(impersonate("https://www.youtube.com")),
            types(XHR),
            1,
        ),
        rule(3, "||www.youtube.com/sw.js_data", None, types(XHR), 1),
        rule(4, "||www.youtube.com/iframe_api", None, types(XHR), 1),
        rule(5, "||www.youtube.com/s/player/", None, types(XHR), 1),
        rule(
            6,
            "||googlevideo.com/",
            Some(impersonate("https://www.youtube.com")),
            types(XHR_AND_MEDIA),
            1,
        ),
        // Direct URLs minted for VISIONOS are fetched with no Origin or Referer
        // at all, as InnerTubeX does on Android; a YouTube web Origin on them is
        // refused with 403 mid-track.
        rule(
            7,
            "||googlevideo.com/*c=VISIONOS",
            Some(vec![HeaderInfo::remove("Origin"), HeaderInfo::remove("Referer")]),
            types(XHR_AND_MEDIA),
            2,
        ),
    ]
}

/// The extension's own YouTube requests: dressed as YouTube's web clients.
/// Scoped to non-tab requests (`tabIds: [-1]`), so no page is affected.
pub fn extension_fetch_rules() -> Vec<Rule> {
    let own = |id: u32, host: &str, origin: &str| Rule {
        id,
        priority: 1,
        condition: Condition {
            url_filter: Some(format!("||{host}/")),
            tab_ids: Some(vec![-1]),
            resource_types: types(XHR),
            initiator_domains: None,
        },
        action: Action {
            request_headers: impersonate(origin).into_iter().take(2).collect(),
            response_headers: Vec::new(),
        },
    };
    vec![
        own(100, "www.youtube.com", "https://www.youtube.com"),
        own(101, "music.youtube.com", "https://music.youtube.com"),
        own(102, "s.youtube.com", "https://music.youtube.com"),
    ]
}

/// Spotify, as its own web player: the app's requests to the token,
/// client-token and Pathfinder hosts carry open.spotify.com's Origin and
/// Referer.
pub fn spotify_rules() -> Vec<Rule> {
    [
        "open.spotify.com",
        "api-partner.spotify.com",
        "clienttoken.spotify.com",
    ]
    .iter()
    .enumerate()
    .map(|(i, host)| Rule {
        id: 300 + i as u32,
        priority: 1,
        condition: Condition {
            url_filter: Some(format!("||{host}/")),
            tab_ids: Some(vec![-1]),
            resource_types: types(XHR),
            initiator_domains: None,
        },
        action: Action {
            request_headers: impersonate("https://open.spotify.com")
                .into_iter()
                .take(2)
                .collect(),
            response_headers: Vec::new(),
        },
    })
    .collect()
}

/// Discord's REST API, as its own web client sees it (the app's requests only).
pub fn discord_rules() -> Vec<Rule> {
    vec![Rule {
        id: 400,
        priority: 1,
        condition: Condition {
            url_filter: Some("||discord.com/api/".into()),
            tab_ids: Some(vec![-1]),
            resource_types: types(XHR),
            initiator_domains: None,
        },
        action: Action {
            request_headers: impersonate("https://discord.com")
                .into_iter()
                .take(2)
                .collect(),
            response_headers: Vec::new(),
        },
    }]
}

/// Apple's catalogue search reads an Origin and Referer the page can't set.
pub fn lyric_rules() -> Vec<Rule> {
    vec![Rule {
        id: 200,
        priority: 1,
        condition: Condition {
            url_filter: Some("||amp-api.music.apple.com/".into()),
            tab_ids: Some(vec![-1]),
            resource_types: types(XHR),
            initiator_domains: None,
        },
        action: Action {
            request_headers: vec![
                HeaderInfo::set("Origin", "https://music.apple.com"),
                HeaderInfo::set("Referer", "https://music.apple.com/"),
            ],
            response_headers: Vec::new(),
        },
    }]
}

/// The engine the proxy uses for page requests.
pub fn page_engine(app_hosts: Vec<String>) -> RuleEngine {
    let mut engine = RuleEngine::new();
    engine.install_dynamic(youtube_rules(app_hosts));
    engine
}

/// The engine the app's own requests use.
pub fn own_engine() -> RuleEngine {
    let mut engine = RuleEngine::new();
    engine.install_session(extension_fetch_rules());
    engine.install_session(spotify_rules());
    engine.install_session(discord_rules());
    engine.install_session(lyric_rules());
    engine
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn url_filter_anchors_a_domain() {
        let re = compile_url_filter("||music.youtube.com/youtubei/");
        assert!(re.is_match("https://music.youtube.com/youtubei/v1/browse"));
        assert!(!re.is_match("https://www.youtube.com/youtubei/v1/browse"));
    }

    #[test]
    fn visionos_rule_outranks_the_origin_rule() {
        let mut engine = RuleEngine::new();
        engine.install_dynamic(youtube_rules(vec!["127.0.0.1".into()]));
        let request = RequestContext {
            url: "https://rr1.googlevideo.com/videoplayback?c=VISIONOS".into(),
            resource_type: "media".into(),
            own: false,
            initiator: Some("127.0.0.1".into()),
        };
        let headers = engine.request_headers(&request);
        assert!(
            headers.iter().all(|h| h.header != "Origin" && h.header != "Referer"),
            "the VISIONOS rule removes Origin and Referer"
        );
    }

    #[test]
    fn session_rules_only_match_own_requests() {
        let mut engine = RuleEngine::new();
        engine.install_session(extension_fetch_rules());
        let request = RequestContext {
            url: "https://www.youtube.com/youtubei/v1/player".into(),
            resource_type: "xmlhttprequest".into(),
            own: false,
            initiator: Some("127.0.0.1".into()),
        };
        assert!(engine.request_headers(&request).is_empty());
    }

    #[test]
    fn first_rule_wins_for_a_header() {
        let mut headers = HeaderMap::new();
        let mut touched = HashSet::new();
        apply(
            &mut headers,
            &[
                HeaderInfo::set("Origin", "https://music.youtube.com"),
                HeaderInfo::set("Origin", "https://www.youtube.com"),
            ],
            &mut touched,
        );
        assert_eq!(
            headers.get("Origin").and_then(|v| v.to_str().ok()),
            Some("https://music.youtube.com")
        );
    }
}
