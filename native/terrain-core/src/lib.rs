use std::collections::{HashMap, VecDeque};
use std::fs::{File, OpenOptions};
use std::io::{self, BufReader, Cursor, Read, Write};
use std::path::Path;
use std::sync::atomic::{AtomicU64, Ordering};

use image::{DynamicImage, ImageBuffer, ImageFormat, ImageReader, Luma};

mod hills;
mod minecraft;
mod minecraft_import;
pub mod world_project;
pub use hills::HillSettings;
pub use minecraft_import::ChunkArea;
pub const MIN_HEIGHT: f32 = -64.0;
pub const MAX_HEIGHT: f32 = 320.0;
pub const TILE_SIZE: u32 = 128;
const TERRAIN_V1: [u8; 8] = *b"WPTILE01";
const TERRAIN_V2: [u8; 8] = *b"WPTILE02";
const TERRAIN_V3: [u8; 8] = *b"WPTILE03";
const TERRAIN_V4: [u8; 8] = *b"WPTILE04";
const TERRAIN_V5: [u8; 8] = *b"WPTILE05";
const TERRAIN_V6: [u8; 8] = *b"WPTILE06";
const DRY: i16 = i16::MIN;
pub const MAX_SIDE: u32 = 2048;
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

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
#[repr(u8)]
pub enum Material {
    #[default]
    Automatic,
    Grass,
    Dirt,
    Stone,
    Sand,
    Gravel,
}

impl Material {
    pub const ALL: [Self; 6] = [
        Self::Automatic,
        Self::Grass,
        Self::Dirt,
        Self::Stone,
        Self::Sand,
        Self::Gravel,
    ];

    fn from_byte(value: u8) -> Option<Self> {
        match value {
            0 => Some(Self::Automatic),
            1 => Some(Self::Grass),
            2 => Some(Self::Dirt),
            3 => Some(Self::Stone),
            4 => Some(Self::Sand),
            5 => Some(Self::Gravel),
            _ => None,
        }
    }
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
#[repr(u8)]
pub enum Biome {
    #[default]
    Automatic = 0,
    Plains = 1,
    Forest = 2,
    Desert = 3,
    Swamp = 4,
    Taiga = 5,
    SnowyPlains = 6,
    Ocean = 7,
}

impl Biome {
    pub const ALL: [Self; 8] = [
        Self::Automatic,
        Self::Plains,
        Self::Forest,
        Self::Desert,
        Self::Swamp,
        Self::Taiga,
        Self::SnowyPlains,
        Self::Ocean,
    ];

    pub fn label(self) -> &'static str {
        match self {
            Self::Automatic => "Automatic",
            Self::Plains => "Plains",
            Self::Forest => "Forest",
            Self::Desert => "Desert",
            Self::Swamp => "Swamp",
            Self::Taiga => "Taiga",
            Self::SnowyPlains => "Snowy plains",
            Self::Ocean => "Ocean",
        }
    }

