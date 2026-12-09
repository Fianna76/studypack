//! The group game's network side: a small HTTP server on the local network that serves the player page, takes joins
//! and answers from players' browsers and passes them to the host (the web app, which runs the game), and pushes the
//! game's public state to every player as Server-Sent Events. The protocol is in docs/GROUP_GAME.md; the Android app
//! has the same server in Kotlin. Standard library only: one thread per connection, which is plenty for a classroom.

use std::collections::hash_map::RandomState;
use std::hash::{BuildHasher, Hasher};
use std::io::{BufRead, BufReader, Read, Write};
use std::net::{Shutdown, TcpListener, TcpStream};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

/// Ports tried in order; the first free one is used (then any free port).
pub const PORTS: std::ops::RangeInclusive<u16> = 8765..=8775;
const MAX_HEADER: usize = 8 * 1024;
const MAX_BODY: usize = 4 * 1024;

/// Receives player events as JSON: {"type":"join","id","name"}, {"type":"answer","id","q","choice"}, or from the host
/// player's phone {"type":"control","id","action","to"?,"durationMs"?}.
pub type EventSink = Arc<dyn Fn(String) + Send + Sync>;

struct Shared {
    page: Vec<u8>,
    katex: Vec<u8>,
    sink: EventSink,
    clients: Mutex<Vec<TcpStream>>,
    last: Mutex<String>,
    stopped: AtomicBool,
}

pub struct GameServer {
    shared: Arc<Shared>,
    pub port: u16,
}

impl GameServer {
    /// Starts serving on 0.0.0.0 (all networks: Wi-Fi, Ethernet, a phone's hotspot).
    pub fn start(page: Vec<u8>, katex: Vec<u8>, sink: EventSink) -> std::io::Result<GameServer> {
        let listener = PORTS
            .clone()
            .find_map(|p| TcpListener::bind(("0.0.0.0", p)).ok())
            .map_or_else(|| TcpListener::bind(("0.0.0.0", 0)), Ok)?;
        let port = listener.local_addr()?.port();
        let shared = Arc::new(Shared {
            page,
            katex,
            sink,
            clients: Mutex::new(Vec::new()),
            last: Mutex::new(String::new()),
            stopped: AtomicBool::new(false),
        });
        let accept = shared.clone();
        thread::spawn(move || {
            for stream in listener.incoming() {
                if accept.stopped.load(Ordering::SeqCst) {
                    break;
                }
                let Ok(stream) = stream else { continue };
                let s = accept.clone();
                thread::spawn(move || {
                    let _ = handle(stream, &s);
                });
            }
        });
        // Keeps idle event streams alive through routers, and drops players who left.
        let heartbeat = shared.clone();
        thread::spawn(move || {
            while !heartbeat.stopped.load(Ordering::SeqCst) {
                thread::sleep(Duration::from_secs(15));
                send_all(&heartbeat, ": ping\n\n");
            }
        });
        Ok(GameServer { shared, port })
    }

    /// Sends the game's public state (JSON) to every player, and keeps it for players who connect later.
    pub fn broadcast(&self, state: &str) {
        // Holding the client list while `last` changes means a player connecting now gets this state exactly once:
        // either in its first message or from this broadcast.
        let mut clients = self.shared.clients.lock().unwrap();
        *self.shared.last.lock().unwrap() = state.to_string();
        let text = format!("data: {}\n\n", state.replace('\n', " "));
        clients.retain_mut(|c| c.write_all(text.as_bytes()).and_then(|_| c.flush()).is_ok());
    }

    pub fn stop(&self) {
        self.shared.stopped.store(true, Ordering::SeqCst);
        for c in self.shared.clients.lock().unwrap().drain(..) {
            let _ = c.shutdown(Shutdown::Both);
        }
        // Wakes the accept loop so it sees the flag.
        let _ = TcpStream::connect_timeout(&([127, 0, 0, 1], self.port).into(), Duration::from_millis(200));
    }
}

impl Drop for GameServer {
    fn drop(&mut self) {
        self.stop();
    }
}

fn send_all(shared: &Shared, text: &str) {
    let mut clients = shared.clients.lock().unwrap();
    clients.retain_mut(|c| c.write_all(text.as_bytes()).and_then(|_| c.flush()).is_ok());
}

struct Request {
    method: String,
    path: String,
    query: String,
    body: Vec<u8>,
}

