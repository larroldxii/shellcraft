//! Shellcraft's engine: cut geometry, the document model, project files and the
//! print (PDF), PNG and SVG exports. The Android app has its own copy of all this in Kotlin; both are
//! checked against the same files in tests/reference.

pub mod cutout;
pub mod doc;
pub mod fetch;
pub mod geometry;
pub mod images;
pub mod pdf;
pub mod project;
pub mod raster;
pub mod recovery;
pub mod render;
pub mod svg;

pub use doc::{Document, Layer, Placement, PrintOptions};
pub use geometry::{FitOptions, Geometry, Shapes};
pub use images::ImageStore;
