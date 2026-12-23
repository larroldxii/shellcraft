//! Pictures from web links. A link can be:
//! - the picture itself (`https://…/photo.jpg`),
//! - a web page that shows one: most sites name their main picture for link previews
//!   (`og:image`, `twitter:image`), and that's the one downloaded,
//! - an image-search result that carries the picture's address (Google's `imgurl`, Bing's `mediaurl`),
//! - a `data:` URL (what a browser copies for some pictures).
//!
//! Everything is checked to be a picture this app can open before it's used.

use std::io::Read;
use std::path::PathBuf;
use std::time::Duration;

use anyhow::{anyhow, bail, Result};
use base64::engine::{general_purpose, DecodePaddingMode, GeneralPurpose, GeneralPurposeConfig};
use base64::{alphabet, Engine};
use reqwest::blocking::Client;
use reqwest::header::{HeaderMap, HeaderValue, ACCEPT, CONTENT_TYPE};
use reqwest::Url;

use crate::images;

/// Bigger downloads are refused (a 50-megapixel JPEG is about 20 MB).
pub const MAX_BYTES: u64 = 60 * 1024 * 1024;
/// How much of a web page is searched for its picture.
const MAX_PAGE: usize = 3 * 1024 * 1024;
/// Longest layer name taken from a page title or file name.
const MAX_NAME: usize = 60;

pub struct Fetched {
    pub bytes: Vec<u8>,
    /// A name for the layer: the page's title, or the picture's file name.
    pub name: String,
    /// Where the picture was finally downloaded from.
    pub source: String,
}

/// Download the picture a link points to (see the module notes for what a link can be).
pub fn fetch(link: &str) -> Result<Fetched> {
    let link = clean(link);
    if link.is_empty() {
        bail!("Paste a link to a picture first");
    }
    if link.get(..5).is_some_and(|p| p.eq_ignore_ascii_case("data:")) {
        return data_url(&link);
    }
    let url = parse(&link)?;
    let url = unwrap_search(&url).unwrap_or(url);
    let client = client()?;
    let got = get(&client, &url)?;
    if images::probe(&got.bytes).is_ok() {
        return Ok(Fetched { name: name_from_url(&got.at), source: got.at.to_string(), bytes: got.bytes });
    }
    if !is_html(&got.kind, &got.bytes) {
        return Err(not_picture(&got.kind, &got.bytes));
    }
    // A web page: download the picture it names.
    let page = String::from_utf8_lossy(&got.bytes[..got.bytes.len().min(MAX_PAGE)]).into_owned();
    let found = page_images(&page, &got.at);
    if found.is_empty() {
        bail!("That page doesn't name a picture. Open the picture itself (right-click it › Copy image address) and use that link");
    }
    let title = page_title(&page);
    let mut last = None;
    for img in found.iter().take(3) {
        match get(&client, img) {
            Ok(g) if images::probe(&g.bytes).is_ok() => {
                let name = title.clone().unwrap_or_else(|| name_from_url(&g.at));
                return Ok(Fetched { name, source: g.at.to_string(), bytes: g.bytes });
            }
            Ok(g) => last = Some(not_picture(&g.kind, &g.bytes)),
            Err(e) => last = Some(e),
        }
    }
    Err(last.unwrap_or_else(|| anyhow!("That page's picture couldn't be downloaded")))
}

/// A file on this computer, if `s` is a path or a `file:` URL to one (a pasted "Copy as path").
pub fn local_file(s: &str) -> Option<PathBuf> {
    let s = clean(s);
    let p = if s.get(..5).is_some_and(|p| p.eq_ignore_ascii_case("file:")) {
        Url::parse(&s).ok()?.to_file_path().ok()?
    } else {
        PathBuf::from(&s)
    };
    (p.is_absolute() && p.is_file()).then_some(p)
}

// ---------- the link ----------

/// The first real line, without the quotes or angle brackets it may have been copied with.
fn clean(s: &str) -> String {
    let line = s.lines().map(str::trim).find(|l| !l.is_empty() && !l.starts_with('#')).unwrap_or("");
    line.trim_matches(|c| c == '"' || c == '\'' || c == '<' || c == '>').trim().to_string()
}

