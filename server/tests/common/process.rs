//! The real `erv` binary, run as a process of its own on a data folder made for the test.
#![allow(dead_code)]

use super::*;
pub use homebrew_server::testkit::TempDir;
pub use std::collections::BTreeMap;
use std::process::{Command, Stdio};
use std::time::{Duration, Instant};
use tokio::io::{AsyncReadExt, AsyncWriteExt};

pub const BIN: &str = env!("CARGO_BIN_EXE_erv");

pub fn cli(args: &[&str], stdin: Option<&str>) -> (bool, String) {
    let mut c = Command::new(BIN);
    c.args(args).stdin(Stdio::piped()).stdout(Stdio::piped()).stderr(Stdio::piped()).env_remove("ERV_DATA");
    let mut child = c.spawn().expect("run erv");
    if let Some(s) = stdin {
        use std::io::Write;
        child.stdin.take().unwrap().write_all(s.as_bytes()).unwrap();
    }
    drop(child.stdin.take());
    let out = child.wait_with_output().unwrap();
    (out.status.success(), format!("{}{}", String::from_utf8_lossy(&out.stdout), String::from_utf8_lossy(&out.stderr)))
}

pub struct Http {
    pub port: u16,
}

impl Http {
    pub async fn req(&self, method: &str, path: &str, bearer: Option<&str>, body: Option<&Value>) -> Result<(u16, Value), String> {
        let b = body.map(|b| b.to_string()).unwrap_or_default();
        self.send(method, path, bearer, body.map(|_| ("application/json", b.as_bytes()))).await
    }

    pub async fn upload(&self, path: &str, bearer: &str, bytes: &[u8]) -> Result<(u16, Value), String> {
        self.send("POST", path, Some(bearer), Some(("application/octet-stream", bytes))).await
    }

    pub async fn put(&self, path: &str, bearer: &str, bytes: &[u8]) -> Result<(u16, Value), String> {
        self.send("PUT", path, Some(bearer), Some(("application/octet-stream", bytes))).await
    }

    async fn send(&self, method: &str, path: &str, bearer: Option<&str>, body: Option<(&str, &[u8])>) -> Result<(u16, Value), String> {
        let mut s = tokio::time::timeout(Duration::from_secs(5), tokio::net::TcpStream::connect(("127.0.0.1", self.port))).await.map_err(|_| "timeout")?.map_err(|e| e.to_string())?;
        let len = body.map(|b| b.1.len()).unwrap_or(0);
        let mut head = format!("{method} {path} HTTP/1.1\r\nHost: 127.0.0.1:{}\r\nConnection: close\r\nContent-Length: {len}\r\n", self.port);
        if let Some((ct, _)) = body {
            head.push_str(&format!("Content-Type: {ct}\r\nOrigin: http://127.0.0.1:{}\r\n", self.port));
        }
        if let Some(t) = bearer {
            head.push_str(&format!("Authorization: Bearer {t}\r\n"));
        }
        head.push_str("\r\n");
        s.write_all(head.as_bytes()).await.map_err(|e| e.to_string())?;
        if let Some((_, b)) = body {
            s.write_all(b).await.map_err(|e| e.to_string())?;
        }
        let mut out = vec![];
        tokio::time::timeout(Duration::from_secs(10), s.read_to_end(&mut out)).await.map_err(|_| "timeout")?.map_err(|e| e.to_string())?;
        let text = String::from_utf8_lossy(&out).to_string();
        let code: u16 = text.split_whitespace().nth(1).and_then(|c| c.parse().ok()).ok_or("no status")?;
        let (headers, body) = text.split_once("\r\n\r\n").unwrap_or((&text, ""));
        let body = if headers.to_ascii_lowercase().contains("transfer-encoding: chunked") { dechunk(body) } else { body.to_string() };
        Ok((code, serde_json::from_str(&body).unwrap_or(Value::Null)))
    }
}

fn dechunk(s: &str) -> String {
    let mut out = String::new();
    let mut rest = s;
    while let Some((len, after)) = rest.split_once("\r\n") {
        let n = usize::from_str_radix(len.trim(), 16).unwrap_or(0);
        if n == 0 || after.len() < n {
            break;
        }
        out.push_str(&after[..n]);
        rest = after[n..].trim_start_matches("\r\n");
    }
    out
}

