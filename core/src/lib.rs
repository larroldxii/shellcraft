//! Shellcraft's engine: cut geometry, the document model, project files and the
//! print (PDF), PNG and SVG exports. Shared by the Windows and Android apps.

pub mod cutout;
pub mod doc;
pub mod fetch;
pub mod geometry;
pub mod images;
pub mod pdf;
pub mod project;
pub mod raster;
pub mod render;
pub mod svg;

pub use doc::{Document, Layer, Placement, PrintOptions};
pub use geometry::{FitOptions, Geometry, Shapes};
pub use images::ImageStore;
