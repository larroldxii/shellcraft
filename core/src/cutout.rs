//! On-device object cut-outs ("lift the subject" stickers), run with tract (pure Rust, so the same
//! code works on Windows and Android).
//!
//! Two ways to pick what to keep:
//!   - Tap to select: MobileSAM (Segment Anything). Tap the object; mark areas to leave out.
//!   - Auto subject:  ISNet (DIS) salient-object model. Finds the main subject on its own.
//!
//! The models are downloaded once (checked against their SHA-256) and run on the CPU.

use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::sync::{Arc, OnceLock};

use anyhow::{anyhow, bail, Context, Result};
use image::{imageops, Rgb, RgbImage, RgbaImage};
use serde::Serialize;
use sha2::{Digest, Sha256};
use tract_onnx::prelude::*;

pub const MODEL_URL: &str = "https://github.com/danielgatis/rembg/releases/download/v0.0.0/";
/// Cut-outs are made at up to this many pixels on the long side (plenty for printing).
pub const WORK_MAX_SIDE: u32 = 2500;
/// The MobileSAM encoder expects the picture scaled into the top-left of a fixed canvas (w, h).
const CANVAS: (usize, usize) = (1024, 684);

#[derive(Clone, Copy, Debug, Serialize)]
pub struct ModelFile {
    pub name: &'static str,
    pub bytes: u64,
    pub sha256: &'static str,
}

const ENCODER: ModelFile = ModelFile {
    name: "mobile_sam.encoder.onnx",
    bytes: 28_157_098,
    sha256: "413d0cde1c77c02405cd82a8e12c15f22fbf8e844c0fb3ef927cf04df9f586e5",
};
const DECODER: ModelFile = ModelFile {
    name: "sam_vit_h_4b8939.decoder.onnx",
    bytes: 16_500_630,
    sha256: "43b5e1bc840d97ff4a08db991a9cd6cc33831c0bf2c70c0a48f5eba891ec9a46",
};
const ISNET: ModelFile = ModelFile {
    name: "isnet-general-use.onnx",
    bytes: 178_648_008,
    sha256: "60920e99c45464f2ba57bee2ad08c919a52bbf852739e96947fbb4358c0d964a",
};

/// "tap" (MobileSAM encoder + decoder) or "auto" (ISNet).
pub fn models(kind: &str) -> &'static [ModelFile] {
    const TAP: [ModelFile; 2] = [ENCODER, DECODER];
    const AUTO: [ModelFile; 1] = [ISNET];
    if kind == "auto" { &AUTO } else { &TAP }
}

/// Where a model is, looking in each folder in turn (a file of the right size counts).
pub fn find_model(dirs: &[PathBuf], m: &ModelFile) -> Option<PathBuf> {
    dirs.iter()
        .map(|d| d.join(m.name))
        .find(|p| std::fs::metadata(p).map(|md| md.len() == m.bytes).unwrap_or(false))
}

pub fn missing(dirs: &[PathBuf], kind: &str) -> Vec<ModelFile> {
    models(kind).iter().filter(|m| find_model(dirs, m).is_none()).copied().collect()
}

/// Download one model into `dir`, checking its size and SHA-256. `progress(done, total)`;
/// `cancelled()` stops it. Nothing is left behind on failure.
pub fn download(dir: &Path, m: &ModelFile, progress: &mut dyn FnMut(u64, u64), cancelled: &dyn Fn() -> bool) -> Result<()> {
    std::fs::create_dir_all(dir)?;
    let dst = dir.join(m.name);
    let tmp = dir.join(format!("{}.part", m.name));
    let result = (|| -> Result<()> {
        let client = reqwest::blocking::Client::builder()
            .user_agent("Shellcraft")
            .connect_timeout(std::time::Duration::from_secs(30))
            .timeout(None)
            .build()?;
        let mut resp = client.get(format!("{MODEL_URL}{}", m.name)).send()?.error_for_status()?;
        let total = resp.content_length().unwrap_or(m.bytes);
        let mut f = std::fs::File::create(&tmp)?;
        let mut hasher = Sha256::new();
        let mut buf = vec![0u8; 1 << 20];
        let mut done = 0u64;
        loop {
            if cancelled() {
                bail!("Download cancelled");
            }
            let n = resp.read(&mut buf)?;
            if n == 0 {
                break;
            }
            f.write_all(&buf[..n])?;
            hasher.update(&buf[..n]);
            done += n as u64;
            progress(done, total);
        }
        f.flush()?;
        drop(f);
        if done != m.bytes {
            bail!("The download of {} was incomplete ({done} of {} bytes)", m.name, m.bytes);
        }
        let sum: String = hasher.finalize().iter().map(|b| format!("{b:02x}")).collect();
        if sum != m.sha256 {
            bail!("The download of {} is damaged (checksum mismatch)", m.name);
        }
        std::fs::rename(&tmp, &dst)?;
        Ok(())
    })();
    if result.is_err() {
        let _ = std::fs::remove_file(&tmp);
    }
    result
}

