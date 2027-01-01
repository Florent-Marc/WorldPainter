use std::collections::{HashMap, VecDeque};
use std::fs::{File, OpenOptions};
use std::io::{BufReader, Cursor, Write};
use std::path::Path;

use image::{DynamicImage, ImageBuffer, ImageFormat, ImageReader, Luma};

pub const MIN_HEIGHT: f32 = -64.0;
pub const MAX_HEIGHT: f32 = 320.0;
const MAX_SIDE: u32 = 2048;
const UNDO_CELLS: usize = 2048 * 2048;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Bounds {
    pub min_x: u32,
    pub min_z: u32,
    pub max_x: u32,
    pub max_z: u32,
}

impl Bounds {
    fn include(&mut self, x: u32, z: u32) {
        self.min_x = self.min_x.min(x);
        self.min_z = self.min_z.min(z);
        self.max_x = self.max_x.max(x);
        self.max_z = self.max_z.max(z);
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Brush {
    Raise,
    Lower,
}

pub struct Terrain {
    width: u32,
    depth: u32,
    heights: Vec<u16>,
    stroke: Option<HashMap<usize, u16>>,
    undo: VecDeque<Vec<Change>>,
    redo: Vec<Vec<Change>>,
    undo_cells: usize,
}

struct Change {
    index: usize,
    before: u16,
    after: u16,
}

impl Terrain {
    pub fn from_fn(
        width: u32,
        depth: u32,
        mut height: impl FnMut(u32, u32) -> f32,
    ) -> Option<Self> {
        if width == 0 || depth == 0 || width > MAX_SIDE || depth > MAX_SIDE {
            return None;
        }
        let mut heights = Vec::with_capacity((width * depth) as usize);
        for z in 0..depth {
            for x in 0..width {
                heights.push(encode(height(x, z)));
            }
        }
        Some(Self::from_samples(width, depth, heights))
    }

    fn from_samples(width: u32, depth: u32, heights: Vec<u16>) -> Self {
        Self {
            width,
            depth,
            heights,
            stroke: None,
            undo: VecDeque::new(),
            redo: Vec::new(),
            undo_cells: 0,
        }
    }

    pub fn width(&self) -> u32 {
        self.width
    }
    pub fn depth(&self) -> u32 {
        self.depth
    }

    pub fn height(&self, x: u32, z: u32) -> Option<f32> {
        if x < self.width && z < self.depth {
            Some(decode(self.heights[(z * self.width + x) as usize]))
        } else {
            None
        }
    }

    pub fn open_png(path: &Path) -> Result<Self, image::ImageError> {
        let mut reader =
            ImageReader::with_format(BufReader::new(File::open(path)?), ImageFormat::Png);
        let mut limits = image::Limits::default();
        limits.max_image_width = Some(MAX_SIDE);
        limits.max_image_height = Some(MAX_SIDE);
        limits.max_alloc = Some(64 * 1024 * 1024);
        reader.limits(limits);
        let image = reader.decode()?;
        let samples = if matches!(
            image,
            DynamicImage::ImageLuma16(_)
                | DynamicImage::ImageLumaA16(_)
                | DynamicImage::ImageRgb16(_)
                | DynamicImage::ImageRgba16(_)
        ) {
            image.into_luma16()
        } else {
            let luma = image.into_luma8();
            let (width, depth) = luma.dimensions();
            let samples = luma
                .into_raw()
                .into_iter()
                .map(|value| encode(f32::from(value)))
                .collect();
            return Ok(Self::from_samples(width, depth, samples));
        };
        let (width, depth) = samples.dimensions();
        Ok(Self::from_samples(width, depth, samples.into_raw()))
    }

    pub fn save_png(&self, path: &Path) -> Result<(), image::ImageError> {
        let pixels =
            ImageBuffer::<Luma<u16>, _>::from_raw(self.width, self.depth, self.heights.clone())
                .expect("terrain samples match its dimensions");
        let mut encoded = Cursor::new(Vec::new());
        DynamicImage::ImageLuma16(pixels).write_to(&mut encoded, ImageFormat::Png)?;
        let mut file = OpenOptions::new().write(true).create_new(true).open(path)?;
        if let Err(error) = file.write_all(encoded.get_ref()) {
            drop(file);
            let _ = std::fs::remove_file(path);
            return Err(error.into());
        }
        Ok(())
    }

    pub fn begin_stroke(&mut self) {
        self.finish_stroke();
        self.stroke = Some(HashMap::new());
    }

    pub fn dab(
        &mut self,
        x: f32,
        z: f32,
        radius: u32,
        strength: f32,
        brush: Brush,
    ) -> Option<Bounds> {
        let stroke = self.stroke.as_mut()?;
        if !x.is_finite()
            || !z.is_finite()
            || !strength.is_finite()
            || strength <= 0.0
            || !(1..=128).contains(&radius)
        {
            return None;
        }
        let r = radius as f32;
        let x_min = ((x - r).floor() as i32).max(0);
        let x_max = ((x + r).ceil() as i32).min(self.width as i32 - 1);
        let z_min = ((z - r).floor() as i32).max(0);
        let z_max = ((z + r).ceil() as i32).min(self.depth as i32 - 1);
        let delta = if brush == Brush::Raise {
            strength
        } else {
            -strength
        };
        let mut bounds = None;
        for row in z_min..=z_max {
            for column in x_min..=x_max {
                let falloff = 1.0 - (x - (column as f32 + 0.5)).hypot(z - (row as f32 + 0.5)) / r;
                if falloff <= 0.0 {
                    continue;
                }
                let index = row as usize * self.width as usize + column as usize;
                let before = self.heights[index];
                let after = encode(decode(before) + falloff * delta);
                if before != after {
                    stroke.entry(index).or_insert(before);
                    self.heights[index] = after;
                    include(&mut bounds, column as u32, row as u32);
                }
            }
        }
        bounds
    }

    pub fn finish_stroke(&mut self) {
        let Some(stroke) = self.stroke.take() else {
            return;
        };
        let changes: Vec<_> = stroke
            .into_iter()
            .filter_map(|(index, before)| {
                let after = self.heights[index];
                (before != after).then_some(Change {
                    index,
                    before,
                    after,
                })
            })
            .collect();
        if changes.is_empty() {
            return;
        }
        self.redo.clear();
        self.undo_cells += changes.len();
        self.undo.push_back(changes);
        while self.undo_cells > UNDO_CELLS || self.undo.len() > 64 {
            self.undo_cells -= self.undo.pop_front().unwrap().len();
        }
    }

    pub fn can_undo(&self) -> bool {
        !self.undo.is_empty()
    }
    pub fn can_redo(&self) -> bool {
        !self.redo.is_empty()
    }

    pub fn undo(&mut self) -> Option<Bounds> {
        self.finish_stroke();
        let changes = self.undo.pop_back()?;
        self.undo_cells -= changes.len();
        let bounds = self.apply(&changes, false);
        self.redo.push(changes);
        bounds
    }

    pub fn redo(&mut self) -> Option<Bounds> {
        self.finish_stroke();
        let changes = self.redo.pop()?;
        let bounds = self.apply(&changes, true);
        self.undo_cells += changes.len();
        self.undo.push_back(changes);
        bounds
    }

    fn apply(&mut self, changes: &[Change], forward: bool) -> Option<Bounds> {
        let mut bounds = None;
        for change in changes {
            self.heights[change.index] = if forward { change.after } else { change.before };
            include(
                &mut bounds,
                change.index as u32 % self.width,
                change.index as u32 / self.width,
            );
        }
        bounds
    }
}

fn include(bounds: &mut Option<Bounds>, x: u32, z: u32) {
    bounds
        .get_or_insert(Bounds {
            min_x: x,
            min_z: z,
            max_x: x,
            max_z: z,
        })
        .include(x, z);
}

fn encode(height: f32) -> u16 {
    ((height - MIN_HEIGHT) / (MAX_HEIGHT - MIN_HEIGHT) * f32::from(u16::MAX)).round() as u16
}

fn decode(sample: u16) -> f32 {
    MIN_HEIGHT + f32::from(sample) / f32::from(u16::MAX) * (MAX_HEIGHT - MIN_HEIGHT)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn grouped_brush_edits_restore_exact_samples_and_clear_redo_on_new_edit() {
        let mut terrain = Terrain::from_fn(11, 6, |_, _| 70.0).unwrap();
        let original = terrain.heights.clone();
        terrain.begin_stroke();
        assert_eq!(
            terrain.dab(0.5, 0.5, 3, 10.0, Brush::Raise).unwrap().min_x,
            0
        );
        terrain.dab(1.5, 0.5, 3, 10.0, Brush::Raise);
        terrain.finish_stroke();
        let raised = terrain.heights.clone();
        assert!(terrain.height(0, 0).unwrap() > 80.0);
        assert!(terrain.undo().is_some());
        assert_eq!(terrain.heights, original);
        assert!(terrain.undo().is_none());
        assert!(terrain.redo().is_some());
        assert_eq!(terrain.heights, raised);
        terrain.undo();
        terrain.begin_stroke();
        terrain.dab(3.5, 3.5, 2, 10.0, Brush::Lower);
        terrain.finish_stroke();
        assert!(!terrain.can_redo());
        assert!(terrain.height(3, 3).unwrap() < 65.0);
    }

    #[test]
    fn png_roundtrip_preserves_negative_and_fractional_height_samples() {
        let terrain =
            Terrain::from_fn(5, 2, |x, z| -30.0 + x as f32 * 0.15 + z as f32 * 250.0).unwrap();
        let directory =
            std::env::temp_dir().join(format!("worldpainter-terrain-test-{}", std::process::id()));
        std::fs::create_dir(&directory).unwrap();
        let path = directory.join("terrain.png");
        terrain.save_png(&path).unwrap();
        let restored = Terrain::open_png(&path).unwrap();
        assert_eq!(restored.heights, terrain.heights);
        assert!(terrain.save_png(&path).is_err());
        let path8 = directory.join("8bit.png");
        image::GrayImage::from_raw(2, 1, vec![14, 255])
            .unwrap()
            .save(&path8)
            .unwrap();
        let restored8 = Terrain::open_png(&path8).unwrap();
        assert!((restored8.height(0, 0).unwrap() - 14.0).abs() < 0.004);
        assert!((restored8.height(1, 0).unwrap() - 255.0).abs() < 0.004);
        std::fs::remove_dir_all(directory).unwrap();
    }
}
