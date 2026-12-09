//! The app's own HTTP client, with the extension's own header rules applied.
//!
//! The Electron app made these requests through Chromium's session, where
//! `webRequest` applied the session rules (`tabIds: [-1]`). Here the same rules
//! are applied to the headers before the request leaves, and cookies are read
//! from the webview's jar and sent explicitly.

use std::collections::HashMap;
use std::time::Duration;

use base64::Engine;
use http::header::{self, HeaderMap, HeaderName, HeaderValue};
use serde::Serialize;
use tauri::Manager;

use crate::error::{BridgeError, BridgeResult};
use crate::proxy::rules::{self, RequestContext, RuleEngine};

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct HttpResponse {
    pub status: u16,
    pub headers: HashMap<String, String>,
    pub body: String,
    pub body_encoding: String,
    /// The final URL after redirects.
    pub url: String,
}

/// The site and the bridge's requests saw Chromium's user agent in the Electron
/// build (`app.userAgentFallback`, browserShim.ts's `chromeUserAgent`); the
/// webview and Rust's clients present the same, so YouTube's Innertube,
/// Spotify's and Discord's APIs see the client the app says it is. Sign-in
/// windows keep the webview's own agent, exactly as Electron's did.
pub fn chrome_user_agent() -> String {
    let platform = if cfg!(target_os = "windows") {
        "Windows NT 10.0; Win64; x64"
    } else if cfg!(target_os = "macos") {
        "Macintosh; Intel Mac OS X 10_15_7"
    } else {
        "X11; Linux x86_64"
    };
    format!("Mozilla/5.0 ({platform}) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/142.0.0.0 Safari/537.36")
}

pub struct Http {
    client: reqwest::Client,
    engine: RuleEngine,
}

impl Default for Http {
    fn default() -> Self {
        Self::new()
    }
}

impl Http {
    pub fn new() -> Self {
        let mut headers = HeaderMap::new();
        if let Ok(value) = HeaderValue::from_str(&chrome_user_agent()) {
            headers.insert(header::USER_AGENT, value);
        }
        let client = reqwest::Client::builder()
            .connect_timeout(Duration::from_secs(20))
            .redirect(reqwest::redirect::Policy::limited(10))
            .default_headers(headers)
            .build()
            .expect("a reqwest client");
        Self {
            client,
            engine: rules::own_engine(),
        }
    }

    /// A request with the session rules' headers (YouTube's, Spotify's or
    /// Discord's Origin and Referer, Apple's for lyrics) already applied.
    pub fn request(
        &self,
        method: reqwest::Method,
        url: &str,
        headers: &HeaderMap,
        body: Option<Vec<u8>>,
    ) -> reqwest::RequestBuilder {
        let mut out = headers.clone();
        let context = RequestContext {
            url: url.to_string(),
            resource_type: "xmlhttprequest".into(),
            own: true,
            initiator: None,
        };
        let mut touched = std::collections::HashSet::new();
        for rule in rules::matching(&self.engine, &context) {
            rules::apply(&mut out, &rule.action.request_headers, &mut touched);
        }
        let mut request = self.client.request(method, url).headers(out);
        if let Some(body) = body {
            request = request.body(body);
        }
        request
    }

    /// Reads a response into the bridge's serialisable shape.
    pub async fn read(&self, response: reqwest::Response) -> Result<HttpResponse, reqwest::Error> {
        let status = response.status().as_u16();
        let url = response.url().to_string();
        let headers = response
            .headers()
            .iter()
            .map(|(name, value)| {
                (
                    name.as_str().to_string(),
                    value.to_str().unwrap_or_default().to_string(),
                )
            })
            .collect::<HashMap<_, _>>();
        let content_type = headers
            .get("content-type")
            .cloned()
            .unwrap_or_default();
        let textual = is_textual(&content_type);
        let bytes = response.bytes().await?;
        let (body, body_encoding) = if textual {
            (String::from_utf8_lossy(&bytes).into_owned(), "text")
        } else {
            (
                base64::engine::general_purpose::STANDARD.encode(&bytes),
                "base64",
            )
        };
        Ok(HttpResponse {
            status,
            headers,
            body,
            body_encoding: body_encoding.to_string(),
            url,
        })
    }
}

fn is_textual(content_type: &str) -> bool {
    let kind = content_type
        .split(';')
        .next()
        .unwrap_or(content_type)
        .trim()
        .to_ascii_lowercase();
    kind.is_empty()
        || kind.contains("json")
        || kind.contains("text")
        || kind.contains("javascript")
        || kind.contains("xml")
        || kind.contains("html")
        || kind.contains("form-urlencoded")
}

/// Builds a header map from the bridge's string pairs, dropping invalid ones.
pub fn header_map(headers: &HashMap<String, String>) -> HeaderMap {
    let mut out = HeaderMap::new();
    for (name, value) in headers {
        if let (Ok(name), Ok(value)) = (
            HeaderName::from_bytes(name.as_bytes()),
            HeaderValue::from_str(value),
        ) {
            out.insert(name, value);
        }
    }
    out
}

/// Decodes a base64 request body.
pub fn decode_body(body: &str, encoding: &str) -> Vec<u8> {
    if encoding == "base64" {
        base64::engine::general_purpose::STANDARD
            .decode(body)
            .unwrap_or_default()
    } else {
        body.as_bytes().to_vec()
    }
}

/// Reads one cookie from the webview's jar, including httpOnly cookies.
pub async fn cookie(
    app: &tauri::AppHandle,
    url: &str,
    name: &str,
) -> Option<String> {
    let parsed = url::Url::parse(url).ok()?;
    let webview = app
        .get_webview_window("main")
        .or_else(|| app.webview_windows().into_values().next())?;
    let cookies = webview.cookies_for_url(parsed).ok()?;
    cookies
        .into_iter()
        .find(|cookie| cookie.name() == name && !cookie.value().is_empty())
        .map(|cookie| cookie.value().to_string())
}

/// Every cookie for a URL, as a `Cookie` header value.
pub async fn cookie_header(app: &tauri::AppHandle, url: &str) -> Option<String> {
    let parsed = url::Url::parse(url).ok()?;
    let webview = app
        .get_webview_window("main")
        .or_else(|| app.webview_windows().into_values().next())?;
    let cookies = webview.cookies_for_url(parsed).ok()?;
    let value = cookies
        .iter()
        .map(|cookie| format!("{}={}", cookie.name(), cookie.value()))
        .collect::<Vec<_>>()
        .join("; ");
    if value.is_empty() {
        None
    } else {
        Some(value)
    }
}

/// Waits for a request with a deadline, mapping a timeout to a `network` error.
pub async fn send_with_timeout(
    request: reqwest::RequestBuilder,
    timeout: Duration,
) -> BridgeResult<reqwest::Response> {
    match tokio::time::timeout(timeout, request.send()).await {
        Ok(Ok(response)) => Ok(response),
        Ok(Err(error)) => Err(error.into()),
        Err(_) => Err(BridgeError::network("The request didn't answer in time")),
    }
}