fn parse(link: &str) -> Result<Url> {
    let full = if link.contains("://") {
        link.to_string()
    } else if let Some(rest) = link.strip_prefix("//") {
        format!("https://{rest}")
    } else {
        format!("https://{link}") // "example.com/cat.jpg"
    };
    let bad = || anyhow!("That doesn't look like a web link (it should start with https://)");
    let url = Url::parse(&full).map_err(|_| bad())?;
    if !matches!(url.scheme(), "http" | "https") {
        bail!("Only web links (http or https) can be added, not {}: links", url.scheme());
    }
    match url.host_str() {
        Some(h) if h.contains('.') || h.contains(':') || h == "localhost" => Ok(url),
        _ => Err(bad()),
    }
}

/// An image-search result page carries the picture's own address: use that instead.
fn unwrap_search(url: &Url) -> Option<Url> {
    let host = url.host_str()?.to_ascii_lowercase();
    let mut keys = vec!["imgurl", "mediaurl", "img_url", "iai"];
    if host.contains("google.") && url.path() == "/url" {
        keys.extend(["url", "q"]);
    }
    url.query_pairs()
        .filter(|(k, _)| keys.contains(&k.as_ref()))
        .filter_map(|(_, v)| Url::parse(&v).ok())
        .find(|u| matches!(u.scheme(), "http" | "https"))
}

fn data_url(link: &str) -> Result<Fetched> {
    let (head, body) = link[5..].split_once(',').ok_or_else(|| anyhow!("That data: link is incomplete"))?;
    let bytes = if head.to_ascii_lowercase().ends_with(";base64") {
        let text: String = percent_decode(body.as_bytes()).into_iter().map(char::from).filter(|c| !c.is_whitespace()).collect();
        let lenient = GeneralPurpose::new(&alphabet::STANDARD, GeneralPurposeConfig::new().with_decode_padding_mode(DecodePaddingMode::Indifferent));
        lenient
            .decode(text.trim_end_matches('='))
            .or_else(|_| general_purpose::URL_SAFE_NO_PAD.decode(text.trim_end_matches('=')))
            .map_err(|_| anyhow!("That data: link is damaged"))?
    } else {
        percent_decode(body.as_bytes())
    };
    if bytes.len() as u64 > MAX_BYTES {
        bail!("That picture is too large (over {} MB)", MAX_BYTES >> 20);
    }
    if images::probe(&bytes).is_err() {
        return Err(not_picture(head.split(';').next().unwrap_or(""), &bytes));
    }
    Ok(Fetched { bytes, name: "Pasted picture".into(), source: String::new() })
}

// ---------- downloading ----------

fn client() -> Result<Client> {
    let mut headers = HeaderMap::new();
    // No AVIF or HEIC: some image hosts pick the format from this, and those can't be opened here.
    headers.insert(
        ACCEPT,
        HeaderValue::from_static("image/png,image/jpeg,image/webp,image/gif,image/bmp,image/tiff,image/*;q=0.8,text/html;q=0.7,*/*;q=0.5"),
    );
    Ok(Client::builder()
        .user_agent(concat!("Shellcraft/", env!("CARGO_PKG_VERSION"), " (+https://github.com/larroldxii/shellcraft)"))
        .default_headers(headers)
        .connect_timeout(Duration::from_secs(20))
        .timeout(Duration::from_secs(120))
        .build()?)
}

struct Got {
    bytes: Vec<u8>,
    /// Content-Type, lower case ("" if none).
    kind: String,
    /// The address after redirects.
    at: Url,
}

fn get(client: &Client, url: &Url) -> Result<Got> {
    let host = url.host_str().unwrap_or("The site").trim_start_matches("www.").to_string();
    let resp = client.get(url.clone()).send().map_err(|e| net_error(&e, &host))?;
    let status = resp.status();
    if !status.is_success() {
        let reason = status.canonical_reason().map(|r| format!(" {r}")).unwrap_or_default();
        let hint = match status.as_u16() {
            401 | 403 => ". The site doesn't let apps download it: save the picture from your browser and add the file instead",
            404 | 410 => ". The link may be old or mistyped",
            429 => ". Too many requests: try again in a minute",
            _ => "",
        };
        bail!("{host} answered {}{reason}{hint}", status.as_u16());
    }
    if resp.content_length().is_some_and(|n| n > MAX_BYTES) {
        bail!("That picture is too large (over {} MB)", MAX_BYTES >> 20);
    }
    let at = resp.url().clone();
    let kind = resp.headers().get(CONTENT_TYPE).and_then(|v| v.to_str().ok()).unwrap_or("").to_ascii_lowercase();
    let mut bytes = Vec::new();
    resp.take(MAX_BYTES + 1).read_to_end(&mut bytes).map_err(|e| anyhow!("The download from {host} broke off ({e})"))?;
    if bytes.len() as u64 > MAX_BYTES {
        bail!("That picture is too large (over {} MB)", MAX_BYTES >> 20);
    }
    Ok(Got { bytes, kind, at })
}

