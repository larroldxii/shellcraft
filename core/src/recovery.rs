//! A copy of the unsaved design, so a crash or a power cut doesn't lose it (Windows app).
//!
//! Each running app has its own folder, held by a lock on a file in it: when the app ends, however it
//! ends, the lock goes. A folder that still holds a design but isn't locked was left by an app that
//! never got to ask about saving. Pictures are kept as separate files named after their contents, so
//! they're written once and each later save is only a few kilobytes.

use std::collections::{HashMap, HashSet};
use std::fs::{self, File};
use std::path::{Path, PathBuf};
use std::sync::Arc;

use anyhow::{Context, Result};
use serde_json::Value;
use sha2::{Digest, Sha256};

use crate::doc::Document;
use crate::images::ImageStore;
use crate::project::{self, Loaded};

const DESIGN: &str = "design.json";
const LOCK: &str = "lock";
const PICTURE: &str = "picture-";

pub struct Recovery {
    dir: PathBuf,
    /// Held until the app ends.
    _lock: File,
    /// Pictures already written: their bytes (so an id used again is noticed) and file name.
    written: HashMap<usize, (Arc<Vec<u8>>, String)>,
}

/// A design left behind by an app that didn't close normally.
pub struct Left {
    dir: PathBuf,
    lock: File,
}

fn write_whole(path: &Path, bytes: &[u8]) -> Result<()> {
    let tmp = path.with_extension("part");
    fs::write(&tmp, bytes)?;
    fs::rename(&tmp, path)?;
    Ok(())
}

impl Recovery {
    /// Start keeping designs in a new folder inside `root`.
    pub fn new(root: &Path) -> Result<Recovery> {
        fs::create_dir_all(root)?;
        let id = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH)?.as_nanos();
        let dir = root.join(format!("{id}-{}", std::process::id()));
        fs::create_dir(&dir)?;
        let lock = File::create(dir.join(LOCK))?;
        lock.lock()?;
        Ok(Recovery { dir, _lock: lock, written: HashMap::new() })
    }

    /// Keep this design. `project` (its file and name) comes back with it.
    pub fn save(&mut self, doc: &Document, store: &ImageStore, extras: &Value, project: &Value) -> Result<()> {
        let mut used = HashSet::new();
        let (dir, written) = (&self.dir, &mut self.written);
        let mut data = project::to_json(doc, store, extras, &mut |img| {
            let key = Arc::as_ptr(&img.bytes) as usize;
            let name = match written.get(&key) {
                Some((_, n)) => n.clone(),
                None => {
                    let hash: String = Sha256::digest(img.bytes.as_slice()).iter().map(|b| format!("{b:02x}")).collect();
                    let n = format!("{PICTURE}{hash}");
                    if !dir.join(&n).is_file() {
                        write_whole(&dir.join(&n), &img.bytes)?;
                    }
                    written.insert(key, (img.bytes.clone(), n.clone()));
                    n
                }
            };
            used.insert(name.clone());
            Ok(("file", name))
        })?;
        data.insert("project".into(), project.clone());
        write_whole(&self.dir.join(DESIGN), &serde_json::to_vec(&Value::Object(data))?)?;
        self.keep(&used);
        Ok(())
    }

    /// Delete the pictures the kept design doesn't use.
    fn keep(&mut self, used: &HashSet<String>) {
        self.written.retain(|_, (_, n)| used.contains(n));
        for e in fs::read_dir(&self.dir).into_iter().flatten().flatten() {
            let n = e.file_name().to_string_lossy().into_owned();
            if n.starts_with(PICTURE) && !used.contains(&n) {
                let _ = fs::remove_file(e.path());
            }
        }
    }

    /// Nothing unsaved any more.
    pub fn clear(&mut self) -> Result<()> {
        let f = self.dir.join(DESIGN);
        if f.exists() {
            fs::remove_file(f)?;
        }
        self.keep(&HashSet::new());
        Ok(())
    }

    /// The app is closing normally.
    pub fn finish(self) {
        let Recovery { dir, _lock, .. } = self;
        remove(&dir, _lock);
    }
}

/// Delete a recovery folder: only the files this module makes, in case anything else got in there.
fn remove(dir: &Path, lock: File) {
    drop(lock); // Windows won't delete an open file
    for e in fs::read_dir(dir).into_iter().flatten().flatten() {
        let n = e.file_name().to_string_lossy().into_owned();
        if n == LOCK || n.starts_with("design.") || n.starts_with(PICTURE) {
            let _ = fs::remove_file(e.path());
        }
    }
    let _ = fs::remove_dir(dir);
}

/// The designs left behind in `root`, newest first. Empty folders are tidied away.
pub fn left_behind(root: &Path) -> Vec<Left> {
    let mut dirs: Vec<PathBuf> = fs::read_dir(root).into_iter().flatten().flatten().map(|e| e.path()).filter(|p| p.join(LOCK).is_file()).collect();
    dirs.sort();
    dirs.reverse();
    let mut found = Vec::new();
    for dir in dirs {
        let Ok(lock) = File::options().write(true).open(dir.join(LOCK)) else { continue };
        if lock.try_lock().is_err() {
            continue; // another Shellcraft window is using it
        }
        if dir.join(DESIGN).is_file() {
            found.push(Left { dir, lock });
        } else {
            remove(&dir, lock);
        }
    }
    found
}

impl Left {
    /// The design, and the `project` it was saved with.
    pub fn load(&self, store: &ImageStore) -> Result<(Loaded, Value)> {
        let bytes = fs::read(self.dir.join(DESIGN)).context("The recovered design can't be read")?;
        let kept = |name: &str| {
            let plain = name.strip_prefix(PICTURE).is_some_and(|h| h.bytes().all(|b| b.is_ascii_hexdigit()));
            plain.then(|| fs::read(self.dir.join(name)).ok()).flatten()
        };
        let loaded = project::load_with(&bytes, None, store, &|_| None, &kept)?;
        let data: Value = serde_json::from_slice(&bytes)?;
        Ok((loaded, data.get("project").cloned().unwrap_or(Value::Null)))
    }

    pub fn discard(self) {
        remove(&self.dir, self.lock);
    }
}