// ---------------------------------------------------------------- running the models

type Plan = Arc<TypedRunnableModel>;

/// Use the CPU's cores for the models' matrix work (once per process).
fn init_threads() {
    static ONCE: OnceLock<()> = OnceLock::new();
    ONCE.get_or_init(|| {
        let n = std::thread::available_parallelism().map(|n| n.get()).unwrap_or(4).clamp(1, 12);
        if n > 1 {
            tract_linalg::multithread::set_default_executor(tract_linalg::multithread::Executor::multithread(n));
        }
    });
}

fn path_of(dirs: &[PathBuf], m: &ModelFile) -> Result<PathBuf> {
    find_model(dirs, m).ok_or_else(|| anyhow!("The AI model {} isn't downloaded yet", m.name))
}

/// MobileSAM: the picture encoder (slow, once per picture) and the tap decoder (fast, per tap).
pub struct TapModels {
    enc: Plan,
    dec: Plan,
}

impl TapModels {
    pub fn load(dirs: &[PathBuf]) -> Result<TapModels> {
        init_threads();
        let enc = tract_onnx::onnx()
            .model_for_path(path_of(dirs, &ENCODER)?)?
            .with_input_fact(0, f32::fact([CANVAS.1, CANVAS.0, 3]).into())?
            .into_optimized()?
            .into_runnable()
            .context("Couldn't prepare the tap-to-select model")?;
        let mut dm = tract_onnx::onnx().model_for_path(path_of(dirs, &DECODER)?)?;
        let n = dm.sym("n");
        dm.set_input_fact(0, f32::fact([1, 256, 64, 64]).into())?;
        dm.set_input_fact(1, f32::fact(&[1.into(), TDim::from(n.clone()), 2.into()]).into())?;
        dm.set_input_fact(2, f32::fact(&[1.into(), TDim::from(n)]).into())?;
        dm.set_input_fact(3, f32::fact([1, 1, 256, 256]).into())?;
        dm.set_input_fact(4, f32::fact([1]).into())?;
        dm.set_input_fact(5, f32::fact([2]).into())?;
        // The low-res masks; the full-size output's resize depends on a runtime value, so it's done here.
        let outs = ["iou_predictions", "low_res_masks"]
            .iter()
            .map(|l| dm.find_outlet_label(l).ok_or_else(|| anyhow!("The decoder model has no {l}")))
            .collect::<Result<Vec<_>>>()?;
        dm.select_output_outlets(&outs)?;
        let dec = dm.into_optimized()?.into_runnable().context("Couldn't prepare the tap-to-select model")?;
        Ok(TapModels { enc, dec })
    }
}

/// ISNet, loaded for one use (it's big).
pub fn load_isnet(dirs: &[PathBuf]) -> Result<Plan> {
    init_threads();
    let mut m = tract_onnx::onnx().model_for_path(path_of(dirs, &ISNET)?)?;
    m.set_input_fact(0, f32::fact([1, 3, 1024, 1024]).into())?;
    let o = m.find_outlet_label("output_image").ok_or_else(|| anyhow!("The subject model has no output_image"))?;
    m.select_output_outlets(&[o])?;
    m.into_optimized()?.into_runnable().context("Couldn't prepare the auto-select model")
}

fn flat(t: &Tensor) -> Result<Vec<f32>> {
    Ok(t.to_plain_array_view::<f32>()?.iter().copied().collect())
}

/// A soft mask (0..1) the size of a picture.
#[derive(Clone)]
pub struct Mask {
    pub w: u32,
    pub h: u32,
    pub data: Vec<f32>,
}

impl Mask {
    fn at(&self, x: usize, y: usize) -> f32 {
        self.data[y * self.w as usize + x]
    }
}

