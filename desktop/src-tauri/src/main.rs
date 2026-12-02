//! StudyPack desktop: a Tauri shell around the web app in ../src (built to ../dist). Everything is stored by the web app
//! in the webview's IndexedDB, in this app's own data folder. Rust only does what the webview cannot: call the Drive
//! sync relay without CORS restrictions, and tell the app the computer's name.
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

use serde::Serialize;
use std::time::Duration;

#[derive(Serialize)]
struct RelayResponse {
    status: u16,
    text: String,
}

/// One POST to the Apps Script relay. Google answers with a 302 to script.googleusercontent.com, which is followed as
/// a GET. The body carries the token, so it is never logged; only https URLs are allowed.
#[tauri::command]
async fn relay_post(url: String, body: String) -> Result<RelayResponse, String> {
    tauri::async_runtime::spawn_blocking(move || post(&url, &body, false))
        .await
        .map_err(|e| e.to_string())?
}

fn post(url: &str, body: &str, allow_http: bool) -> Result<RelayResponse, String> {
    if !url.starts_with("https://") && !(allow_http && url.starts_with("http://")) {
        return Err("invalid url: the relay URL must start with https://".into());
    }
    let agent = ureq::AgentBuilder::new()
        .timeout(Duration::from_secs(120))
        .redirects(5)
        .build();
    match agent
        .post(url)
        .set("Content-Type", "text/plain;charset=utf-8")
        .send_string(body)
    {
        Ok(resp) => {
            let status = resp.status();
            let text = resp.into_string().map_err(|e| e.to_string())?;
            Ok(RelayResponse { status, text })
        }
        Err(ureq::Error::Status(status, resp)) => Ok(RelayResponse {
            status,
            text: resp.into_string().unwrap_or_default(),
        }),
        Err(ureq::Error::Transport(t)) => Err(match t.kind() {
            ureq::ErrorKind::InvalidUrl | ureq::ErrorKind::UnknownScheme => format!("invalid url: {}", t.kind()),
            kind => format!("network: {kind}"),
        }),
    }
}

/// The computer's name, for the default Drive sync device folder.
#[tauri::command]
fn device_name() -> String {
    gethostname::gethostname().to_string_lossy().into_owned()
}

fn main() {
    tauri::Builder::default()
        .invoke_handler(tauri::generate_handler![relay_post, device_name])
        .run(tauri::generate_context!())
        .expect("error while running StudyPack");
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::{BufRead, BufReader, Read, Write};
    use std::net::TcpListener;
    use std::sync::mpsc;

    /// A server that answers like Apps Script: a 302 for the POST, then JSON for the GET it redirects to.
    fn fake_relay() -> (String, mpsc::Receiver<String>) {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let port = listener.local_addr().unwrap().port();
        let (tx, rx) = mpsc::channel();
        std::thread::spawn(move || {
            for (i, stream) in listener.incoming().take(2).enumerate() {
                let mut stream = stream.unwrap();
                let mut reader = BufReader::new(stream.try_clone().unwrap());
                let mut request_line = String::new();
                reader.read_line(&mut request_line).unwrap();
                let mut length = 0;
                loop {
                    let mut line = String::new();
                    reader.read_line(&mut line).unwrap();
                    if line == "\r\n" || line.is_empty() {
                        break;
                    }
                    if let Some(v) = line.to_ascii_lowercase().strip_prefix("content-length:") {
                        length = v.trim().parse().unwrap();
                    }
                }
                let mut body = vec![0; length];
                reader.read_exact(&mut body).unwrap();
                tx.send(format!("{} {}", request_line.trim(), String::from_utf8(body).unwrap())).unwrap();
                let response = if i == 0 {
                    format!("HTTP/1.1 302 Found\r\nLocation: http://127.0.0.1:{port}/echo?key=abc\r\nContent-Length: 0\r\n\r\n")
                } else {
                    let json = r#"{"ok":true,"root":"StudyPack Sync"}"#;
                    format!("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\n\r\n{json}", json.len())
                };
                stream.write_all(response.as_bytes()).unwrap();
            }
        });
        (format!("http://127.0.0.1:{port}/exec"), rx)
    }

    #[test]
    fn follows_the_redirect_as_a_get() {
        let (url, requests) = fake_relay();
        let response = post(&url, r#"{"action":"ping","token":"test-token"}"#, true).unwrap();
        assert_eq!(response.status, 200);
        assert_eq!(response.text, r#"{"ok":true,"root":"StudyPack Sync"}"#);
        let first = requests.recv().unwrap();
        assert!(first.starts_with("POST /exec "), "{first}");
        assert!(first.ends_with(r#"{"action":"ping","token":"test-token"}"#));
        let second = requests.recv().unwrap();
        assert!(second.starts_with("GET /echo?key=abc "), "{second}");
    }

    #[test]
    fn only_https_urls_are_allowed() {
        let err = post("http://example.invalid/exec", "{}", false).err().unwrap();
        assert!(err.starts_with("invalid url"), "{err}");
    }
}