fn net_error(e: &reqwest::Error, host: &str) -> anyhow::Error {
    if e.is_timeout() {
        return anyhow!("{host} took too long to answer");
    }
    if e.is_connect() {
        return anyhow!("Couldn't reach {host}. Check the link and the internet connection");
    }
    if e.is_redirect() {
        return anyhow!("{host} kept redirecting the link");
    }
    // The innermost cause says the most ("dns error", "certificate expired"…).
    let mut cause: &dyn std::error::Error = e;
    while let Some(next) = cause.source() {
        cause = next;
    }
    anyhow!("Couldn't download from {host} ({cause})")
}

fn not_picture(kind: &str, bytes: &[u8]) -> anyhow::Error {
    let kind = kind.split(';').next().unwrap_or("").trim();
    let brand = bytes.get(4..12).unwrap_or(&[]);
    if kind == "image/svg+xml" || String::from_utf8_lossy(&bytes[..bytes.len().min(512)]).contains("<svg") {
        return anyhow!("SVG drawings can't be added: use a PNG or JPEG version");
    }
    if kind == "image/avif" || brand == b"ftypavif" || brand == b"ftypavis" {
        return anyhow!("AVIF pictures can't be opened: use a PNG, JPEG or WebP version");
    }
    if kind == "image/heic" || kind == "image/heif" || [b"ftypheic", b"ftypheix", b"ftypmif1"].iter().any(|b| brand == *b) {
        return anyhow!("HEIC pictures can't be opened: use a PNG or JPEG version");
    }
    if kind.starts_with("image/") {
        return anyhow!("That {kind} picture can't be opened (use PNG, JPEG, WebP, BMP, GIF or TIFF)");
    }
    if kind.is_empty() {
        anyhow!("That link isn't a picture")
    } else {
        anyhow!("That link isn't a picture (it's {kind})")
    }
}

// ---------- web pages ----------

fn is_html(kind: &str, bytes: &[u8]) -> bool {
    if kind.contains("html") {
        return true;
    }
    let head = String::from_utf8_lossy(&bytes[..bytes.len().min(1024)]).to_ascii_lowercase();
    let head = head.trim_start_matches('\u{feff}').trim_start();
    head.starts_with("<!doctype html") || head.starts_with("<html") || head.contains("<head")
}

/// The pictures a page names for link previews, best first.
fn page_images(page: &str, base: &Url) -> Vec<Url> {
    let mut found: Vec<(u8, Url)> = Vec::new();
    let mut push = |rank: u8, value: &str| {
        if let Ok(u) = base.join(unescape(value).trim()) {
            if matches!(u.scheme(), "http" | "https") && !found.iter().any(|(_, f)| *f == u) {
                found.push((rank, u));
            }
        }
    };
    for tag in tags(page, "meta") {
        let a = attrs(tag);
        let key = ["property", "name", "itemprop"].iter().find_map(|k| attr(&a, k)).unwrap_or("").to_ascii_lowercase();
        let rank = match key.as_str() {
            "og:image:secure_url" => 0,
            "og:image" | "og:image:url" => 1,
            "twitter:image" | "twitter:image:src" => 2,
            "image" | "thumbnailurl" => 3,
            _ => continue,
        };
        if let Some(c) = attr(&a, "content").filter(|c| !c.trim().is_empty()) {
            push(rank, c);
        }
    }
    for tag in tags(page, "link") {
        let a = attrs(tag);
        if attr(&a, "rel").is_some_and(|r| r.eq_ignore_ascii_case("image_src")) {
            if let Some(h) = attr(&a, "href") {
                push(4, h);
            }
        }
    }
    found.sort_by_key(|(r, _)| *r);
    found.into_iter().map(|(_, u)| u).collect()
}