/// Bilinear sample of a `w` x `h` grid at (x, y) in its pixel coordinates (pixel centres at +0.5).
fn sample(g: &[f32], w: usize, h: usize, x: f32, y: f32) -> f32 {
    let x = (x - 0.5).clamp(0.0, (w - 1) as f32);
    let y = (y - 0.5).clamp(0.0, (h - 1) as f32);
    let (x0, y0) = (x.floor() as usize, y.floor() as usize);
    let (x1, y1) = ((x0 + 1).min(w - 1), (y0 + 1).min(h - 1));
    let (fx, fy) = (x - x0 as f32, y - y0 as f32);
    let a = g[y0 * w + x0] * (1.0 - fx) + g[y0 * w + x1] * fx;
    let b = g[y1 * w + x0] * (1.0 - fx) + g[y1 * w + x1] * fx;
    a * (1.0 - fy) + b * fy
}

/// Resize a mask, averaging when it shrinks a lot.
pub fn resize_mask(m: &Mask, w: u32, h: u32) -> Mask {
    if (w, h) == (m.w, m.h) {
        return m.clone();
    }
    let (sw, sh) = (m.w as usize, m.h as usize);
    let shrink = (m.w as f32 / w as f32).max(m.h as f32 / h as f32);
    let src: Vec<f32> = if shrink > 2.0 {
        // Box-average down first, so thin parts don't flicker in and out.
        let r = (shrink / 2.0).floor() as usize;
        box_blur(&m.data, sw, sh, r)
    } else {
        m.data.clone()
    };
    let (kx, ky) = (m.w as f32 / w as f32, m.h as f32 / h as f32);
    let mut data = vec![0f32; (w * h) as usize];
    for y in 0..h as usize {
        for x in 0..w as usize {
            data[y * w as usize + x] = sample(&src, sw, sh, (x as f32 + 0.5) * kx, (y as f32 + 0.5) * ky);
        }
    }
    Mask { w, h, data }
}

/// The picture to work on: at most WORK_MAX_SIDE on the long side.
pub fn work_image(img: &RgbaImage) -> RgbaImage {
    let (w, h) = img.dimensions();
    let k = WORK_MAX_SIDE as f64 / w.max(h) as f64;
    if k >= 1.0 {
        return img.clone();
    }
    let (nw, nh) = (((w as f64 * k).round() as u32).max(1), ((h as f64 * k).round() as u32).max(1));
    imageops::resize(img, nw, nh, imageops::FilterType::Triangle)
}

/// RGB with any existing transparency flattened onto white (what the models expect).
pub fn rgb_on_white(img: &RgbaImage) -> RgbImage {
    RgbImage::from_fn(img.width(), img.height(), |x, y| {
        let p = img.get_pixel(x, y);
        let a = p[3] as f32 / 255.0;
        let c = |v: u8| (v as f32 * a + 255.0 * (1.0 - a)).round().clamp(0.0, 255.0) as u8;
        Rgb([c(p[0]), c(p[1]), c(p[2])])
    })
}

/// The encoder's view of a picture, kept while taps are made on it.
pub struct Embedding {
    emb: Tensor,
    size: (u32, u32),
    /// Picture pixels -> encoder canvas pixels.
    scale: f64,
}

pub fn encode(models: &TapModels, rgb: &RgbImage) -> Result<Embedding> {
    let (w, h) = rgb.dimensions();
    let (cw, ch) = CANVAS;
    let scale = (cw as f64 / w as f64).min(ch as f64 / h as f64);
    let (ew, eh) = (((w as f64 * scale).round() as u32).clamp(1, cw as u32), ((h as f64 * scale).round() as u32).clamp(1, ch as u32));
    let small = imageops::resize(rgb, ew, eh, imageops::FilterType::Triangle);
    let mut canvas = vec![0f32; ch * cw * 3];
    for (x, y, p) in small.enumerate_pixels() {
        let i = (y as usize * cw + x as usize) * 3;
        canvas[i] = p[0] as f32;
        canvas[i + 1] = p[1] as f32;
        canvas[i + 2] = p[2] as f32;
    }
    let out = models.enc.run(tvec!(Tensor::from_shape(&[ch, cw, 3], &canvas)?.into()))?;
    Ok(Embedding { emb: out[0].clone().into_tensor(), size: (w, h), scale })
}

/// A tap: (x, y) in picture pixels, and whether to keep (true) or leave out (false) what's there.
pub type Point = (f64, f64, bool);