/// A running server, killed when dropped (so a failing drill leaves no process behind).
pub struct Proc(pub std::process::Child);

impl Drop for Proc {
    fn drop(&mut self) {
        let _ = self.0.kill();
        let _ = self.0.wait();
    }
}

fn free_port() -> u16 {
    std::net::TcpListener::bind("127.0.0.1:0").unwrap().local_addr().unwrap().port()
}

/// A server on `data` that says nothing but errors, to nobody.
pub async fn serve(data: &str) -> (Proc, Http) {
    serve_logging(data, "error", std::fs::File::create("/dev/null").unwrap()).await
}

/// The same, writing everything it says to `out`.
pub async fn serve_logging(data: &str, log: &str, out: std::fs::File) -> (Proc, Http) {
    for _ in 0..5 {
        let port = free_port();
        let child = Command::new(BIN)
            .args(["serve", "--data", data, "--listen", &format!("127.0.0.1:{port}"), "--public-url", &format!("http://127.0.0.1:{port}")])
            .env("RUST_LOG", log)
            .env("ERV_OUTBOUND_ALLOW", "127.0.0.1")
            .stdout(out.try_clone().unwrap())
            .stderr(out.try_clone().unwrap())
            .spawn()
            .unwrap();
        let h = Http { port };
        let t0 = Instant::now();
        while t0.elapsed() < Duration::from_secs(20) {
            if let Ok((200, _)) = h.req("GET", "/api/v1/health", None, None).await {
                return (Proc(child), h);
            }
            tokio::time::sleep(Duration::from_millis(20)).await;
        }
        let mut child = child;
        let _ = child.kill();
        let _ = child.wait();
    }
    panic!("the server never came up");
}

/// SIGKILL, and wait for it to be gone.
pub fn stop(c: Proc) {
    drop(c);
}

/// (data dir, an api key with read+draft+write, a session for what only a person may do).
pub async fn bootstrapped() -> (TempDir, String, String) {
    let tmp = TempDir::new("drill");
    let d = tmp.path().to_str().unwrap().to_string();
    let (ok, out) = cli(&["bootstrap", "--data", &d, "--username", "olive", "--password-stdin", "--household", "home"], Some("a long password\n"));
    assert!(ok, "{out}");
    let (child, h) = serve(&d).await;
    let (code, v) = h.req("POST", "/api/v1/auth/login", None, Some(&json!({"username": "olive", "password": "a long password", "bearer": true}))).await.unwrap();
    assert_eq!(code, 200, "{v}");
    let sess = v["token"].as_str().unwrap().to_string();
    let (code, v) = h.req("POST", "/api/v1/auth/tokens", Some(&sess), Some(&json!({"kind": "api", "label": "drill", "scopes": ["read", "draft", "write"], "allowed_visibilities": ["private", "household"]}))).await.unwrap();
    assert_eq!(code, 201, "{v}");
    let tok = v["token"].as_str().unwrap().to_string();
    stop(child);
    (tmp, tok, sess)
}

/// Every live record of one type, by id.
pub async fn all(h: &Http, tok: &str, plural: &str) -> BTreeMap<String, Value> {
    let mut out = BTreeMap::new();
    let mut cursor: Option<String> = None;
    let key = plural.replace('-', "_");
    loop {
        let mut p = format!("/api/v1/households/home/{plural}?limit=200");
        if let Some(c) = &cursor {
            p.push_str(&format!("&cursor={c}"));
        }
        let (code, v) = h.req("GET", &p, Some(tok), None).await.unwrap();
        assert_eq!(code, 200, "{plural}: {v}");
        for n in v[&key].as_array().unwrap_or_else(|| panic!("{plural}: {v}")) {
            out.insert(n["id"].as_str().unwrap().to_string(), n.clone());
        }
        match v["next_cursor"].as_str() {
            Some(c) => cursor = Some(c.to_string()),
            None => return out,
        }
    }
}

/// Every type's listing.
pub async fn everything(h: &Http, tok: &str) -> BTreeMap<String, BTreeMap<String, Value>> {
    let mut out = BTreeMap::new();
    for (_, pl) in TYPES {
        out.insert(pl.to_string(), all(h, tok, pl).await);
    }
    out
}

pub fn check(d: &str) {
    let (ok, out) = cli(&["check", "--data", d], None);
    assert!(ok, "check failed: {out}");
}