/// The page's title (`og:title`, else `<title>`), shortened, for the layer's name.
fn page_title(page: &str) -> Option<String> {
    let og = tags(page, "meta").find_map(|t| {
        let a = attrs(t);
        let key = attr(&a, "property").or_else(|| attr(&a, "name"))?;
        key.eq_ignore_ascii_case("og:title").then(|| attr(&a, "content").map(str::to_string)).flatten()
    });
    let title = og.or_else(|| {
        let lower = page.to_ascii_lowercase();
        let s = lower.find("<title")?;
        let s = s + lower[s..].find('>')? + 1;
        let e = s + lower[s..].find("</title")?;
        Some(page[s..e].to_string())
    })?;
    let t = unescape(&title).split_whitespace().collect::<Vec<_>>().join(" ");
    (!t.is_empty()).then(|| shorten(&t))
}

/// Each `<name …>` tag's inside (attributes), case-insensitively.
fn tags<'a>(page: &'a str, name: &'a str) -> impl Iterator<Item = &'a str> + 'a {
    // ASCII lower-casing keeps every byte where it was, so positions in `lower` fit `page`.
    let lower = page.to_ascii_lowercase();
    let open = format!("<{name}");
    let mut spans = Vec::new();
    let mut at = 0;
    while let Some(i) = lower[at..].find(&open) {
        let s = at + i + open.len();
        let next = lower.as_bytes().get(s).copied().unwrap_or(b'>');
        let Some(len) = lower[s..].find('>') else { break };
        if next.is_ascii_whitespace() || next == b'/' {
            spans.push((s, s + len));
        }
        at = s + len;
    }
    spans.into_iter().map(move |(s, e)| &page[s..e])
}

/// A tag's attributes as (lower-case name, value).
fn attrs(tag: &str) -> Vec<(String, &str)> {
    let b = tag.as_bytes();
    let mut out = Vec::new();
    let mut i = 0;
    while i < b.len() {
        while i < b.len() && (b[i].is_ascii_whitespace() || b[i] == b'/') {
            i += 1;
        }
        let s = i;
        while i < b.len() && !b[i].is_ascii_whitespace() && b[i] != b'=' && b[i] != b'/' {
            i += 1;
        }
        let name = tag[s..i].to_ascii_lowercase();
        while i < b.len() && b[i].is_ascii_whitespace() {
            i += 1;
        }
        let mut value = "";
        if i < b.len() && b[i] == b'=' {
            i += 1;
            while i < b.len() && b[i].is_ascii_whitespace() {
                i += 1;
            }
            if i < b.len() && (b[i] == b'"' || b[i] == b'\'') {
                let q = b[i];
                let s = i + 1;
                i = s;
                while i < b.len() && b[i] != q {
                    i += 1;
                }
                value = &tag[s..i];
                i += 1;
            } else {
                let s = i;
                while i < b.len() && !b[i].is_ascii_whitespace() {
                    i += 1;
                }
                value = &tag[s..i];
            }
        }
        if name.is_empty() {
            i += 1; // a stray character: step over it
        } else {
            out.push((name, value));
        }
    }
    out
}

fn attr<'a>(attrs: &[(String, &'a str)], name: &str) -> Option<&'a str> {
    attrs.iter().find(|(n, _)| n == name).map(|(_, v)| *v)
}

/// HTML character references (`&amp;`, `&#39;`, `&#x2F;`…) in attribute values and titles.
fn unescape(s: &str) -> String {
    if !s.contains('&') {
        return s.to_string();
    }
    let mut out = String::with_capacity(s.len());
    let mut rest = s;
    while let Some(i) = rest.find('&') {
        out.push_str(&rest[..i]);
        rest = &rest[i..];
        let end = rest.bytes().take(12).position(|b| b == b';');
        let decoded = end.and_then(|e| {
            let name = &rest[1..e];
            let c = match name {
                "amp" => Some('&'),
                "lt" => Some('<'),
                "gt" => Some('>'),
                "quot" => Some('"'),
                "apos" => Some('\''),
                "nbsp" => Some(' '),
                _ if name.starts_with("#x") || name.starts_with("#X") => u32::from_str_radix(&name[2..], 16).ok().and_then(char::from_u32),
                _ if name.starts_with('#') => name[1..].parse().ok().and_then(char::from_u32),
                _ => None,
            };
            c.map(|c| (c, e + 1))
        });
        match decoded {
            Some((c, len)) => {
                out.push(c);
                rest = &rest[len..];
            }
            None => {
                out.push('&');
                rest = &rest[1..];
            }
        }
    }
    out.push_str(rest);
    out
}