/// The soft mask the taps select, at the picture's size.
pub fn tap_mask(models: &TapModels, e: &Embedding, points: &[Point]) -> Result<Mask> {
    let (w, h) = e.size;
    if points.is_empty() {
        return Ok(Mask { w, h, data: vec![0.0; (w * h) as usize] });
    }
    let mut coords: Vec<f32> = points.iter().flat_map(|&(x, y, _)| [(x * e.scale) as f32, (y * e.scale) as f32]).collect();
    let mut labels: Vec<f32> = points.iter().map(|&(_, _, keep)| if keep { 1.0 } else { 0.0 }).collect();
    coords.extend([0.0, 0.0]); // the padding point SAM expects when there's no box
    labels.push(-1.0);
    let n = labels.len();
    let r = models.dec.run(tvec!(
        e.emb.clone().into(),
        Tensor::from_shape(&[1, n, 2], &coords)?.into(),
        Tensor::from_shape(&[1, n], &labels)?.into(),
        Tensor::zero::<f32>(&[1, 1, 256, 256])?.into(),
        Tensor::zero::<f32>(&[1])?.into(),
        Tensor::from_shape(&[2], &[CANVAS.1 as f32, CANVAS.0 as f32])?.into(),
    ))?;
    let low = flat(&r[1])?; // 256 x 256 logits over the 1024 x 1024 padded canvas
    // Each picture pixel -> canvas pixel -> low-res cell; then the probability.
    let k = (e.scale / 4.0) as f32;
    let mut data = vec![0f32; (w * h) as usize];
    for y in 0..h as usize {
        for x in 0..w as usize {
            let v = sample(&low, 256, 256, (x as f32 + 0.5) * k, (y as f32 + 0.5) * k);
            data[y * w as usize + x] = 1.0 / (1.0 + (-v.clamp(-30.0, 30.0)).exp());
        }
    }
    Ok(Mask { w, h, data })
}

/// Soft mask (0..1) of the main subject, at the picture's size.
pub fn auto_mask(isnet: &Plan, rgb: &RgbImage) -> Result<Mask> {
    let (w, h) = rgb.dimensions();
    let small = imageops::resize(rgb, 1024, 1024, imageops::FilterType::Triangle);
    let max = small.as_raw().iter().copied().max().unwrap_or(1).max(1) as f32;
    let mut x = vec![0f32; 3 * 1024 * 1024];
    for (px, py, p) in small.enumerate_pixels() {
        let i = py as usize * 1024 + px as usize;
        for c in 0..3 {
            x[c * 1024 * 1024 + i] = p[c] as f32 / max - 0.5;
        }
    }
    let r = isnet.run(tvec!(Tensor::from_shape(&[1, 3, 1024, 1024], &x)?.into()))?;
    let mut pred = flat(&r[0])?;
    let (lo, hi) = pred.iter().fold((f32::MAX, f32::MIN), |(a, b), &v| (a.min(v), b.max(v)));
    let span = (hi - lo).max(1e-6);
    for v in &mut pred {
        *v = (*v - lo) / span;
    }
    Ok(resize_mask(&Mask { w: 1024, h: 1024, data: pred }, w, h))
}

// ---------------------------------------------------------------- mask finishing

/// Separable box blur with radius r, twice (close to a gaussian).
pub fn box_blur(a: &[f32], w: usize, h: usize, r: usize) -> Vec<f32> {
    if r == 0 || w == 0 || h == 0 {
        return a.to_vec();
    }
    let mut cur = a.to_vec();
    let mut tmp = vec![0f32; a.len()];
    let div = (2 * r + 1) as f32;
    for _ in 0..2 {
        // rows
        for y in 0..h {
            let row = &cur[y * w..(y + 1) * w];
            let at = |i: isize| row[i.clamp(0, w as isize - 1) as usize];
            let mut s: f32 = (-(r as isize)..=r as isize).map(at).sum();
            for x in 0..w {
                tmp[y * w + x] = s / div;
                s += at(x as isize + r as isize + 1) - at(x as isize - r as isize);
            }
        }
        // columns
        for x in 0..w {
            let at = |i: isize| tmp[i.clamp(0, h as isize - 1) as usize * w + x];
            let mut s: f32 = (-(r as isize)..=r as isize).map(at).sum();
            for y in 0..h {
                cur[y * w + x] = s / div;
                s += at(y as isize + r as isize + 1) - at(y as isize - r as isize);
            }
        }
    }
    cur
}