fn read_request(stream: &TcpStream) -> std::io::Result<Request> {
    stream.set_read_timeout(Some(Duration::from_secs(10)))?;
    let mut reader = BufReader::new(stream);
    let mut line = String::new();
    reader.read_line(&mut line)?;
    let mut parts = line.split_whitespace();
    let method = parts.next().unwrap_or("").to_string();
    let target = parts.next().unwrap_or("/").to_string();
    let mut length = 0usize;
    let mut header_bytes = line.len();
    loop {
        let mut h = String::new();
        if reader.read_line(&mut h)? == 0 {
            break;
        }
        header_bytes += h.len();
        if header_bytes > MAX_HEADER {
            return Err(std::io::Error::other("headers too large"));
        }
        let h = h.trim_end();
        if h.is_empty() {
            break;
        }
        if let Some((k, v)) = h.split_once(':') {
            if k.trim().eq_ignore_ascii_case("content-length") {
                length = v.trim().parse().unwrap_or(0);
            }
        }
    }
    if length > MAX_BODY {
        return Err(std::io::Error::other("body too large"));
    }
    let mut body = vec![0; length];
    reader.read_exact(&mut body)?;
    let (path, query) = target.split_once('?').map_or((target.clone(), String::new()), |(p, q)| (p.to_string(), q.to_string()));
    Ok(Request { method, path, query, body })
}

fn respond(mut stream: &TcpStream, status: &str, content_type: &str, body: &[u8]) -> std::io::Result<()> {
    write!(
        stream,
        "HTTP/1.1 {status}\r\nContent-Type: {content_type}\r\nContent-Length: {}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n",
        body.len()
    )?;
    stream.write_all(body)?;
    stream.flush()
}

static COUNTER: AtomicU64 = AtomicU64::new(0);

/// A new player ID: 16 hex digits.
fn new_id() -> String {
    let mut h = RandomState::new().build_hasher();
    h.write_u128(SystemTime::now().duration_since(UNIX_EPOCH).unwrap_or_default().as_nanos());
    h.write_u64(COUNTER.fetch_add(1, Ordering::SeqCst));
    format!("{:016x}", h.finish())
}

fn valid_id(id: &str) -> bool {
    id.len() == 16 && id.bytes().all(|b| b.is_ascii_hexdigit())
}

/// A JSON string literal (for the few fields this server writes itself).
fn json_string(s: &str) -> String {
    let mut out = String::from("\"");
    for c in s.chars() {
        match c {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            c if (c as u32) < 0x20 => out.push_str(&format!("\\u{:04x}", c as u32)),
            c => out.push(c),
        }
    }
    out.push('"');
    out
}

/// Minimal reading of the two small JSON bodies players send, without a JSON library: string and integer fields.
fn field_str(body: &str, key: &str) -> Option<String> {
    let start = body.find(&format!("\"{key}\""))? + key.len() + 2;
    let rest = body[start..].trim_start().strip_prefix(':')?.trim_start();
    let rest = rest.strip_prefix('"')?;
    let mut out = String::new();
    let mut chars = rest.chars();
    while let Some(c) = chars.next() {
        match c {
            '"' => return Some(out),
            '\\' => match chars.next()? {
                'n' | 'r' | 't' => out.push(' '),
                'u' => {
                    let hex: String = chars.by_ref().take(4).collect();
                    out.push(char::from_u32(u32::from_str_radix(&hex, 16).ok()?).unwrap_or(' '));
                }
                c => out.push(c),
            },
            c => out.push(c),
        }
    }
    None
}

fn field_int(body: &str, key: &str) -> Option<i64> {
    let start = body.find(&format!("\"{key}\""))? + key.len() + 2;
    let rest = body[start..].trim_start().strip_prefix(':')?.trim_start();
    let digits: String = rest.chars().take_while(|c| c.is_ascii_digit() || *c == '-').collect();
    digits.parse().ok()
}

