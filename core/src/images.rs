//! The pictures used by layers. Each is kept as its original file bytes (so projects can embed them
//! unchanged) and decoded only when something is exported.

use std::collections::{HashMap, HashSet};
use std::io::Cursor;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};

use anyhow::{anyhow, Context, Result};
use image::metadata::Orientation;
use image::{DynamicImage, ImageDecoder, ImageReader, RgbaImage};

use crate::render::ImageSizes;

pub struct StoredImage {
    pub name: String,
    /// Where it came from on this computer, if anywhere (shown, and saved for reference).
    pub path: String,
    pub bytes: Arc<Vec<u8>>,
    /// Size once the photo's EXIF rotation is applied.
    pub width: u32,
    pub height: u32,
}

#[derive(Default)]
pub struct ImageStore {
    map: Mutex<HashMap<String, Arc<StoredImage>>>,
    next: AtomicU64,
}

fn rotates(o: Orientation) -> bool {
    matches!(o, Orientation::Rotate90 | Orientation::Rotate270 | Orientation::Rotate90FlipH | Orientation::Rotate270FlipH)
}

/// Pixel size of a picture file (after EXIF rotation), without decoding it.
pub fn probe(bytes: &[u8]) -> Result<(u32, u32)> {
    let reader = ImageReader::new(Cursor::new(bytes)).with_guessed_format().context("Unreadable picture")?;
    if reader.format().is_none() {
        return Err(anyhow!("Not a picture this app can open (use PNG, JPEG, WebP, BMP, GIF or TIFF)"));
    }
    let mut dec = reader.into_decoder().context("Unsupported picture")?;
    let (w, h) = dec.dimensions();
    let o = dec.orientation().unwrap_or(Orientation::NoTransforms);
    if w == 0 || h == 0 {
        return Err(anyhow!("The picture is empty"));
    }
    Ok(if rotates(o) { (h, w) } else { (w, h) })
}

/// Decode a picture file to RGBA with its EXIF rotation applied.
pub fn decode(bytes: &[u8]) -> Result<RgbaImage> {
    let reader = ImageReader::new(Cursor::new(bytes)).with_guessed_format()?;
    let mut dec = reader.into_decoder().context("Unsupported picture")?;
    let o = dec.orientation().unwrap_or(Orientation::NoTransforms);
    let mut img = DynamicImage::from_decoder(dec).context("Couldn't decode the picture")?;
    img.apply_orientation(o);
    Ok(img.into_rgba8())
}

impl ImageStore {
    /// Keep a picture. TIFFs become PNGs, which the page can show too.
    pub fn add(&self, mut bytes: Vec<u8>, name: &str, path: &str) -> Result<(String, Arc<StoredImage>)> {
        if matches!(image::guess_format(&bytes), Ok(image::ImageFormat::Tiff)) {
            let mut png = Cursor::new(Vec::new());
            decode(&bytes)?.write_to(&mut png, image::ImageFormat::Png)?;
            bytes = png.into_inner();
        }
        let (width, height) = probe(&bytes)?;
        let id = format!("i{}", self.next.fetch_add(1, Ordering::Relaxed) + 1);
        let img = Arc::new(StoredImage { name: name.to_string(), path: path.to_string(), bytes: Arc::new(bytes), width, height });
        self.map.lock().unwrap().insert(id.clone(), img.clone());
        Ok((id, img))
    }

    pub fn get(&self, id: &str) -> Option<Arc<StoredImage>> {
        self.map.lock().unwrap().get(id).cloned()
    }

    /// Forget every picture not in `keep` (after a new or opened project).
    pub fn retain(&self, keep: &HashSet<String>) {
        self.map.lock().unwrap().retain(|k, _| keep.contains(k));
    }
}

impl ImageSizes for ImageStore {
    fn size(&self, id: &str) -> Option<(u32, u32)> {
        self.get(id).map(|i| (i.width, i.height))
    }
}

/// The MIME type of a picture file, from its first bytes.
pub fn mime(bytes: &[u8]) -> &'static str {
    match image::guess_format(bytes) {
        Ok(image::ImageFormat::Png) => "image/png",
        Ok(image::ImageFormat::Jpeg) => "image/jpeg",
        Ok(image::ImageFormat::WebP) => "image/webp",
        Ok(image::ImageFormat::Gif) => "image/gif",
        Ok(image::ImageFormat::Bmp) => "image/bmp",
        Ok(image::ImageFormat::Tiff) => "image/tiff",
        _ => "application/octet-stream",
    }
}

/// Resize `img` to `w` x `h` with a filter that averages properly when shrinking a lot.
pub fn resized(img: &RgbaImage, w: u32, h: u32) -> RgbaImage {
    if (w, h) == img.dimensions() {
        return img.clone();
    }
    image::imageops::resize(img, w.max(1), h.max(1), image::imageops::FilterType::Triangle)
}