// ---------- names ----------

/// The file's name without its extension ("cat" for …/cat.jpg?w=800), else the site's name.
fn name_from_url(u: &Url) -> String {
    let file = u
        .path_segments()
        .and_then(|mut s| s.rfind(|p| !p.is_empty()).map(str::to_string))
        .map(|p| String::from_utf8_lossy(&percent_decode(p.as_bytes())).into_owned())
        .map(|p| match p.rfind('.') {
            Some(i) if i > 0 => p[..i].to_string(),
            _ => p,
        })
        .map(|p| p.trim().to_string())
        .filter(|p| !p.is_empty());
    let name = file.unwrap_or_else(|| u.host_str().unwrap_or("Picture").trim_start_matches("www.").to_string());
    shorten(&name)
}

fn shorten(s: &str) -> String {
    if s.chars().count() <= MAX_NAME {
        return s.to_string();
    }
    let cut: String = s.chars().take(MAX_NAME - 1).collect();
    format!("{}…", cut.trim_end())
}

fn percent_decode(b: &[u8]) -> Vec<u8> {
    let mut out = Vec::with_capacity(b.len());
    let mut i = 0;
    while i < b.len() {
        if b[i] == b'%' && i + 2 < b.len() {
            if let Ok(v) = u8::from_str_radix(std::str::from_utf8(&b[i + 1..i + 3]).unwrap_or("zz"), 16) {
                out.push(v);
                i += 3;
                continue;
            }
        }
        out.push(b[i]);
        i += 1;
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn finds_the_page_picture() {
        let page = r#"<html><head><title>A &amp; B</title>
            <meta property="og:title" content="Cat &#39;n&#x27; dog">
            <meta name=twitter:image content=/tw.png>
            <META PROPERTY='og:image' CONTENT='https://cdn.example.com/a.jpg?w=1&amp;h=2'/>
            <link rel="image_src" href="//img.example.com/b.png"></head></html>"#;
        let base = Url::parse("https://example.com/post/1").unwrap();
        let found: Vec<String> = page_images(page, &base).iter().map(|u| u.to_string()).collect();
        assert_eq!(found, ["https://cdn.example.com/a.jpg?w=1&h=2", "https://example.com/tw.png", "https://img.example.com/b.png"]);
        assert_eq!(page_title(page).as_deref(), Some("Cat 'n' dog"));
        assert_eq!(unescape("a & éééééééééééé &amp; b"), "a & éééééééééééé & b"); // accents right after a bare &
        assert_eq!(page_title("<title>\n  Just   a title </title>").as_deref(), Some("Just a title"));
    }

    #[test]
    fn links() {
        assert_eq!(parse("example.com/cat.jpg").unwrap().as_str(), "https://example.com/cat.jpg");
        assert!(parse("ftp://example.com/x.png").is_err());
        assert!(parse("hello there").is_err());
        let g = Url::parse("https://www.google.com/imgres?imgurl=https%3A%2F%2Fa.example%2Fx.png&imgrefurl=https%3A%2F%2Fb.example").unwrap();
        assert_eq!(unwrap_search(&g).unwrap().as_str(), "https://a.example/x.png");
        assert_eq!(clean("  <https://a.example/x.png>\n"), "https://a.example/x.png");
        assert_eq!(clean("# comment\r\nhttps://a.example/y.png\r\n"), "https://a.example/y.png");
        assert_eq!(name_from_url(&Url::parse("https://a.example/pics/My%20Cat.final.jpg?w=8").unwrap()), "My Cat.final");
        assert_eq!(name_from_url(&Url::parse("https://www.a.example/").unwrap()), "a.example");
    }

    #[test]
    fn data_links() {
        // A 1x1 PNG.
        let png = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==";
        let f = fetch(png).unwrap();
        assert_eq!(images::probe(&f.bytes).unwrap(), (1, 1));
        assert!(fetch("data:text/plain,hello").is_err());
    }
}