fn handle(stream: TcpStream, shared: &Arc<Shared>) -> std::io::Result<()> {
    let req = read_request(&stream)?;
    let body = String::from_utf8_lossy(&req.body).to_string();
    match (req.method.as_str(), req.path.as_str()) {
        ("GET", "/") | ("GET", "/index.html") => respond(&stream, "200 OK", "text/html; charset=utf-8", &shared.page),
        ("GET", "/katex.js") => respond(&stream, "200 OK", "text/javascript; charset=utf-8", &shared.katex),
        ("GET", "/api/events") => {
            let _ = &req.query;
            let mut s = &stream;
            write!(s, "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nCache-Control: no-store\r\nConnection: keep-alive\r\n\r\n")?;
            // The last state and joining the list happen under one lock, so no broadcast falls between them.
            let mut clients = shared.clients.lock().unwrap();
            let last = shared.last.lock().unwrap().clone();
            if !last.is_empty() {
                write!(s, "data: {}\n\n", last.replace('\n', " "))?;
            }
            s.flush()?;
            stream.set_read_timeout(None)?;
            clients.push(stream.try_clone()?);
            Ok(())
        }
        ("POST", "/api/join") => {
            let Some(name) = field_str(&body, "name") else {
                return respond(&stream, "400 Bad Request", "text/plain", b"name missing");
            };
            let id = field_str(&body, "id").filter(|i| valid_id(i)).unwrap_or_else(new_id);
            (shared.sink)(format!("{{\"type\":\"join\",\"id\":{},\"name\":{}}}", json_string(&id), json_string(&name)));
            respond(&stream, "200 OK", "application/json", format!("{{\"id\":{}}}", json_string(&id)).as_bytes())
        }
        ("POST", "/api/answer") => {
            if let (Some(id), Some(q), Some(choice)) = (field_str(&body, "id"), field_int(&body, "q"), field_int(&body, "choice")) {
                if valid_id(&id) {
                    (shared.sink)(format!("{{\"type\":\"answer\",\"id\":{},\"q\":{q},\"choice\":{choice}}}", json_string(&id)));
                }
            }
            respond(&stream, "204 No Content", "text/plain", b"")
        }
        ("POST", "/api/control") => {
            if let (Some(id), Some(action)) = (field_str(&body, "id"), field_str(&body, "action")) {
                if valid_id(&id) && action.len() <= 16 && action.bytes().all(|b| b.is_ascii_lowercase()) {
                    let mut event = format!("{{\"type\":\"control\",\"id\":{},\"action\":{}", json_string(&id), json_string(&action));
                    if let Some(to) = field_str(&body, "to").filter(|t| valid_id(t)) {
                        event.push_str(&format!(",\"to\":{}", json_string(&to)));
                    }
                    if let Some(ms) = field_int(&body, "durationMs") {
                        event.push_str(&format!(",\"durationMs\":{ms}"));
                    }
                    event.push('}');
                    (shared.sink)(event);
                }
            }
            respond(&stream, "204 No Content", "text/plain", b"")
        }
        _ => respond(&stream, "404 Not Found", "text/plain", b"not found"),
    }
}