/// Grow a soft mask outward by r pixels with round corners (worked at a reduced size, then smoothed).
pub fn dilate(m: &Mask, r: f32) -> Mask {
    if r <= 0.0 {
        return m.clone();
    }
    let f = (r / 6.0).max(1.0);
    let (sw, sh) = (((m.w as f32 / f).round() as u32).max(1), ((m.h as f32 / f).round() as u32).max(1));
    let small = resize_mask(m, sw, sh);
    let rs = r / f;
    let ri = rs.ceil() as isize;
    let (w, h) = (sw as isize, sh as isize);
    let offsets: Vec<(isize, isize)> = (-ri..=ri)
        .flat_map(|dy| (-ri..=ri).map(move |dx| (dx, dy)))
        .filter(|&(dx, dy)| ((dx * dx + dy * dy) as f32) <= rs * rs)
        .collect();
    let mut out = small.data.clone();
    for y in 0..h {
        for x in 0..w {
            let mut best = 0f32;
            for &(dx, dy) in &offsets {
                let (xx, yy) = (x + dx, y + dy);
                if xx >= 0 && yy >= 0 && xx < w && yy < h {
                    best = best.max(small.data[(yy * w + xx) as usize]);
                }
            }
            out[(y * w + x) as usize] = best;
        }
    }
    let up = resize_mask(&Mask { w: sw, h: sh, data: out }, m.w, m.h);
    Mask { w: m.w, h: m.h, data: up.data.iter().map(|v| ((v - 0.5) * 3.0 + 0.5).clamp(0.0, 1.0)).collect() }
}

/// Tighten the soft model output into a clean alpha, optionally with feathered edges.
pub fn finish_mask(m: &Mask, threshold: f32, feather: usize) -> Mask {
    let a: Vec<f32> = m.data.iter().map(|v| ((v - threshold) * 6.0 + 0.5).clamp(0.0, 1.0)).collect();
    let data = if feather > 0 { box_blur(&a, m.w as usize, m.h as usize, feather) } else { a };
    Mask { w: m.w, h: m.h, data }
}

/// Cut `src` by `alpha` (same size), add an optional outline, and crop to what's left.
/// Returns the sticker and where its top-left corner is in `src` pixels (may be negative).
pub fn make_sticker(src: &RgbaImage, alpha: &Mask, outline_px: f32, outline: Option<[f32; 3]>) -> Option<(RgbaImage, (i32, i32))> {
    let (w, h) = (alpha.w as usize, alpha.h as usize);
    let pad = outline.map(|_| outline_px.ceil() as usize).unwrap_or(0) + 2;
    let (pw, ph) = (w + 2 * pad, h + 2 * pad);
    let mut full = vec![0f32; pw * ph];
    for y in 0..h {
        for x in 0..w {
            full[(y + pad) * pw + x + pad] = alpha.at(x, y);
        }
    }
    // Straight RGBA 0..1, the picture's own transparency kept.
    let mut rgba = vec![[0f32; 4]; pw * ph];
    for y in 0..h {
        for x in 0..w {
            let p = src.get_pixel(x as u32, y as u32);
            let i = (y + pad) * pw + x + pad;
            rgba[i] = [p[0] as f32 / 255.0, p[1] as f32 / 255.0, p[2] as f32 / 255.0, p[3] as f32 / 255.0 * full[i]];
        }
    }
    if let (Some(oc), true) = (outline, outline_px > 0.0) {
        let ring = dilate(&Mask { w: pw as u32, h: ph as u32, data: full }, outline_px);
        for (i, px) in rgba.iter_mut().enumerate() {
            let a = px[3];
            let r = ring.data[i];
            let out_a = a + r * (1.0 - a);
            if out_a > 1e-6 {
                for c in 0..3 {
                    px[c] = (px[c] * a + oc[c] * r * (1.0 - a)) / out_a;
                }
            }
            px[3] = out_a;
        }
    }
    let (mut x0, mut y0, mut x1, mut y1) = (usize::MAX, usize::MAX, 0, 0);
    for y in 0..ph {
        for x in 0..pw {
            if rgba[y * pw + x][3] > 0.01 {
                x0 = x0.min(x);
                y0 = y0.min(y);
                x1 = x1.max(x + 1);
                y1 = y1.max(y + 1);
            }
        }
    }
    if x0 == usize::MAX {
        return None;
    }
    let out = RgbaImage::from_fn((x1 - x0) as u32, (y1 - y0) as u32, |x, y| {
        let p = rgba[(y as usize + y0) * pw + x as usize + x0];
        image::Rgba(p.map(|v| (v.clamp(0.0, 1.0) * 255.0 + 0.5) as u8))
    });
    Some((out, (x0 as i32 - pad as i32, y0 as i32 - pad as i32)))
}

