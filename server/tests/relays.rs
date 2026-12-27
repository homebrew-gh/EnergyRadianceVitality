//! H11: the server knows how to read a relay export and how to check a signature. It has no way to a relay.

use std::{fs, path::Path};

fn sources(dir: &Path, out: &mut Vec<(String, String)>) {
    for e in fs::read_dir(dir).unwrap().flatten() {
        let p = e.path();
        if p.is_dir() {
            sources(&p, out);
        } else if p.extension().is_some_and(|x| x == "rs") {
            out.push((p.display().to_string(), fs::read_to_string(&p).unwrap()));
        }
    }
}

#[test]
fn server_has_no_relay_code() {
    let root = Path::new(env!("CARGO_MANIFEST_DIR"));
    let mut all = vec![];
    sources(&root.join("src"), &mut all);
    assert!(all.len() > 10, "[H11] the sources weren't found");
    for (file, text) in &all {
        for word in ["tungstenite", "WebSocket", "nostr_sdk", "nostr-sdk", "relay_pool", "RelayPool"] {
            assert!(!text.contains(word), "[H11] {file} has {word}");
        }
        // The one place that names a relay address refuses it: what is sent to the coach is checked for them.
        if !file.ends_with("ai/request.rs") {
            assert!(!text.contains("wss://") && !text.contains("ws://"), "[H11] {file} has a relay's address");
        }
    }
    let ours = fs::read_to_string(root.join("Cargo.toml")).unwrap();
    for word in ["tungstenite", "nostr-sdk", "nostr-relay"] {
        assert!(!ours.contains(word), "[H11] the server depends on {word}");
    }
}