/// The computer's IPv4 addresses on its local networks, most likely first (for the join address and QR code).
pub fn local_addresses() -> Vec<String> {
    let mut out: Vec<(u8, String)> = Vec::new();
    if let Ok(list) = local_ip_address::list_afinet_netifas() {
        for (name, ip) in list {
            let std::net::IpAddr::V4(v4) = ip else { continue };
            if v4.is_loopback() || v4.is_link_local() || v4.is_unspecified() {
                continue;
            }
            let lower = name.to_lowercase();
            // Virtual adapters (Docker, VMs, VPNs) are listed last.
            let rank = if ["docker", "veth", "br-", "vbox", "vmnet", "virtual", "hyper-v", "wsl", "tun", "tap", "utun", "zt"]
                .iter()
                .any(|v| lower.contains(v))
            {
                2
            } else if v4.is_private() {
                0
            } else {
                1
            };
            out.push((rank, v4.to_string()));
        }
    }
    out.sort();
    out.dedup_by(|a, b| a.1 == b.1);
    out.into_iter().map(|(_, ip)| ip).collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::mpsc;

    fn request(port: u16, method: &str, path: &str, body: &str) -> String {
        let mut s = TcpStream::connect(("127.0.0.1", port)).unwrap();
        write!(s, "{method} {path} HTTP/1.1\r\nHost: x\r\nContent-Length: {}\r\n\r\n{body}", body.len()).unwrap();
        let mut out = String::new();
        s.read_to_string(&mut out).unwrap();
        out
    }

    #[test]
    fn serves_the_page_relays_joins_and_answers_and_streams_state() {
        let (tx, rx) = mpsc::channel::<String>();
        let tx = Mutex::new(tx);
        let server = GameServer::start(b"<html>player</html>".to_vec(), b"katex()".to_vec(), Arc::new(move |e| tx.lock().unwrap().send(e).unwrap())).unwrap();
        let port = server.port;

        assert!(request(port, "GET", "/", "").ends_with("<html>player</html>"));
        assert!(request(port, "GET", "/katex.js", "").contains("text/javascript"));
        assert!(request(port, "GET", "/nope", "").starts_with("HTTP/1.1 404"));

        // Join: the server gives an ID and tells the host.
        let joined = request(port, "POST", "/api/join", r#"{"id":null,"name":"Ao\"ife\n"}"#);
        let id = joined.split("\"id\":\"").nth(1).unwrap()[..16].to_string();
        assert!(valid_id(&id));
        assert_eq!(rx.recv().unwrap(), format!(r#"{{"type":"join","id":"{id}","name":"Ao\"ife "}}"#));
        // Rejoining keeps the ID.
        request(port, "POST", "/api/join", &format!(r#"{{"id":"{id}","name":"Aoife"}}"#));
        assert!(rx.recv().unwrap().contains(&id));

        // An event stream gets the last state at once, then every broadcast.
        server.broadcast(r#"{"phase":"lobby"}"#);
        let mut events = TcpStream::connect(("127.0.0.1", port)).unwrap();
        write!(events, "GET /api/events?id={id} HTTP/1.1\r\nHost: x\r\n\r\n").unwrap();
        events.set_read_timeout(Some(Duration::from_secs(5))).unwrap();
        let mut reader = BufReader::new(events);
        let mut seen = String::new();
        while !seen.contains(r#"data: {"phase":"lobby"}"#) {
            let mut line = String::new();
            reader.read_line(&mut line).unwrap();
            seen.push_str(&line);
        }
        assert!(seen.contains("text/event-stream"));
        server.broadcast("{\"phase\":\n\"question\"}");
        let mut line = String::new();
        while !line.starts_with("data:") {
            line.clear();
            reader.read_line(&mut line).unwrap();
        }
        assert_eq!(line.trim_end(), r#"data: {"phase": "question"}"#);

        // Answers go to the host; junk is dropped.
        assert!(request(port, "POST", "/api/answer", &format!(r#"{{"id":"{id}","q":0,"choice":2}}"#)).starts_with("HTTP/1.1 204"));
        assert_eq!(rx.recv().unwrap(), format!(r#"{{"type":"answer","id":"{id}","q":0,"choice":2}}"#));
        // Controls from the host player's phone go to the host as they are; the engine decides who may.
        request(port, "POST", "/api/control", &format!(r#"{{"id":"{id}","action":"transfer","to":"0123456789abcdef"}}"#));
        assert_eq!(rx.recv().unwrap(), format!(r#"{{"type":"control","id":"{id}","action":"transfer","to":"0123456789abcdef"}}"#));
        request(port, "POST", "/api/control", &format!(r#"{{"id":"{id}","action":"duration","durationMs":20000}}"#));
        assert_eq!(rx.recv().unwrap(), format!(r#"{{"type":"control","id":"{id}","action":"duration","durationMs":20000}}"#));
        request(port, "POST", "/api/control", &format!(r#"{{"id":"{id}","action":"drop table"}}"#));
        request(port, "POST", "/api/answer", r#"{"id":"not-an-id","q":0,"choice":2}"#);
        assert!(request(port, "POST", "/api/join", "{}").starts_with("HTTP/1.1 400"));
        assert!(rx.recv_timeout(Duration::from_millis(200)).is_err());
        let big = "x".repeat(MAX_BODY + 1);
        let _ = std::panic::catch_unwind(|| request(port, "POST", "/api/join", &big));
        assert!(rx.recv_timeout(Duration::from_millis(200)).is_err(), "oversized bodies are refused");

        server.stop();
    }

    #[test]
    fn a_second_server_takes_the_next_port() {
        let sink: EventSink = Arc::new(|_| {});
        let a = GameServer::start(vec![], vec![], sink.clone()).unwrap();
        let b = GameServer::start(vec![], vec![], sink).unwrap();
        assert_ne!(a.port, b.port);
    }
}