/// PNG bytes of a picture (fast compression: for previews and stickers).
pub fn png_bytes(img: &RgbaImage) -> Result<Vec<u8>> {
    use image::codecs::png::{CompressionType, FilterType, PngEncoder};
    use image::ImageEncoder;
    let mut out = Vec::new();
    PngEncoder::new_with_quality(&mut out, CompressionType::Fast, FilterType::Adaptive)
        .write_image(img.as_raw(), img.width(), img.height(), image::ExtendedColorType::Rgba8)?;
    Ok(out)
}

/// A picture as a PNG data URL (for the page).
pub fn png_data_url(img: &RgbaImage) -> Result<String> {
    use base64::Engine;
    Ok(format!("data:image/png;base64,{}", base64::engine::general_purpose::STANDARD.encode(png_bytes(img)?)))
}

// ---------------------------------------------------------------- a cut-out in progress

/// How the sticker looks: edge softness 0-10, an outline colour (or none) and its thickness 1-40
/// (both per mille of the picture's long side, as in the slider).
#[derive(Clone, Debug, serde::Deserialize)]
pub struct Look {
    pub softness: u32,
    pub outline: Option<String>,
    pub thickness: u32,
}

/// One picture being cut out: its working copy, a small preview, and what's selected so far.
pub struct Session {
    pub work: RgbaImage,
    rgb: RgbImage,
    /// Work pixels per original picture pixel.
    pub work_scale: f64,
    pub preview: RgbaImage,
    /// Preview pixels per work pixel.
    pub preview_scale: f64,
    pub embedding: Option<Embedding>,
    pub mask: Option<Mask>,
}

pub const PREVIEW_MAX_SIDE: u32 = 900;

impl Session {
    pub fn new(original: &RgbaImage) -> Session {
        let work = work_image(original);
        let rgb = rgb_on_white(&work);
        let work_scale = work.width() as f64 / original.width() as f64;
        let k = (PREVIEW_MAX_SIDE as f64 / work.width().max(work.height()) as f64).min(1.0);
        let (pw, ph) = (((work.width() as f64 * k).round() as u32).max(1), ((work.height() as f64 * k).round() as u32).max(1));
        let preview = imageops::resize(&work, pw, ph, imageops::FilterType::Triangle);
        let preview_scale = pw as f64 / work.width() as f64;
        Session { work, rgb, work_scale, preview, preview_scale, embedding: None, mask: None }
    }

    pub fn encode(&mut self, models: &TapModels) -> Result<()> {
        if self.embedding.is_none() {
            self.embedding = Some(encode(models, &self.rgb)?);
        }
        Ok(())
    }

    /// Select with taps (work pixels). No taps clears the selection.
    pub fn tap(&mut self, models: &TapModels, points: &[Point]) -> Result<()> {
        self.encode(models)?;
        self.mask = if points.is_empty() { None } else { Some(tap_mask(models, self.embedding.as_ref().unwrap(), points)?) };
        Ok(())
    }

    pub fn auto(&mut self, isnet: &Plan) -> Result<()> {
        self.mask = Some(auto_mask(isnet, &self.rgb)?);
        Ok(())
    }

    /// The sticker, at preview size or at full (work) size.
    pub fn sticker(&self, look: &Look, preview: bool) -> Option<(RgbaImage, (i32, i32))> {
        let raw = self.mask.as_ref()?;
        let (src, scale) = if preview { (&self.preview, self.preview_scale) } else { (&self.work, 1.0) };
        let m = resize_mask(raw, src.width(), src.height());
        let feather = (look.softness as f64 * src.width().max(src.height()) as f64 / 1000.0).round() as usize;
        let alpha = finish_mask(&m, 0.5, feather);
        let long = self.work.width().max(self.work.height()) as f64;
        let outline_px = (look.thickness as f64 / 1000.0 * long * scale) as f32;
        let color = look.outline.as_deref().map(|c| {
            let c = crate::doc::Rgba::hex(c);
            [c.r as f32, c.g as f32, c.b as f32]
        });
        make_sticker(src, &alpha, outline_px, color)
    }
}