    fn from_byte(value: u8) -> Option<Self> {
        Self::ALL.get(value as usize).copied()
    }
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Brush {
    Raise,
    Lower,
    Smooth,
    Flatten(f32),
    Paint(Material),
    Water(i16),
    Drain,
    Biome(Biome),
    Woodland(u8),
    Selection(bool),
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum BrushShape {
    #[default]
    Circle,
    Square,
    Diamond,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum BrushFalloff {
    #[default]
    Linear,
    Smooth,
    Hard,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct BrushTip {
    pub shape: BrushShape,
    pub falloff: BrushFalloff,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum WaterFilter {
    #[default]
    Any,
    Dry,
    Submerged,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum SelectionFilter {
    #[default]
    Any,
    Inside,
    Outside,
}

#[derive(Clone, Copy, Debug, Default)]
pub struct BrushFilter {
    pub selection: SelectionFilter,
    /// Inclusive altitude bounds in blocks.
    pub altitude: Option<(i16, i16)>,
    /// Inclusive slope bounds in degrees, between 0 and 90.
    pub slope: Option<(u8, u8)>,
    pub water: WaterFilter,
    pub material: Option<Material>,
    pub biome: Option<Biome>,
    /// Inclusive woodland density bounds, 0 to 100 percent.
    pub woodland: Option<(u8, u8)>,
}

impl BrushFilter {
    pub fn is_active(self) -> bool {
        self.selection != SelectionFilter::Any
            || self.altitude.is_some()
            || self.slope.is_some()
            || self.water != WaterFilter::Any
            || self.material.is_some()
            || self.biome.is_some()
            || self.woodland.is_some()
    }
}

impl BrushTip {
    fn weight(self, dx: f32, dz: f32, radius: f32) -> f32 {
        let distance = match self.shape {
            BrushShape::Circle => dx.hypot(dz),
            BrushShape::Square => dx.abs().max(dz.abs()),
            BrushShape::Diamond => dx.abs() + dz.abs(),
        };
        let linear = 1.0 - distance / radius;
        if linear <= 0.0 {
            return 0.0;
        }
        match self.falloff {
            BrushFalloff::Linear => linear,
            BrushFalloff::Smooth => linear * linear * (3.0 - 2.0 * linear),
            BrushFalloff::Hard => 1.0,
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
struct Cell {
    selected: bool,
    height: u16,
    material: Material,
    water: i16,
    biome: Biome,
    woodland: u8,
}

struct Tile {
    width: u32,
    cells: Vec<Cell>,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
#[repr(u8)]
pub enum WorldDimension {
    #[default]
    Overworld,
    Nether,
    End,
}

#[derive(Clone, Copy, Debug)]
pub struct MergeFields {
    pub height: bool,
    pub material: bool,
    pub water: bool,
    pub biome: bool,
    pub woodland: bool,
}

impl Default for MergeFields {
    fn default() -> Self {
        Self {
            height: true,
            material: true,
            water: true,
            biome: true,
            woodland: true,
        }
    }
}

impl MergeFields {
    pub fn any(self) -> bool {
        self.height || self.material || self.water || self.biome || self.woodland
    }

    fn overlay(self, from: Cell, to: Cell) -> Cell {
        Cell {
            height: if self.height { from.height } else { to.height },
            material: if self.material {
                from.material
            } else {
                to.material
            },
            water: if self.water { from.water } else { to.water },
            biome: if self.biome { from.biome } else { to.biome },
            selected: to.selected,
            woodland: if self.woodland {
                from.woodland
            } else {
                to.woodland
            },
        }
    }
}

#[derive(Clone, Copy, Debug)]
pub enum MirrorAxis {
    X,
    Z,
}

#[derive(Clone, Copy, Debug)]
pub enum Rotation {
    Clockwise,
    Counterclockwise,
    HalfTurn,
}

pub struct Terrain {
    pub dimension: WorldDimension,
    width: u32,
    depth: u32,
    tiles_wide: u32,
    tiles: Vec<Tile>,
    stroke: Option<HashMap<usize, Cell>>,
    undo: VecDeque<HistoryEntry>,
    redo: Vec<HistoryEntry>,
    undo_cells: usize,
}

struct Change {
    index: usize,
    before: Cell,
    after: Cell,
}

struct TerrainGrid {
    width: u32,
    depth: u32,
    tiles_wide: u32,
    tiles: Vec<Tile>,
}

enum HistoryEntry {
    Columns(Vec<Change>),
    Grid { grid: TerrainGrid, cost: usize },
}

impl HistoryEntry {
    fn cost(&self) -> usize {
        match self {
            Self::Columns(changes) => changes.len(),
            Self::Grid { cost, .. } => *cost,
        }
    }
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
        Some(Self::from_cells(width, depth, |x, z| Cell {
            height: encode(height(x, z)),
            material: Material::Automatic,
            biome: Biome::Automatic,
            selected: false,
            woodland: 0,
            water: DRY,
        }))
    }

    /// Copy the rectangle starting at the given old map coordinates.
    /// Cells outside the old map start dry at the requested elevation.
    pub fn resized(
        &self,
        (width, depth): (u32, u32),
        (origin_x, origin_z): (i32, i32),
        fill_height: f32,
    ) -> Option<Self> {
        if !(1..=MAX_SIDE).contains(&width)
            || !(1..=MAX_SIDE).contains(&depth)
            || !fill_height.is_finite()
        {
            return None;
        }
        let fill = Cell {
            height: encode(fill_height.clamp(MIN_HEIGHT, MAX_HEIGHT)),
            material: Material::Automatic,
            water: DRY,
            biome: Biome::Automatic,
            selected: false,
            woodland: 0,
        };
        let mut terrain = Self::from_cells(width, depth, |x, z| {
            let old_x = i64::from(origin_x) + i64::from(x);
            let old_z = i64::from(origin_z) + i64::from(z);
            if (0..i64::from(self.width)).contains(&old_x)
                && (0..i64::from(self.depth)).contains(&old_z)
            {
                self.cell(old_x as u32, old_z as u32)
            } else {
                fill
            }
        });
        terrain.dimension = self.dimension;
        Some(terrain)
    }

    /// Resize the active terrain as a single undoable operation.
    pub fn resize(&mut self, size: (u32, u32), origin: (i32, i32), fill_height: f32) -> bool {
        if size == (self.width, self.depth) && origin == (0, 0) {
            return false;
        }
        let Some(resized) = self.resized(size, origin, fill_height) else {
            return false;
        };
        self.record_grid_change(resized);
        true
    }

    /// Overlay source columns at the given destination coordinates, clipping to this map.
    /// The destination keeps its dimensions and its dimension identifier. A change to
    /// any number of columns is recorded as one undoable operation.
    pub fn merge_from(&mut self, source: &Self, origin: (i32, i32)) -> Option<Bounds> {
        self.merge_selected_from(source, origin, MergeFields::default())
    }

    /// Overlay only the selected terrain fields. An empty selection makes no change.
    pub fn merge_selected_from(
        &mut self,
        source: &Self,
        (x, z): (i32, i32),
        fields: MergeFields,
    ) -> Option<Bounds> {
        if !fields.any() {
            return None;
        }
        let x = i64::from(x);
        let z = i64::from(z);
        let x_start = x.max(0);
        let z_start = z.max(0);
        let x_end = (x + i64::from(source.width)).min(i64::from(self.width));
        let z_end = (z + i64::from(source.depth)).min(i64::from(self.depth));
        if x_start >= x_end || z_start >= z_end {
            return None;
        }
        self.finish_stroke();

        let mut changes = Vec::new();
        let mut bounds = None;
        for row in z_start..z_end {
            for column in x_start..x_end {
                let (dx, dz) = (column as u32, row as u32);
                let before = self.cell(dx, dz);
                let after =
                    fields.overlay(source.cell((column - x) as u32, (row - z) as u32), before);
                if before != after {
                    self.write_cell(dx, dz, after);
                    changes.push(Change {
                        index: (dz * self.width + dx) as usize,
                        before,
                        after,
                    });
                    include(&mut bounds, dx, dz);
                }
            }
        }
        if !changes.is_empty() {
            self.record(HistoryEntry::Columns(changes));
        }
        bounds
    }

    /// Reverse the X or Z coordinates of all columns as one undoable operation.
    pub fn mirror(&mut self, axis: MirrorAxis) -> bool {
        let reflected = Self::from_cells(self.width, self.depth, |x, z| match axis {
            MirrorAxis::X => self.cell(self.width - 1 - x, z),
            MirrorAxis::Z => self.cell(x, self.depth - 1 - z),
        });
        self.record_reorientation(reflected)
    }

    /// Rotate clockwise or counterclockwise as viewed from above, with north at the top.
    /// A quarter turn swaps the width and depth.
    pub fn rotate(&mut self, rotation: Rotation) -> bool {
        let (width, depth) = match rotation {
            Rotation::HalfTurn => (self.width, self.depth),
            Rotation::Clockwise | Rotation::Counterclockwise => (self.depth, self.width),
        };
        let rotated = Self::from_cells(width, depth, |x, z| match rotation {
            Rotation::Clockwise => self.cell(z, self.depth - 1 - x),
            Rotation::Counterclockwise => self.cell(self.width - 1 - z, x),
            Rotation::HalfTurn => self.cell(self.width - 1 - x, self.depth - 1 - z),
        });
        self.record_reorientation(rotated)
    }

    fn record_reorientation(&mut self, terrain: Self) -> bool {
        if self.width == terrain.width
            && self.depth == terrain.depth
            && self.cells().eq(terrain.cells())
        {
            return false;
        }
        self.record_grid_change(terrain);
        true
    }

    /// Resample a map and scale the relief around a fixed elevation as one history entry.
    /// Heights are interpolated, while other fields come from the nearest source column.
    pub fn scale(
        &mut self,
        (width, depth): (u32, u32),
        height_percent: u16,
        pivot_y: i16,
    ) -> Result<bool, &'static str> {
        if !(1..=MAX_SIDE).contains(&width) || !(1..=MAX_SIDE).contains(&depth) {
            return Err("Invalid terrain dimensions.");
        }
        if !(MIN_HEIGHT as i16..=MAX_HEIGHT as i16).contains(&pivot_y) {
            return Err("Reference altitude is outside the terrain limits.");
        }
        if (width, depth) == (self.width, self.depth) && height_percent == 100 {
            return Ok(false);
        }

        let x_samples = scale_axis(self.width, width);
        let z_samples = scale_axis(self.depth, depth);
        let pivot = (f64::from(pivot_y) - f64::from(MIN_HEIGHT)) * f64::from(u16::MAX)
            / f64::from(MAX_HEIGHT - MIN_HEIGHT);
        let factor = f64::from(height_percent) / 100.0;
        let interpolate = |start: f64, end: f64, fraction| start + (end - start) * fraction;
        let mut out_of_range = false;
        let scaled = Self::from_cells(width, depth, |x, z| {
            let (left, right, tx) = x_samples[x as usize];
            let (top, bottom, tz) = z_samples[z as usize];
            let upper = interpolate(
                f64::from(self.cell(left, top).height),
                f64::from(self.cell(right, top).height),
                tx,
            );
            let lower = interpolate(
                f64::from(self.cell(left, bottom).height),
                f64::from(self.cell(right, bottom).height),
                tx,
            );
            let sample = interpolate(upper, lower, tz);
            let height = (pivot + (sample - pivot) * factor).round();
            out_of_range |= !(0.0..=f64::from(u16::MAX)).contains(&height);

            let mut cell = self.cell(
                if tx < 0.5 { left } else { right },
                if tz < 0.5 { top } else { bottom },
            );
            cell.height = height as u16;
            cell
        });
        if out_of_range {
            return Err("Scaled elevations would exceed Y −64 to 320.");
        }
        Ok(self.record_reorientation(scaled))
    }

    pub fn selection_bounds(&self) -> Option<Bounds> {
        let mut bounds = None;
        for (index, cell) in self.cells().enumerate() {
            if cell.selected {
                include(
                    &mut bounds,
                    index as u32 % self.width,
                    index as u32 / self.width,
                );
            }
        }
        bounds
    }

    /// Copy the selected columns so their bounding rectangle starts at the target.
    /// Selection holes and destination selection flags are kept, including when regions overlap.
    pub fn copy_selection(
        &mut self,
        target: (i32, i32),
        fields: MergeFields,
        replace_woodland: bool,
    ) -> Option<Bounds> {
        self.copy_selection_with_blend(target, fields, replace_woodland, false)
    }

    /// Optionally blend the first 16 blocks of the selection boundary, as in WorldPainter Java.
    pub fn copy_selection_with_blend(
        &mut self,
        target: (i32, i32),
        fields: MergeFields,
        replace_woodland: bool,
        blend_edges: bool,
    ) -> Option<Bounds> {
        if !fields.any() {
            return None;
        }
        let source = self.selection_bounds()?;
        let dx = i64::from(target.0) - i64::from(source.min_x);
        let dz = i64::from(target.1) - i64::from(source.min_z);
        if dx == 0 && dz == 0 {
            return None;
        }
        let left = i64::from(source.min_x).max(-dx);
        let right = i64::from(source.max_x).min(i64::from(self.width - 1) - dx);
        let top = i64::from(source.min_z).max(-dz);
        let bottom = i64::from(source.max_z).min(i64::from(self.depth - 1) - dz);
        let distances = blend_edges.then(|| self.vertical_selection_distances());
        let mut random = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map_or(1, |elapsed| (elapsed.as_nanos() as u64).max(1));
        let mut changes = Vec::new();
        for row in top..=bottom {
            for column in left..=right {
                let from = self.cell(column as u32, row as u32);
                if !from.selected {
                    continue;
                }
                let x = (column + dx) as u32;
                let z = (row + dz) as u32;
                let before = self.cell(x, z);
                let blend = distances.as_ref().map_or(1.0, |distances| {
                    let distance =
                        self.selection_edge_distance(distances, column as u32, row as u32);
                    ((1.0 - (distance * std::f64::consts::PI / 16.0).cos()) / 2.0) as f32
                });
                let after = blend_selection_column(
                    from,
                    before,
                    fields,
                    replace_woodland,
                    blend,
                    &mut random,
                );
                if before != after {
                    changes.push(Change {
                        index: (z * self.width + x) as usize,
                        before,
                        after,
                    });
                }
            }
        }
        if changes.is_empty() {
            return None;
        }
        self.finish_stroke();
        let bounds = self.apply(&changes, true);
        self.record(HistoryEntry::Columns(changes));
        bounds
    }

    fn vertical_selection_distances(&self) -> Vec<u8> {
        let mut distances = vec![0; (self.width * self.depth) as usize];
        for x in 0..self.width {
            let mut distance = 0_u8;
            for z in 0..self.depth {
                distance = if self.is_selected(x, z) {
                    (distance + 1).min(16)
                } else {
                    0
                };
                distances[(z * self.width + x) as usize] = distance;
            }
            distance = 0;
            for z in (0..self.depth).rev() {
                distance = if self.is_selected(x, z) {
                    (distance + 1).min(16)
                } else {
                    0
                };
                let entry = &mut distances[(z * self.width + x) as usize];
                *entry = (*entry).min(distance);
            }
        }
        distances
    }

    fn selection_edge_distance(&self, distances: &[u8], x: u32, z: u32) -> f64 {
        // A column's nearest unselected row suffices for the Euclidean distance.
        let edge = (x + 1).min(self.width - x).min(16);
        let mut best = edge * edge;
        let row = (z * self.width) as usize;
        for column in x.saturating_sub(15)..=(x + 15).min(self.width - 1) {
            let dx = x.abs_diff(column);
            if dx * dx < best {
                let dz = u32::from(distances[row + column as usize]);
                best = best.min(dx * dx + dz * dz);
            }
        }
        f64::from(best).sqrt()
    }

    /// Shift every ground sample, optionally moving stored water levels too.
    /// Returns false if the shift is zero or would exceed the supported height range.
    pub fn shift_height(&mut self, blocks: i16, move_water: bool) -> bool {
        if blocks == 0 {
            return false;
        }
        let offset =
            (f32::from(blocks) * f32::from(u16::MAX) / (MAX_HEIGHT - MIN_HEIGHT)).round() as i32;
        let shift_water = |water: i16| i32::from(water) + i32::from(blocks);
        let water_bounds = MIN_HEIGHT as i32..=MAX_HEIGHT as i32;
        if self.tiles.iter().flat_map(|tile| &tile.cells).any(|cell| {
            u16::try_from(i32::from(cell.height) + offset).is_err()
                || (move_water
                    && cell.water != DRY
                    && !water_bounds.contains(&shift_water(cell.water)))
        }) {
            return false;
        }
        let shifted = Self::from_cells(self.width, self.depth, |x, z| {
            let mut cell = self.cell(x, z);
            cell.height = (i32::from(cell.height) + offset) as u16;
            if move_water && cell.water != DRY {
                cell.water = shift_water(cell.water) as i16;
            }
            cell
        });
        self.record_grid_change(shifted);
        true
    }

    fn record_grid_change(&mut self, replacement: Self) {
        self.finish_stroke();
        let mut grid = TerrainGrid {
            width: replacement.width,
            depth: replacement.depth,
            tiles_wide: replacement.tiles_wide,
            tiles: replacement.tiles,
        };
        let cost = (self.width * self.depth).max(grid.width * grid.depth) as usize;
        self.swap_grid(&mut grid);
        self.record(HistoryEntry::Grid { grid, cost });
    }

    fn swap_grid(&mut self, grid: &mut TerrainGrid) {
        std::mem::swap(&mut self.width, &mut grid.width);
        std::mem::swap(&mut self.depth, &mut grid.depth);
        std::mem::swap(&mut self.tiles_wide, &mut grid.tiles_wide);
        std::mem::swap(&mut self.tiles, &mut grid.tiles);
    }

    fn from_samples(width: u32, depth: u32, heights: Vec<u16>) -> Self {
        Self::from_cells(width, depth, |x, z| Cell {
            height: heights[(z * width + x) as usize],
            material: Material::Automatic,
            biome: Biome::Automatic,
            selected: false,
            woodland: 0,
            water: DRY,
        })
    }

    fn from_cells(width: u32, depth: u32, mut sample: impl FnMut(u32, u32) -> Cell) -> Self {
        let tiles_wide = width.div_ceil(TILE_SIZE);
        let mut tiles = Vec::new();
        for tz in 0..depth.div_ceil(TILE_SIZE) {
            for tx in 0..tiles_wide {
                let x = tx * TILE_SIZE;
                let z = tz * TILE_SIZE;
                let tile_width = (width - x).min(TILE_SIZE);
                let tile_depth = (depth - z).min(TILE_SIZE);
                let mut cells = Vec::with_capacity((tile_width * tile_depth) as usize);
                for row in z..z + tile_depth {
                    for column in x..x + tile_width {
                        cells.push(sample(column, row));
                    }
                }
                tiles.push(Tile {
                    width: tile_width,
                    cells,
                });
            }
        }
        Self {
            dimension: WorldDimension::default(),
            width,
            depth,
            tiles_wide,
            tiles,
            stroke: None,
            undo: VecDeque::new(),
            redo: Vec::new(),
            undo_cells: 0,
        }
    }

    fn location(&self, x: u32, z: u32) -> (usize, usize) {
        let tile = ((z / TILE_SIZE) * self.tiles_wide + x / TILE_SIZE) as usize;
        let cell = ((z % TILE_SIZE) * self.tiles[tile].width + x % TILE_SIZE) as usize;
        (tile, cell)
    }

    fn cell(&self, x: u32, z: u32) -> Cell {
        let (tile, cell) = self.location(x, z);
        self.tiles[tile].cells[cell]
    }

    fn write_cell(&mut self, x: u32, z: u32, value: Cell) {
        let (tile, cell) = self.location(x, z);
        self.tiles[tile].cells[cell] = value;
    }

    fn cells(&self) -> impl Iterator<Item = Cell> + '_ {
        (0..self.depth).flat_map(move |z| (0..self.width).map(move |x| self.cell(x, z)))
    }

    pub fn width(&self) -> u32 {
        self.width
    }
    pub fn depth(&self) -> u32 {
        self.depth
    }

    pub fn height(&self, x: u32, z: u32) -> Option<f32> {
        if x < self.width && z < self.depth {
            Some(decode(self.cell(x, z).height))
        } else {
            None
        }
    }

    pub fn material(&self, x: u32, z: u32) -> Option<Material> {
        (x < self.width && z < self.depth).then(|| self.cell(x, z).material)
    }

    pub fn biome(&self, x: u32, z: u32) -> Option<Biome> {
        (x < self.width && z < self.depth).then(|| self.cell(x, z).biome)
    }

    pub fn is_selected(&self, x: u32, z: u32) -> bool {
        x < self.width && z < self.depth && self.cell(x, z).selected
    }

    pub fn woodland(&self, x: u32, z: u32) -> Option<u8> {
        (x < self.width && z < self.depth).then(|| self.cell(x, z).woodland)
    }

    pub fn water_level(&self, x: u32, z: u32) -> Option<i16> {
        if x >= self.width || z >= self.depth {
            return None;
        }
        let level = self.cell(x, z).water;
        (level != DRY).then_some(level)
    }

    /// Set up a water plane in a newly generated terrain, without adding an undo step.
    pub fn from_fn_with_water(
        width: u32,
        depth: u32,
        level: i16,
        mut height: impl FnMut(u32, u32) -> f32,
    ) -> Option<Self> {
        if !(1..=MAX_SIDE).contains(&width)
            || !(1..=MAX_SIDE).contains(&depth)
            || !valid_water(level)
            || level == DRY
        {
            return None;
        }
        Some(Self::from_cells(width, depth, |x, z| {
            let height = encode(height(x, z));
            Cell {
                height,
                material: Material::Automatic,
                biome: Biome::Automatic,
                selected: false,
                woodland: 0,
                water: if decode(height) < f32::from(level) {
                    level
                } else {
                    DRY
                },
            }
        }))
    }

    pub fn open_project(path: &Path) -> io::Result<Self> {
        Self::read_project(BufReader::new(File::open(path)?))
    }

    pub fn read_project(mut reader: impl Read) -> io::Result<Self> {
        let mut header = [0; 16];
        reader.read_exact(&mut header)?;
        let width = u32::from_le_bytes(header[8..12].try_into().unwrap());
        let depth = u32::from_le_bytes(header[12..16].try_into().unwrap());
        let version = header[..8].try_into().unwrap();
        let stride = match version {
            TERRAIN_V1 => 3,
            TERRAIN_V2 => 5,
            TERRAIN_V3 => 6,
            TERRAIN_V4 | TERRAIN_V5 | TERRAIN_V6 => 7,
            _ => 0,
        };
        if stride == 0 || !(1..=MAX_SIDE).contains(&width) || !(1..=MAX_SIDE).contains(&depth) {
            return Err(io::Error::new(
                io::ErrorKind::InvalidData,
                "Invalid Rust terrain project header",
            ));
        }
        let dimension = if matches!(version, TERRAIN_V5 | TERRAIN_V6) {
            let mut dimension = [0];
            reader.read_exact(&mut dimension)?;
            match dimension[0] {
                0 => WorldDimension::Overworld,
                1 => WorldDimension::Nether,
                2 => WorldDimension::End,
                _ => {
                    return Err(io::Error::new(
                        io::ErrorKind::InvalidData,
                        "Unknown WPT dimension",
                    ))
                }
            }
        } else {
            WorldDimension::Overworld
        };
        let selection_encoded = version == TERRAIN_V6;
        let woodland_mask = if selection_encoded { 0x7f } else { 0xff };
        let mut data = vec![0; (width * depth) as usize * stride];
        reader.read_exact(&mut data)?;
        if reader.read(&mut [0])? != 0
            || data.chunks_exact(stride).any(|cell| {
                Material::from_byte(cell[2]).is_none()
                    || !valid_water(read_water(cell))
                    || read_biome(cell).is_none()
                    || (read_woodland(cell) & woodland_mask) > 100
            })
        {
            return Err(io::Error::new(
                io::ErrorKind::InvalidData,
                "Invalid Rust terrain project data",
            ));
        }
        let mut terrain = Self::from_cells(width, depth, |x, z| {
            let offset = (z * width + x) as usize * stride;
            let cell = &data[offset..offset + stride];
            Cell {
                height: u16::from_le_bytes([cell[0], cell[1]]),
                material: Material::from_byte(cell[2]).unwrap(),
                water: read_water(cell),
                biome: read_biome(cell).unwrap(),
                selected: selection_encoded && read_woodland(cell) & 0x80 != 0,
                woodland: read_woodland(cell) & woodland_mask,
            }
        });
        terrain.dimension = dimension;
        Ok(terrain)
    }

    pub fn save_project(&self, path: &Path) -> io::Result<()> {
        write_new(path, &self.project_bytes())
    }

    /// Replace an existing project after its new contents have been written and synced.
    pub fn replace_project(&self, path: &Path) -> io::Result<()> {
        replace_project_bytes(path, &self.project_bytes())
    }

    pub fn write_project(&self, mut writer: impl Write) -> io::Result<()> {
        writer.write_all(&self.project_bytes())
    }

    fn project_bytes(&self) -> Vec<u8> {
        let selection_encoded = self.cells().any(|cell| cell.selected);
        let tagged = selection_encoded || self.dimension != WorldDimension::Overworld;
        let mut bytes =
            Vec::with_capacity(16 + usize::from(tagged) + (self.width * self.depth * 7) as usize);
        bytes.extend(if selection_encoded {
            TERRAIN_V6
        } else if tagged {
            TERRAIN_V5
        } else {
            TERRAIN_V4
        });
        bytes.extend(self.width.to_le_bytes());
        bytes.extend(self.depth.to_le_bytes());
        if tagged {
            bytes.push(self.dimension as u8);
        }
        for cell in self.cells() {
            bytes.extend(cell.height.to_le_bytes());
            bytes.push(cell.material as u8);
            bytes.extend(cell.water.to_le_bytes());
            bytes.push(cell.biome as u8);
            bytes.push(cell.woodland | if cell.selected { 0x80 } else { 0 });
        }
        bytes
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
        let pixels = ImageBuffer::<Luma<u16>, _>::from_raw(
            self.width,
            self.depth,
            self.cells().map(|cell| cell.height).collect(),
        )
        .expect("terrain samples match its dimensions");
        let mut encoded = Cursor::new(Vec::new());
        DynamicImage::ImageLuma16(pixels).write_to(&mut encoded, ImageFormat::Png)?;
        write_new(path, encoded.get_ref())?;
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
        self.dab_with_tip((x, z), radius, strength, brush, BrushTip::default())
    }

    pub fn dab_with_tip(
        &mut self,
        (x, z): (f32, f32),
        radius: u32,
        strength: f32,
        brush: Brush,
        tip: BrushTip,
    ) -> Option<Bounds> {
        self.dab_filtered((x, z), radius, strength, brush, tip, BrushFilter::default())
    }

    /// Apply a dab only to columns that match every enabled filter.
    pub fn dab_filtered(
        &mut self,
        (x, z): (f32, f32),
        radius: u32,
        strength: f32,
        brush: Brush,
        tip: BrushTip,
        filter: BrushFilter,
    ) -> Option<Bounds> {
        self.stroke.as_ref()?;
        if !x.is_finite() || !z.is_finite() || !(1..=128).contains(&radius) {
            return None;
        }
        let mut pending = Vec::new();
        {
            let effect = self.brush_effect(strength, brush, filter)?;
            let r = radius as f32;
            let x_min = ((x - r).floor() as i32).max(0);
            let x_max = ((x + r).ceil() as i32).min(self.width as i32 - 1);
            let z_min = ((z - r).floor() as i32).max(0);
            let z_max = ((z + r).ceil() as i32).min(self.depth as i32 - 1);
            // Collect the dab before writing any cells so smoothing reads one consistent neighbourhood.
            for row in z_min..=z_max {
                for column in x_min..=x_max {
                    let falloff = tip.weight(x - (column as f32 + 0.5), z - (row as f32 + 0.5), r);
                    if falloff <= 0.0 {
                        continue;
                    }
                    let (x, z) = (column as u32, row as u32);
                    if let Some((before, after)) = effect(x, z, falloff) {
                        pending.push((x, z, before, after));
                    }
                }
            }
        }
        let mut bounds = None;
        for (x, z, before, after) in pending {
            self.stroke
                .as_mut()
                .unwrap()
                .entry((z * self.width + x) as usize)
                .or_insert(before);
            self.write_cell(x, z, after);
            include(&mut bounds, x, z);
        }
        bounds
    }

    /// Count columns the operation would actually change at full brush coverage.
    pub fn preview_global_brush(&self, strength: f32, brush: Brush, filter: BrushFilter) -> u32 {
        self.preview_region_brush(strength, brush, filter, self.full_bounds())
    }

    /// Count changed columns inside an inclusive rectangle, clipped to the terrain.
    pub fn preview_region_brush(
        &self,
        strength: f32,
        brush: Brush,
        filter: BrushFilter,
        region: Bounds,
    ) -> u32 {
        let Some(effect) = self.brush_effect(strength, brush, filter) else {
            return 0;
        };
        (region.min_z..=region.max_z.min(self.depth - 1))
            .map(|z| {
                (region.min_x..=region.max_x.min(self.width - 1))
                    .filter(|&x| effect(x, z, 1.0).is_some())
                    .count() as u32
            })
            .sum()
    }

    /// Apply one pass inside an inclusive rectangle and keep the rest of the terrain.
    pub fn apply_region_brush(
        &mut self,
        strength: f32,
        brush: Brush,
        filter: BrushFilter,
        region: Bounds,
    ) -> u32 {
        let max_x = region.max_x.min(self.width - 1);
        let max_z = region.max_z.min(self.depth - 1);
        if region.min_x == 0
            && region.min_z == 0
            && max_x == self.width - 1
            && max_z == self.depth - 1
        {
            return self.apply_global_brush(strength, brush, filter);
        }
        let mut changes = Vec::new();
        {
            let Some(effect) = self.brush_effect(strength, brush, filter) else {
                return 0;
            };
            for z in region.min_z..=max_z {
                for x in region.min_x..=max_x {
                    if let Some((before, after)) = effect(x, z, 1.0) {
                        changes.push(Change {
                            index: (z * self.width + x) as usize,
                            before,
                            after,
                        });
                    }
                }
            }
        }
        let count = changes.len() as u32;
        if count != 0 {
            self.finish_stroke();
            self.apply(&changes, true);
            self.record(HistoryEntry::Columns(changes));
        }
        count
    }

    fn full_bounds(&self) -> Bounds {
        Bounds {
            min_x: 0,
            min_z: 0,
            max_x: self.width - 1,
            max_z: self.depth - 1,
        }
    }

    /// Apply a single full-coverage pass using the terrain before the edit for all samples.
    pub fn apply_global_brush(&mut self, strength: f32, brush: Brush, filter: BrushFilter) -> u32 {
        let (replacement, changed) = {
            let Some(effect) = self.brush_effect(strength, brush, filter) else {
                return 0;
            };
            let mut changed = 0;
            let replacement = Self::from_cells(self.width, self.depth, |x, z| {
                if let Some((_, after)) = effect(x, z, 1.0) {
                    changed += 1;
                    after
                } else {
                    self.cell(x, z)
                }
            });
            (replacement, changed)
        };
        if changed != 0 {
            self.record_grid_change(replacement);
        }
        changed
    }

    fn brush_effect(
        &self,
        strength: f32,
        brush: Brush,
        filter: BrushFilter,
    ) -> Option<impl Fn(u32, u32, f32) -> Option<(Cell, Cell)> + '_> {
        if !strength.is_finite()
            || strength <= 0.0
            || matches!(brush, Brush::Flatten(target) if !target.is_finite())
            || matches!(brush, Brush::Water(level) if !valid_water(level) || level == DRY)
        {
            return None;
        }
        let altitude = if let Some((min, max)) = filter.altitude {
            if min > max || f32::from(min) < MIN_HEIGHT || f32::from(max) > MAX_HEIGHT {
                return None;
            }
            Some(encode(f32::from(min))..=encode(f32::from(max)))
        } else {
            None
        };
        let slope = if let Some((min, max)) = filter.slope {
            if min > max || max > 90 {
                return None;
            }
            let gradient = |degrees: u8| {
                if degrees == 90 {
                    f32::INFINITY
                } else {
                    f32::from(degrees).to_radians().tan()
                }
            };
            Some(gradient(min)..=gradient(max))
        } else {
            None
        };
        let woodland = if let Some((min, max)) = filter.woodland {
            if min > max || max > 100 {
                return None;
            }
            Some(min..=max)
        } else {
            None
        };
        Some(move |x, z, falloff| {
            let before = self.cell(x, z);
            let height = decode(before.height);
            let submerged = before.water != DRY && f32::from(before.water) > height;
            if (filter.selection == SelectionFilter::Inside && !before.selected)
                || (filter.selection == SelectionFilter::Outside && before.selected)
                || altitude
                    .as_ref()
                    .is_some_and(|range| !range.contains(&before.height))
                || filter
                    .material
                    .is_some_and(|material| material != before.material)
                || filter.biome.is_some_and(|biome| biome != before.biome)
                || woodland
                    .as_ref()
                    .is_some_and(|range| !range.contains(&before.woodland))
                || (filter.water == WaterFilter::Dry && submerged)
                || (filter.water == WaterFilter::Submerged && !submerged)
                || slope
                    .as_ref()
                    .is_some_and(|range| !range.contains(&self.steepest_gradient(x, z, height)))
            {
                return None;
            }
            let mut after = before;
            let mix = strength.min(1.0) * falloff;
            match brush {
                Brush::Raise => after.height = encode(height + falloff * strength),
                Brush::Lower => after.height = encode(height - falloff * strength),
                Brush::Smooth => {
                    after.height = encode(height + (self.average(x, z) - height) * mix)
                }
                Brush::Flatten(target) => {
                    after.height =
                        encode(height + (target.clamp(MIN_HEIGHT, MAX_HEIGHT) - height) * mix)
                }
                Brush::Paint(material) => after.material = material,
                Brush::Water(level) if f32::from(level) > height => after.water = level,
                Brush::Water(_) => {}
                Brush::Drain => after.water = DRY,
                Brush::Biome(biome) => after.biome = biome,
                Brush::Woodland(density) => after.woodland = density.min(100),
                Brush::Selection(selected) => after.selected = selected,
            }
            (before != after).then_some((before, after))
        })
    }

    fn steepest_gradient(&self, x: u32, z: u32, height: f32) -> f32 {
        let mut steepest = 0.0_f32;
        for row in z.saturating_sub(1)..=(z + 1).min(self.depth - 1) {
            for column in x.saturating_sub(1)..=(x + 1).min(self.width - 1) {
                let difference = (decode(self.cell(column, row).height) - height).abs();
                let gradient = if column != x && row != z {
                    difference * std::f32::consts::FRAC_1_SQRT_2
                } else {
                    difference
                };
                steepest = steepest.max(gradient);
            }
        }
        steepest
    }

    fn average(&self, x: u32, z: u32) -> f32 {
        let mut sum = 0.0;
        let mut count = 0;
        for row in z.saturating_sub(1)..=(z + 1).min(self.depth - 1) {
            for column in x.saturating_sub(1)..=(x + 1).min(self.width - 1) {
                sum += decode(self.cell(column, row).height);
                count += 1;
            }
        }
        sum / count as f32
    }

    pub fn finish_stroke(&mut self) {
        let Some(stroke) = self.stroke.take() else {
            return;
        };
        let changes: Vec<_> = stroke
            .into_iter()
            .filter_map(|(index, before)| {
                let after = self.cell(index as u32 % self.width, index as u32 / self.width);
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
        self.record(HistoryEntry::Columns(changes));
    }

    fn record(&mut self, entry: HistoryEntry) {
        self.redo.clear();
        self.undo_cells += entry.cost();
        self.undo.push_back(entry);
        while self.undo_cells > UNDO_CELLS || self.undo.len() > 64 {
            self.undo_cells -= self.undo.pop_front().unwrap().cost();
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
        let mut entry = self.undo.pop_back()?;
        self.undo_cells -= entry.cost();
        let bounds = self.apply_history(&mut entry, false);
        self.redo.push(entry);
        bounds
    }

    pub fn redo(&mut self) -> Option<Bounds> {
        self.finish_stroke();
        let mut entry = self.redo.pop()?;
        let bounds = self.apply_history(&mut entry, true);
        self.undo_cells += entry.cost();
        self.undo.push_back(entry);
        bounds
    }

    fn apply_history(&mut self, entry: &mut HistoryEntry, forward: bool) -> Option<Bounds> {
        match entry {
            HistoryEntry::Columns(changes) => self.apply(changes, forward),
            HistoryEntry::Grid { grid, .. } => {
                self.swap_grid(grid);
                Some(Bounds {
                    min_x: 0,
                    min_z: 0,
                    max_x: self.width - 1,
                    max_z: self.depth - 1,
                })
            }
        }
    }

    fn apply(&mut self, changes: &[Change], forward: bool) -> Option<Bounds> {
        let mut bounds = None;
        for change in changes {
            let (x, z) = (
                change.index as u32 % self.width,
                change.index as u32 / self.width,
            );
            self.write_cell(x, z, if forward { change.after } else { change.before });
            include(&mut bounds, x, z);
        }
        bounds
    }
}

fn blend_selection_column(
    from: Cell,
    before: Cell,
    fields: MergeFields,
    replace_woodland: bool,
    blend: f32,
    random: &mut u64,
) -> Cell {
    let mut after = fields.overlay(from, before);
    if blend == 1.0 {
        if !replace_woodland && from.woodland == 0 {
            after.woodland = before.woodland;
        }
        return after;
    }
    let interpolate =
        |source: f32, destination: f32| (blend * source + (1.0 - blend) * destination).round();
    if fields.height {
        after.height = interpolate(f32::from(from.height), f32::from(before.height)) as u16;
    }
    if fields.material && !scatter(blend, random) {
        after.material = before.material;
    }
    if fields.biome && !scatter(blend, random) {
        after.biome = before.biome;
    }
    if fields.water && (from.water != DRY || before.water != DRY) {
        let level = |cell: Cell| {
            if cell.water == DRY {
                decode(cell.height).round()
            } else {
                f32::from(cell.water)
            }
        };
        after.water = interpolate(level(from), level(before)) as i16;
    }
    if fields.woodland {
        let cleared = replace_woodland && scatter(blend, random);
        if from.woodland != 0 {
            let original = if cleared { 0 } else { before.woodland };
            after.woodland = interpolate(f32::from(from.woodland), f32::from(original)) as u8;
        } else {
            after.woodland = if cleared { 0 } else { before.woodland };
        }
    }
    after
}

fn scatter(weight: f32, state: &mut u64) -> bool {
    // Xorshift for visual dithering only.
    *state ^= *state << 13;
    *state ^= *state >> 7;
    *state ^= *state << 17;
    ((*state >> 40) as f32) < weight * 16_777_216.0
}

fn scale_axis(old_size: u32, new_size: u32) -> Vec<(u32, u32, f64)> {
    (0..new_size)
        .map(|index| {
            let position = ((f64::from(index) + 0.5) * f64::from(old_size) / f64::from(new_size)
                - 0.5)
                .clamp(0.0, f64::from(old_size - 1));
            let lower = position.floor() as u32;
            (lower, (lower + 1).min(old_size - 1), position.fract())
        })
        .collect()
}

fn read_woodland(cell: &[u8]) -> u8 {
    cell.get(6).copied().unwrap_or(0)
}

fn read_biome(cell: &[u8]) -> Option<Biome> {
    Biome::from_byte(cell.get(5).copied().unwrap_or(Biome::Automatic as u8))
}

fn read_water(cell: &[u8]) -> i16 {
    if cell.len() == 3 {
        DRY
    } else {
        i16::from_le_bytes([cell[3], cell[4]])
    }
}

fn valid_water(level: i16) -> bool {
    level == DRY || (MIN_HEIGHT as i16..=MAX_HEIGHT as i16).contains(&level)
}

fn replace_project_bytes(path: &Path, bytes: &[u8]) -> io::Result<()> {
    let metadata = std::fs::symlink_metadata(path)?;
    if !metadata.is_file() {
        return Err(io::Error::new(
            io::ErrorKind::InvalidInput,
            "Expected a regular project file",
        ));
    }

    static NEXT_TEMP: AtomicU64 = AtomicU64::new(0);
    let (temp, mut file) = loop {
        let sequence = NEXT_TEMP.fetch_add(1, Ordering::Relaxed);
        let name = format!(".worldpainter-{}-{sequence}.tmp", std::process::id());
        let temp = path.with_file_name(name);
        match OpenOptions::new().write(true).create_new(true).open(&temp) {
            Ok(file) => break (temp, file),
            Err(error) if error.kind() == io::ErrorKind::AlreadyExists => continue,
            Err(error) => return Err(error),
        }
    };
    let result = file
        .write_all(bytes)
        .and_then(|()| file.set_permissions(metadata.permissions()))
        .and_then(|()| file.sync_all());
    drop(file);
    let result = result.and_then(|()| std::fs::rename(&temp, path));
    if result.is_err() {
        let _ = std::fs::remove_file(temp);
    }
    result
}

fn write_new(path: &Path, bytes: &[u8]) -> io::Result<()> {
    let mut file = OpenOptions::new().write(true).create_new(true).open(path)?;
    if let Err(error) = file.write_all(bytes) {
        drop(file);
        let _ = std::fs::remove_file(path);
        return Err(error);
    }
    Ok(())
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
    fn copy_selection_blends_the_first_sixteen_blocks_and_respects_holes() {
        let mut terrain = Terrain::from_cells(80, 35, |x, z| Cell {
            height: encode(if x < 35 { 100.0 } else { 60.0 }),
            material: Material::Automatic,
            water: DRY,
            biome: Biome::Automatic,
            woodland: 0,
            selected: x < 35 && (x, z) != (26, 17),
        });
        let distances = terrain.vertical_selection_distances();
        assert_eq!(terrain.selection_edge_distance(&distances, 17, 17), 9.0);
        assert_eq!(
            terrain.selection_edge_distance(&distances, 16, 16),
            101.0_f64.sqrt()
        );
        terrain
            .copy_selection_with_blend((40, 0), MergeFields::default(), true, true)
            .unwrap();
        let at = |x, z| terrain.height(x, z).unwrap();
        let expected = 60.0 + 40.0 * (1.0 - (std::f32::consts::PI / 16.0).cos()) / 2.0;
        assert!((at(40, 15) - expected).abs() < 0.01);
        assert!(
            (at(56, 16)
                - (60.0
                    + 40.0 * (1.0 - (101.0_f32.sqrt() * std::f32::consts::PI / 16.0).cos()) / 2.0))
                .abs()
                < 0.01
        );
        assert!((at(66, 17) - 60.0).abs() < 0.01);
        let mut uniform =
            Terrain::from_fn(80, 35, |x, _| if x < 35 { 100.0 } else { 60.0 }).unwrap();
        uniform.apply_region_brush(
            1.0,
            Brush::Selection(true),
            BrushFilter::default(),
            Bounds {
                min_x: 0,
                min_z: 0,
                max_x: 34,
                max_z: 34,
            },
        );
        uniform
            .copy_selection_with_blend((40, 0), MergeFields::default(), true, true)
            .unwrap();
        assert!((uniform.height(57, 17).unwrap() - 100.0).abs() < 0.01);
        terrain.undo().unwrap();
        assert!((terrain.height(40, 15).unwrap() - 60.0).abs() < 0.01);
    }

    #[test]
    fn copy_selection_keeps_holes_and_uses_original_columns_when_overlapping() {
        let mut terrain = Terrain::from_cells(130, 1, |x, _| Cell {
            height: encode(x as f32),
            material: Material::Automatic,
            water: DRY,
            biome: Biome::Automatic,
            woodland: if x == 127 { 50 } else { 0 },
            selected: matches!(x, 126 | 127 | 129),
        });
        let before = terrain.cells().collect::<Vec<_>>();
        let bounds = terrain
            .copy_selection((127, 0), MergeFields::default(), false)
            .unwrap();
        assert_eq!((bounds.min_x, bounds.max_x), (127, 128));
        assert_eq!(terrain.cell(127, 0).height, before[126].height);
        assert_eq!(terrain.woodland(127, 0), Some(50));
        assert_eq!(terrain.cell(128, 0).height, before[127].height);
        assert!(!terrain.is_selected(128, 0));
        assert_eq!(terrain.cell(129, 0), before[129]);
        assert_eq!(terrain.undo(), Some(bounds));
        assert!(terrain.cells().eq(before));
        assert!(terrain
            .copy_selection((i32::MIN, 0), MergeFields::default(), true)
            .is_none());
        assert!(terrain.redo().is_some());
    }

    #[test]
    fn selection_is_filterable_undoable_and_saved_in_the_project() {
        let mut terrain =
            Terrain::from_fn(130, 3, |x, _| if x < 128 { 70.0 } else { 80.0 }).unwrap();
        let lower = BrushFilter {
            altitude: Some((70, 70)),
            ..BrushFilter::default()
        };
        assert_eq!(
            terrain.apply_global_brush(1.0, Brush::Selection(true), lower),
            384
        );
        assert!(terrain.is_selected(127, 2));
        assert!(!terrain.is_selected(128, 2));
        let outside = BrushFilter {
            selection: SelectionFilter::Outside,
            ..BrushFilter::default()
        };
        assert_eq!(
            terrain.apply_global_brush(1.0, Brush::Paint(Material::Sand), outside),
            6
        );
        assert_eq!(terrain.material(127, 2), Some(Material::Automatic));
        assert_eq!(terrain.material(128, 2), Some(Material::Sand));
        let inside = BrushFilter {
            selection: SelectionFilter::Inside,
            ..BrushFilter::default()
        };
        assert_eq!(
            terrain.preview_global_brush(1.0, Brush::Paint(Material::Sand), inside),
            384
        );
        let reopened = Terrain::read_project(terrain.project_bytes().as_slice()).unwrap();
        assert!(reopened.cells().eq(terrain.cells()));
        assert_eq!(
            terrain.apply_global_brush(1.0, Brush::Selection(false), inside),
            384
        );
        assert!(!terrain.is_selected(0, 0));
        terrain.undo().unwrap();
        assert!(terrain.is_selected(0, 0));
    }

    #[test]
    fn regional_brush_clips_edges_and_restricts_filter_preview_and_undo() {
        let mut terrain =
            Terrain::from_fn(130, 3, |x, _| if x == 128 { 80.0 } else { 60.0 }).unwrap();
        let filter = BrushFilter {
            altitude: Some((60, 60)),
            ..BrushFilter::default()
        };
        let region = Bounds {
            min_x: 127,
            min_z: 1,
            max_x: 500,
            max_z: 500,
        };
        let brush = Brush::Paint(Material::Sand);
        let before = terrain.cells().collect::<Vec<_>>();
        assert_eq!(terrain.preview_region_brush(1.0, brush, filter, region), 4);
        assert_eq!(terrain.apply_region_brush(1.0, brush, filter, region), 4);
        assert_eq!(terrain.material(127, 0), Some(Material::Automatic));
        assert_eq!(terrain.material(126, 1), Some(Material::Automatic));
        assert_eq!(terrain.material(128, 1), Some(Material::Automatic));
        assert_eq!(terrain.material(129, 2), Some(Material::Sand));
        terrain.undo().unwrap();
        assert!(terrain.cells().eq(before));
        let outside = Bounds {
            min_x: 500,
            ..region
        };
        assert_eq!(terrain.apply_region_brush(1.0, brush, filter, outside), 0);
        assert!(terrain.can_redo());
    }

    #[test]
    fn global_brush_preview_counts_changes_and_undo_restores_the_whole_pass() {
        let mut terrain =
            Terrain::from_fn(130, 3, |x, _| if x < 128 { 60.0 } else { 80.0 }).unwrap();
        let filter = BrushFilter {
            altitude: Some((60, 60)),
            ..BrushFilter::default()
        };
        let brush = Brush::Paint(Material::Sand);
        let before = terrain.cells().collect::<Vec<_>>();
        assert_eq!(terrain.preview_global_brush(1.0, brush, filter), 384);
        assert!(terrain.cells().eq(before.iter().copied()));
        assert_eq!(terrain.apply_global_brush(1.0, brush, filter), 384);
        assert_eq!(terrain.material(127, 2), Some(Material::Sand));
        assert_eq!(terrain.material(128, 2), Some(Material::Automatic));
        assert_eq!(terrain.preview_global_brush(1.0, brush, filter), 0);
        terrain.undo().unwrap();
        assert!(terrain.cells().eq(before));
        assert!(terrain.redo().is_some());
    }

    #[test]
    fn global_smoothing_uses_the_same_original_neighborhood_for_every_column() {
        let mut terrain = Terrain::from_fn(3, 1, |x, _| if x == 0 { 90.0 } else { 0.0 }).unwrap();
        assert_eq!(
            terrain.apply_global_brush(1.0, Brush::Smooth, BrushFilter::default()),
            2
        );
        for (x, expected) in [(0, 45.0), (1, 30.0), (2, 0.0)] {
            assert!((terrain.height(x, 0).unwrap() - expected).abs() < 0.01);
        }
    }

    #[test]
    fn brush_filters_by_stored_material_biome_and_woodland_before_painting() {
        let mut terrain = Terrain::from_cells(4, 1, |x, _| Cell {
            height: encode(70.0),
            water: DRY,
            material: if x == 1 {
                Material::Grass
            } else {
                Material::Sand
            },
            biome: if x == 2 { Biome::Plains } else { Biome::Forest },
            selected: false,
            woodland: if x == 3 { 70 } else { 40 },
        });
        let filter = BrushFilter {
            material: Some(Material::Sand),
            biome: Some(Biome::Forest),
            woodland: Some((40, 40)),
            altitude: Some((70, 70)),
            ..BrushFilter::default()
        };
        let before = terrain.cells().collect::<Vec<_>>();
        terrain.begin_stroke();
        assert_eq!(
            terrain.dab_filtered(
                (1.5, 0.5),
                4,
                1.0,
                Brush::Paint(Material::Stone),
                BrushTip::default(),
                filter
            ),
            Some(Bounds {
                min_x: 0,
                min_z: 0,
                max_x: 0,
                max_z: 0
            }),
        );
        terrain.finish_stroke();
        assert_eq!(terrain.material(0, 0), Some(Material::Stone));
        assert!(terrain.cells().skip(1).eq(before.iter().copied().skip(1)));
        terrain.undo().unwrap();
        assert!(terrain.cells().eq(before));
    }

    #[test]
    fn brush_filters_intersect_and_measure_slope_across_tile_edges() {
        let mut terrain = Terrain::from_cells(131, 3, |x, z| Cell {
            selected: false,
            height: encode(match x {
                0..=127 => 60.0,
                _ => 75.0,
            }),
            material: Material::Automatic,
            water: if z == 0 { 80 } else { DRY },
            biome: Biome::Automatic,
            woodland: 0,
        });
        let filter = BrushFilter {
            altitude: Some((60, 60)),
            slope: Some((0, 25)),
            water: WaterFilter::Submerged,
            ..BrushFilter::default()
        };
        terrain.begin_stroke();
        terrain
            .dab_filtered(
                (127.5, 1.5),
                6,
                1.0,
                Brush::Paint(Material::Sand),
                BrushTip::default(),
                filter,
            )
            .unwrap();
        terrain.finish_stroke();
        assert_eq!(terrain.material(126, 0), Some(Material::Sand));
        assert_eq!(terrain.material(127, 0), Some(Material::Automatic));
        assert_eq!(terrain.material(130, 0), Some(Material::Automatic));
        assert_eq!(terrain.material(126, 1), Some(Material::Automatic));
        terrain.undo().unwrap();
        assert_eq!(terrain.material(126, 0), Some(Material::Automatic));
    }

    #[test]
    fn scaling_interpolates_relief_and_preserves_categorical_fields() {
        let mut terrain = Terrain::from_cells(2, 1, |x, _| Cell {
            height: encode(60.0 + x as f32 * 40.0),
            material: if x == 0 {
                Material::Sand
            } else {
                Material::Grass
            },
            water: 70,
            biome: Biome::Swamp,
            selected: false,
            woodland: 40,
        });
        terrain.dimension = WorldDimension::Nether;
        let original = terrain.cells().collect::<Vec<_>>();
        assert_eq!(terrain.scale((3, 5), 50, 80), Ok(true));
        assert_eq!((terrain.width(), terrain.depth()), (3, 5));
        assert_eq!(terrain.dimension, WorldDimension::Nether);
        for (x, expected) in [(0, 70.0), (1, 80.0), (2, 90.0)] {
            assert!((terrain.height(x, 4).unwrap() - expected).abs() < 0.01);
        }
        assert_eq!(terrain.material(0, 4), Some(Material::Sand));
        assert_eq!(terrain.material(1, 4), Some(Material::Grass));
        assert_eq!(terrain.water_level(1, 4), Some(70));
        assert_eq!(terrain.biome(1, 4), Some(Biome::Swamp));
        assert_eq!(terrain.woodland(1, 4), Some(40));
        terrain.undo().unwrap();
        assert!(terrain.cells().eq(original));
        assert!(terrain.scale((5, 5), 500, -64).is_err());
        assert_eq!((terrain.width(), terrain.depth()), (2, 1));
        assert_eq!(terrain.scale((2, 1), 100, 64), Ok(false));
        terrain.redo().unwrap();
        assert_eq!((terrain.width(), terrain.depth()), (3, 5));
    }

    #[test]
    fn rotations_keep_complete_columns_and_undo_rectangular_dimension_changes() {
        let mut terrain = Terrain::from_cells(129, 3, |x, z| Cell {
            height: encode((x + z * 30) as f32),
            material: if x == 0 {
                Material::Sand
            } else {
                Material::Grass
            },
            water: if z == 0 { 70 } else { DRY },
            biome: Biome::Taiga,
            selected: false,
            woodland: (x % 100) as u8,
        });
        terrain.dimension = WorldDimension::Nether;
        let original = terrain.cells().collect::<Vec<_>>();
        let source_column = terrain.cell(128, 0);
        assert!(terrain.rotate(Rotation::Clockwise));
        assert_eq!((terrain.width(), terrain.depth()), (3, 129));
        assert_eq!(terrain.cell(2, 128), source_column);
        assert_eq!(terrain.dimension, WorldDimension::Nether);
        assert!(terrain.rotate(Rotation::Counterclockwise));
        assert_eq!((terrain.width(), terrain.depth()), (129, 3));
        assert!(terrain.cells().eq(original.iter().copied()));
        assert!(terrain.rotate(Rotation::HalfTurn));
        assert_eq!(terrain.cell(0, 2), source_column);
        terrain.undo().unwrap();
        terrain.undo().unwrap();
        assert_eq!((terrain.width(), terrain.depth()), (3, 129));
        assert_eq!(terrain.cell(2, 128), source_column);
        terrain.undo().unwrap();
        assert!(terrain.cells().eq(original));
        terrain.redo().unwrap();
        assert_eq!((terrain.width(), terrain.depth()), (3, 129));
    }

    #[test]
    fn merge_selected_biome_and_woodland_preserve_other_fields() {
        let mut destination = Terrain::from_fn_with_water(3, 5, 65, |_, _| 40.0).unwrap();
        let source = Terrain::from_cells(2, 1, |_, _| Cell {
            height: encode(78.0),
            material: Material::Gravel,
            water: DRY,
            biome: Biome::Taiga,
            selected: false,
            woodland: 60,
        });
        let before = destination.cell(1, 2);
        let selected = MergeFields {
            height: false,
            material: false,
            water: false,
            biome: true,
            woodland: true,
        };
        assert!(destination
            .merge_selected_from(&source, (1, 2), selected)
            .is_some());
        assert_eq!(
            destination.cell(1, 2),
            Cell {
                biome: Biome::Taiga,
                woodland: 60,
                ..before
            }
        );
        destination.undo().unwrap();
        assert_eq!(destination.cell(1, 2), before);
    }

    #[test]
    fn mirror_moves_whole_columns_and_undo_restores_the_original() {
        let mut terrain = Terrain::from_fn(129, 3, |x, z| (x + z * 30) as f32).unwrap();
        terrain.dimension = WorldDimension::End;
        terrain.begin_stroke();
        terrain.dab(0.5, 0.5, 1, 1.0, Brush::Paint(Material::Sand));
        let original = terrain.cells().collect::<Vec<_>>();
        assert!(terrain.mirror(MirrorAxis::X));
        assert_eq!(terrain.cell(128, 0), original[0]);
        assert!(terrain.mirror(MirrorAxis::Z));
        assert_eq!(terrain.cell(128, 2), original[0]);
        assert_eq!(terrain.dimension, WorldDimension::End);
        terrain.undo().unwrap();
        terrain.undo().unwrap();
        assert!(terrain.cells().eq(original));
        terrain.redo().unwrap();
        assert_eq!(terrain.cell(128, 0).material, Material::Sand);
    }

    #[test]
    fn merge_clips_across_tiles_and_restores_all_column_data() {
        let mut destination = Terrain::from_fn(130, 5, |_, _| 64.0).unwrap();
        let source = Terrain::from_cells(6, 4, |x, z| Cell {
            height: encode(50.0 + x as f32 + z as f32),
            material: Material::Gravel,
            water: 70,
            biome: Biome::Swamp,
            selected: false,
            woodland: 40,
        });
        let before = destination.cells().collect::<Vec<_>>();
        let bounds = destination.merge_from(&source, (126, -2)).unwrap();
        assert_eq!(
            bounds,
            Bounds {
                min_x: 126,
                min_z: 0,
                max_x: 129,
                max_z: 1
            }
        );
        for z in 0..destination.depth() {
            for x in 0..destination.width() {
                let expected = if x >= 126 && z < 2 {
                    source.cell(x - 126, z + 2)
                } else {
                    before[(z * destination.width() + x) as usize]
                };
                assert_eq!(destination.cell(x, z), expected);
            }
        }
        let merged = destination.cells().collect::<Vec<_>>();
        assert_eq!(destination.undo(), Some(bounds));
        assert!(destination.cells().eq(before));
        assert!(destination
            .merge_from(&source, (i32::MIN, i32::MAX))
            .is_none());
        let identical = destination.export_snapshot();
        assert!(destination.merge_from(&identical, (0, 0)).is_none());
        assert_eq!(destination.redo(), Some(bounds));
        assert!(destination.cells().eq(merged));
    }

    #[test]
    fn project_dimension_survives_reopen_resize_and_export_snapshot() {
        let mut terrain = Terrain::from_fn(3, 5, |_, _| 74.0).unwrap();
        let legacy = terrain.project_bytes();
        assert_eq!(&legacy[..8], b"WPTILE04");
        assert_eq!(
            Terrain::read_project(legacy.as_slice()).unwrap().dimension,
            WorldDimension::Overworld
        );
        terrain.dimension = WorldDimension::End;
        assert!(terrain.resize((4, 5), (0, 0), 64.0));
        let mut bytes = terrain.export_snapshot().project_bytes();
        assert_eq!(&bytes[..8], b"WPTILE05");
        let loaded = Terrain::read_project(bytes.as_slice()).unwrap();
        assert_eq!(loaded.dimension, WorldDimension::End);
        assert!(terrain.cells().eq(loaded.cells()));
        bytes[16] = 3;
        assert!(Terrain::read_project(bytes.as_slice()).is_err());
    }

    #[test]
    fn shift_height_preserves_relief_layers_and_undo_and_rejects_overflow() {
        let mut terrain = Terrain::from_cells(129, 2, |x, _| Cell {
            height: encode(50.0 + x as f32 * 0.125),
            material: Material::Sand,
            water: if x == 0 { DRY } else { 70 },
            biome: Biome::Swamp,
            selected: false,
            woodland: 40,
        });
        let original = terrain.cells().collect::<Vec<_>>();
        assert!(!terrain.shift_height(271, true));
        assert!(terrain.cells().eq(original.iter().copied()));
        assert!(!terrain.can_undo());
        assert!(terrain.shift_height(12, true));
        for (old, shifted) in original.iter().zip(terrain.cells()) {
            assert!((decode(shifted.height) - decode(old.height) - 12.0).abs() < 0.004);
            assert_eq!(shifted.material, old.material);
            assert_eq!(shifted.biome, old.biome);
            assert_eq!(shifted.woodland, old.woodland);
            assert_eq!(shifted.water, if old.water == DRY { DRY } else { 82 });
        }
        terrain.undo().unwrap();
        assert!(terrain.cells().eq(original.iter().copied()));
        terrain.redo().unwrap();
        assert_eq!(terrain.water_level(128, 1), Some(82));
        assert!(terrain.shift_height(-12, false));
        assert_eq!(terrain.water_level(128, 1), Some(82));
        assert_eq!(terrain.cell(128, 1).height, original[257].height);
    }

    #[test]
    fn undo_and_redo_cross_a_resize_and_recover_cropped_columns() {
        let mut terrain = Terrain::from_fn(130, 5, |_, _| 64.0).unwrap();
        terrain.begin_stroke();
        terrain.dab(129.5, 2.5, 1, 1.0, Brush::Paint(Material::Sand));
        let painted = terrain.cells().collect::<Vec<_>>();
        assert!(terrain.resize((128, 5), (0, 0), 64.0));
        terrain.begin_stroke();
        terrain.dab(127.5, 2.5, 1, 1.0, Brush::Paint(Material::Gravel));
        terrain.finish_stroke();

        terrain.undo().unwrap();
        assert_eq!(terrain.material(127, 2), Some(Material::Automatic));
        assert_eq!(terrain.undo().unwrap().max_x, 129);
        assert!(terrain.cells().eq(painted));
        terrain.undo().unwrap();
        assert_eq!(terrain.material(129, 2), Some(Material::Automatic));
        terrain.redo().unwrap();
        assert_eq!(terrain.material(129, 2), Some(Material::Sand));
        assert_eq!(terrain.redo().unwrap().max_x, 127);
        terrain.redo().unwrap();
        assert_eq!(terrain.material(127, 2), Some(Material::Gravel));

        terrain.undo().unwrap();
        assert!(terrain.resize((128, 5), (-1, 0), 64.0));
        assert!(!terrain.can_redo());
    }

    #[test]
    fn resize_crops_and_extends_across_tiles_without_changing_copied_cells() {
        let old = Terrain::from_cells(131, 4, |x, z| Cell {
            height: encode(50.0 + x as f32 * 0.1 + z as f32),
            material: Material::Sand,
            water: 70,
            biome: Biome::Swamp,
            selected: false,
            woodland: 40,
        });
        let resized = old.resized((132, 4), (-2, 1), 81.0).unwrap();
        assert_eq!((resized.width(), resized.depth()), (132, 4));
        for z in 0..3 {
            for x in 2..132 {
                assert_eq!(resized.cell(x, z), old.cell(x - 2, z + 1));
            }
        }
        for (x, z) in [(0, 0), (1, 2), (131, 3)] {
            assert_eq!(
                resized.cell(x, z),
                Cell {
                    height: encode(81.0),
                    material: Material::Automatic,
                    water: DRY,
                    biome: Biome::Automatic,
                    selected: false,
                    woodland: 0,
                }
            );
        }
        assert!(old.resized((0, 4), (0, 0), 81.0).is_none());
        assert!(!resized.can_undo());
    }

    #[test]
    fn brush_tips_control_coverage_and_height_and_preserve_undo() {
        let mut terrain = Terrain::from_fn(129, 8, |_, _| 70.0).unwrap();
        for (shape, covers_corner) in [
            (BrushShape::Circle, false),
            (BrushShape::Square, true),
            (BrushShape::Diamond, false),
        ] {
            terrain.begin_stroke();
            terrain.dab_with_tip(
                (126.5, 3.5),
                4,
                12.0,
                Brush::Raise,
                BrushTip {
                    shape,
                    falloff: BrushFalloff::Hard,
                },
            );
            terrain.finish_stroke();
            assert!((terrain.height(128, 3).unwrap() - 82.0).abs() < 0.01);
            assert_eq!(terrain.height(123, 6).unwrap() > 71.0, covers_corner);
            assert_eq!(
                terrain.height(128, 5).unwrap() > 71.0,
                shape != BrushShape::Diamond
            );
            assert!(terrain.undo().is_some());
            assert!((terrain.height(128, 3).unwrap() - 70.0).abs() < 0.01);
        }

        let smooth = BrushTip {
            falloff: BrushFalloff::Smooth,
            ..BrushTip::default()
        };
        assert_eq!(smooth.weight(1.0, 0.0, 4.0), 0.84375);
        assert_eq!(smooth.weight(3.0, 0.0, 4.0), 0.15625);
        assert_eq!(smooth.weight(4.0, 0.0, 4.0), 0.0);
    }

    #[test]
    fn grouped_brush_edits_restore_exact_samples_and_clear_redo_on_new_edit() {
        let mut terrain = Terrain::from_fn(11, 6, |_, _| 70.0).unwrap();
        let original = terrain.cells().collect::<Vec<_>>();
        terrain.begin_stroke();
        assert_eq!(
            terrain.dab(0.5, 0.5, 3, 10.0, Brush::Raise).unwrap().min_x,
            0
        );
        terrain.dab(1.5, 0.5, 3, 10.0, Brush::Raise);
        terrain.finish_stroke();
        let raised = terrain.cells().collect::<Vec<_>>();
        assert!(terrain.height(0, 0).unwrap() > 80.0);
        assert!(terrain.undo().is_some());
        assert_eq!(terrain.cells().collect::<Vec<_>>(), original);
        assert!(terrain.undo().is_none());
        assert!(terrain.redo().is_some());
        assert_eq!(terrain.cells().collect::<Vec<_>>(), raised);
        terrain.undo();
        terrain.begin_stroke();
        terrain.dab(3.5, 3.5, 2, 10.0, Brush::Lower);
        terrain.finish_stroke();
        assert!(!terrain.can_redo());
        assert!(terrain.height(3, 3).unwrap() < 65.0);
    }

    #[test]
    fn smooth_and_flatten_work_across_partial_tiles_and_undo_atomically() {
        let mut terrain =
            Terrain::from_fn(
                130,
                130,
                |x, z| if x == 127 && z == 127 { 97.0 } else { 70.0 },
            )
            .unwrap();
        assert_eq!(
            terrain
                .tiles
                .iter()
                .map(|tile| tile.cells.len())
                .collect::<Vec<_>>(),
            vec![16384, 256, 256, 4]
        );
        let original: Vec<_> = terrain.cells().collect();
        terrain.begin_stroke();
        let bounds = terrain.dab(128.0, 128.0, 5, 1.0, Brush::Smooth).unwrap();
        terrain.finish_stroke();
        assert!(bounds.min_x < TILE_SIZE && bounds.max_x >= TILE_SIZE);
        assert!(bounds.min_z < TILE_SIZE && bounds.max_z >= TILE_SIZE);
        let left = terrain.height(128, 127).unwrap();
        let right = terrain.height(127, 128).unwrap();
        assert!(left > 72.0 && left == right);
        assert!(terrain.height(127, 127).unwrap() < 80.0);
        terrain.undo().unwrap();
        assert!(terrain.cells().eq(original.iter().copied()));
        terrain.begin_stroke();
        terrain
            .dab(128.5, 128.5, 2, 1.0, Brush::Flatten(85.0))
            .unwrap();
        terrain.finish_stroke();
        assert!((terrain.height(128, 128).unwrap() - 85.0).abs() < 0.004);
        assert_eq!(terrain.height(130, 128), None);
    }

    #[test]
    fn painted_materials_roundtrip_and_undo_without_changing_heights() {
        let mut terrain = Terrain::from_fn(132, 7, |x, z| x as f32 * 0.3 + z as f32).unwrap();
        let original: Vec<_> = terrain.cells().collect();
        terrain.begin_stroke();
        terrain
            .dab(128.0, 3.5, 3, 1.0, Brush::Paint(Material::Sand))
            .unwrap();
        terrain.finish_stroke();
        assert_eq!(terrain.material(127, 3), Some(Material::Sand));
        assert_eq!(terrain.material(128, 3), Some(Material::Sand));
        assert!(terrain
            .cells()
            .zip(&original)
            .all(|(edited, old)| edited.height == old.height));
        terrain.undo().unwrap();
        assert!(terrain.cells().eq(original.iter().copied()));
        terrain.redo().unwrap();

        let path = std::env::temp_dir().join(format!(
            "worldpainter-terrain-paint-{}.wpt",
            std::process::id()
        ));
        terrain.save_project(&path).unwrap();
        let reloaded = Terrain::open_project(&path).unwrap();
        assert!(reloaded.cells().eq(terrain.cells()));
        assert!(terrain.save_project(&path).is_err());
        let mut corrupt = std::fs::read(&path).unwrap();
        corrupt[18] = 255;
        std::fs::write(&path, corrupt).unwrap();
        assert!(Terrain::open_project(&path).is_err());
        std::fs::remove_file(path).unwrap();
    }

    #[test]
    fn replace_project_updates_the_existing_file_without_creating_a_new_destination() {
        let path =
            std::env::temp_dir().join(format!("worldpainter-replace-{}.wpt", std::process::id()));
        let original = Terrain::from_fn(3, 5, |_, _| 64.0).unwrap();
        let updated = Terrain::from_fn(4, 6, |x, z| (70 + x + z) as f32).unwrap();
        assert_eq!(
            updated.replace_project(&path).unwrap_err().kind(),
            io::ErrorKind::NotFound
        );
        original.save_project(&path).unwrap();
        let before = std::fs::read(&path).unwrap();
        assert_eq!(
            updated.save_project(&path).unwrap_err().kind(),
            io::ErrorKind::AlreadyExists
        );
        assert_eq!(std::fs::read(&path).unwrap(), before);
        updated.replace_project(&path).unwrap();
        let reloaded = Terrain::open_project(&path).unwrap();
        assert_eq!((reloaded.width(), reloaded.depth()), (4, 6));
        assert!(reloaded.cells().eq(updated.cells()));
        std::fs::remove_file(path).unwrap();
    }

    #[test]
    fn water_edits_cross_tiles_and_preserve_legacy_projects() {
        let path = std::env::temp_dir().join(format!("worldpainter-water-{}", std::process::id()));
        let mut legacy = TERRAIN_V1.to_vec();
        legacy.extend(130_u32.to_le_bytes());
        legacy.extend(1_u32.to_le_bytes());
        for x in 0..130 {
            legacy.extend(encode(if x == 129 { 80.0 } else { 60.0 }).to_le_bytes());
            legacy.push(Material::Sand as u8);
        }
        std::fs::write(&path, legacy).unwrap();
        let mut terrain = Terrain::open_project(&path).unwrap();
        assert_eq!(terrain.water_level(127, 0), None);
        terrain.begin_stroke();
        terrain.dab(128.0, 0.5, 3, 1.0, Brush::Water(70)).unwrap();
        terrain.finish_stroke();
        assert_eq!(terrain.water_level(127, 0), Some(70));
        assert_eq!(terrain.water_level(128, 0), Some(70));
        assert_eq!(terrain.water_level(129, 0), None);
        assert_eq!(terrain.material(128, 0), Some(Material::Sand));
        assert_eq!(terrain.cell(128, 0).height, encode(60.0));
        terrain.undo().unwrap();
        assert_eq!(terrain.water_level(128, 0), None);
        terrain.redo().unwrap();
        terrain.begin_stroke();
        terrain.dab(128.5, 0.5, 1, 1.0, Brush::Drain).unwrap();
        terrain.finish_stroke();
        assert_eq!(terrain.water_level(128, 0), None);
        assert_eq!(terrain.water_level(127, 0), Some(70));
        std::fs::remove_file(&path).unwrap();
        terrain.save_project(&path).unwrap();
        assert!(Terrain::open_project(&path)
            .unwrap()
            .cells()
            .eq(terrain.cells()));
        std::fs::remove_file(path).unwrap();
    }

    #[test]
    fn biomes_keep_legacy_water_and_roundtrip_across_tiles() {
        let path = std::env::temp_dir().join(format!("worldpainter-biomes-{}", std::process::id()));
        let mut legacy = TERRAIN_V2.to_vec();
        legacy.extend(130_u32.to_le_bytes());
        legacy.extend(1_u32.to_le_bytes());
        for _ in 0..130 {
            legacy.extend(encode(60.0).to_le_bytes());
            legacy.push(Material::Sand as u8);
            legacy.extend(70_i16.to_le_bytes());
        }
        std::fs::write(&path, legacy).unwrap();
        let mut terrain = Terrain::open_project(&path).unwrap();
        assert_eq!(terrain.biome(127, 0), Some(Biome::Automatic));
        terrain.begin_stroke();
        terrain
            .dab(128.0, 0.5, 3, 1.0, Brush::Biome(Biome::Swamp))
            .unwrap();
        terrain.finish_stroke();
        assert_eq!(terrain.biome(127, 0), Some(Biome::Swamp));
        assert_eq!(terrain.biome(128, 0), Some(Biome::Swamp));
        assert_eq!(terrain.water_level(128, 0), Some(70));
        assert_eq!(terrain.material(128, 0), Some(Material::Sand));
        assert_eq!(terrain.cell(128, 0).height, encode(60.0));
        terrain.undo().unwrap();
        assert_eq!(terrain.biome(128, 0), Some(Biome::Automatic));
        terrain.redo().unwrap();
        terrain.begin_stroke();
        terrain
            .dab(128.5, 0.5, 1, 1.0, Brush::Biome(Biome::Automatic))
            .unwrap();
        terrain.finish_stroke();
        assert_eq!(terrain.biome(128, 0), Some(Biome::Automatic));
        assert_eq!(terrain.biome(127, 0), Some(Biome::Swamp));
        std::fs::remove_file(&path).unwrap();
        terrain.save_project(&path).unwrap();
        assert!(Terrain::open_project(&path)
            .unwrap()
            .cells()
            .eq(terrain.cells()));
        let mut data = std::fs::read(&path).unwrap();
        data[21] = 255;
        std::fs::write(&path, data).unwrap();
        assert!(Terrain::open_project(&path).is_err());
        std::fs::remove_file(path).unwrap();
    }

    #[test]
    fn woodland_persists_and_legacy_projects_default_to_no_woodland() {
        let path =
            std::env::temp_dir().join(format!("worldpainter-woodland-{}", std::process::id()));
        let mut bytes = TERRAIN_V3.to_vec();
        bytes.extend(1_u32.to_le_bytes());
        bytes.extend(1_u32.to_le_bytes());
        bytes.extend(encode(70.0).to_le_bytes());
        bytes.push(Material::Grass as u8);
        bytes.extend(DRY.to_le_bytes());
        bytes.push(Biome::Forest as u8);
        std::fs::write(&path, bytes).unwrap();
        let mut terrain = Terrain::open_project(&path).unwrap();
        assert_eq!(terrain.woodland(0, 0), Some(0));
        terrain.begin_stroke();
        terrain.dab(0.5, 0.5, 1, 1.0, Brush::Woodland(70)).unwrap();
        terrain.finish_stroke();
        assert_eq!(terrain.woodland(0, 0), Some(70));
        terrain.undo().unwrap();
        assert_eq!(terrain.woodland(0, 0), Some(0));
        terrain.redo().unwrap();
        std::fs::remove_file(&path).unwrap();
        terrain.save_project(&path).unwrap();
        assert!(Terrain::open_project(&path)
            .unwrap()
            .cells()
            .eq(terrain.cells()));
        std::fs::remove_file(path).unwrap();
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
        assert!(restored.cells().eq(terrain.cells()));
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
