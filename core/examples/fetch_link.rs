//! Try picture links the way the app's "Add from link" does:
//! `cargo run -p shellcraft-core --example fetch_link -- <link> [<link>…]`

fn main() {
    for link in std::env::args().skip(1) {
        let t = std::time::Instant::now();
        match shellcraft_core::fetch::fetch(&link) {
            Ok(f) => {
                let size = shellcraft_core::images::probe(&f.bytes).map(|(w, h)| format!("{w}x{h}")).unwrap_or_default();
                println!("OK   {link}\n     name {:?}, {size}, {} KB, {} ms\n     from {}", f.name, f.bytes.len() / 1024, t.elapsed().as_millis(), f.source);
            }
            Err(e) => println!("FAIL {link}\n     {e:#}"),
        }
    }
}
