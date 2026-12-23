// Shellcraft for Windows. Everything lives in lib.rs, shared with the Android app.
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

fn main() {
    shellcraft_lib::run()
}
