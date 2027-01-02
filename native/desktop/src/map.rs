use eframe::egui::{self, Color32, ColorImage, Pos2, Rect, Sense, Stroke, TextureHandle, Vec2};

use std::cell::OnceCell;
use std::collections::HashMap;
use std::path::{Path, PathBuf};
use worldpainter_terrain_core::{
    Biome, Bounds, Brush, BrushFilter, BrushShape, BrushTip, Material, MergeFields, MirrorAxis,
    Rotation, Terrain, WorldDimension, TILE_SIZE,
};

const SIZE: f32 = 512.0;
const ROAD: &[(f32, f32)] = &[
    (0.0, 382.0),
    (91.0, 373.0),
    (135.0, 350.0),
    (173.0, 281.0),
    (216.0, 249.0),
    (275.0, 255.0),
    (326.0, 288.0),
    (380.0, 280.0),
    (419.0, 233.0),
    (472.0, 207.0),
    (512.0, 211.0),
];

pub struct Map {
    selection_bounds: OnceCell<Option<Bounds>>,
    other_terrains: Vec<Terrain>,
    tiles: HashMap<(u32, u32), Tile>,
    camera: Camera,
    terrain: Terrain,
    project_path: Option<PathBuf>,
    unsaved: bool,
    demo: bool,
    last_dab: Option<Vec2>,
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Tool {
    Pan,
    Raise,
    Lower,
    Smooth,
    Flatten,
    Paint,
    Water,
    Drain,
    Biome,
    Woodland,
    AddSelection,
    RemoveSelection,
    CopySelection,
}

#[derive(Clone, Copy)]
pub struct BrushSettings {
    pub tool: Tool,
    pub radius: u32,
    pub tip: BrushTip,
    pub filter: BrushFilter,
    pub copy_fields: MergeFields,
    pub replace_woodland: bool,
    pub blend_selection: bool,
    pub strength: f32,
    pub blend: u32,
    pub target: f32,
    pub material: Material,
    pub water_level: i16,
    pub biome: Biome,
    pub woodland: u8,
}

impl BrushSettings {
    fn operation(self) -> Option<Brush> {
        match self.tool {
            Tool::Pan | Tool::CopySelection => None,
            Tool::Raise => Some(Brush::Raise),
            Tool::Lower => Some(Brush::Lower),
            Tool::Smooth => Some(Brush::Smooth),
            Tool::Flatten => Some(Brush::Flatten(self.target)),
            Tool::Paint => Some(Brush::Paint(self.material)),
            Tool::Water => Some(Brush::Water(self.water_level)),
            Tool::Drain => Some(Brush::Drain),
            Tool::Biome => Some(Brush::Biome(self.biome)),
            Tool::Woodland => Some(Brush::Woodland(self.woodland)),
            Tool::AddSelection => Some(Brush::Selection(true)),
            Tool::RemoveSelection => Some(Brush::Selection(false)),
        }
    }

    fn strength_for(self, brush: Brush) -> f32 {
        match brush {
            Brush::Raise | Brush::Lower => self.strength,
            Brush::Smooth | Brush::Flatten(_) => self.blend as f32 / 100.0,
            Brush::Paint(_)
            | Brush::Water(_)
            | Brush::Drain
            | Brush::Biome(_)
            | Brush::Woodland(_)
            | Brush::Selection(_) => 1.0,
        }
    }
}

impl Default for BrushSettings {
    fn default() -> Self {
        Self {
            tool: Tool::Pan,
            radius: 16,
            tip: BrushTip::default(),
            filter: BrushFilter::default(),
            copy_fields: MergeFields::default(),
            replace_woodland: true,
            blend_selection: false,
            strength: 8.0,
            blend: 65,
            target: 70.0,
            material: Material::Grass,
            water_level: 63,
            biome: Biome::Forest,
            woodland: 70,
        }
    }
}

impl Default for Map {
    fn default() -> Self {
        Self {
            tiles: HashMap::new(),
            selection_bounds: OnceCell::new(),
            other_terrains: Vec::new(),
            camera: Camera::default(),
            terrain: Terrain::from_fn_with_water(SIZE as u32, SIZE as u32, 63, |x, z| {
                elevation(x as f32, z as f32)
            })
            .expect("valid demo dimensions"),
            project_path: None,
            unsaved: false,
            demo: true,
            last_dab: None,
        }
    }
}

#[derive(Clone, Copy)]
struct Camera {
    centre: Vec2,
    zoom: f32,
}

impl Default for Camera {
    fn default() -> Self {
        Self {
            centre: Vec2::splat(SIZE / 2.0),
            zoom: 1.0,
        }
    }
}

impl Camera {
    fn to_screen(self, origin: Pos2, world: Vec2, scale: f32) -> Pos2 {
        origin + (world - self.centre) * scale
    }

    fn from_screen(self, origin: Pos2, screen: Pos2, scale: f32) -> Vec2 {
        self.centre + (screen - origin) / scale
    }

    fn zoom_at(&mut self, origin: Pos2, cursor: Pos2, fit: f32, factor: f32) {
        let anchor = self.from_screen(origin, cursor, self.zoom * fit);
        self.zoom = (self.zoom * factor).clamp(0.35, 18.0);
        self.centre = anchor - (cursor - origin) / (self.zoom * fit);
    }
}

struct Tile {
    terrain: TextureHandle,
    contours: TextureHandle,
    biomes: Option<TextureHandle>,
    woodland: Option<TextureHandle>,
    selection: Option<TextureHandle>,
}

impl Map {
    pub fn reset(&mut self) {
        self.camera = Camera {
            centre: Vec2::new(self.terrain.width() as f32, self.terrain.depth() as f32) / 2.0,
            zoom: 1.0,
        };
    }

    pub fn open(&mut self, path: &Path) -> Result<(), String> {
        let project = is_project(path)?;
        if project {
            let mut terrains = worldpainter_terrain_core::world_project::open(path)
                .map_err(|error| error.to_string())?;
            let active = terrains.remove(0);
            self.replace_dimensions(active, terrains);
        } else {
            let terrain = Terrain::open_png(path).map_err(|error| error.to_string())?;
            self.replace_terrain(terrain);
        }
        self.project_path = project.then(|| path.to_owned());
        self.unsaved = false;
        Ok(())
    }

    pub fn replace_dimensions(&mut self, active: Terrain, others: Vec<Terrain>) {
        self.replace_terrain(active);
        self.other_terrains = others;
    }

    pub fn replace_terrain(&mut self, terrain: Terrain) {
        self.terrain = terrain;
        self.project_path = None;
        self.other_terrains.clear();
        self.unsaved = true;
        self.selection_bounds.take();
        self.tiles.clear();
        self.demo = false;
        self.last_dab = None;
        self.reset();
    }

    pub fn dimension(&self) -> WorldDimension {
        self.terrain.dimension
    }

    pub fn has_dimension(&self, dimension: WorldDimension) -> bool {
        self.dimension() == dimension
            || self
                .other_terrains
                .iter()
                .any(|terrain| terrain.dimension == dimension)
    }

    pub fn select_or_add_dimension(&mut self, dimension: WorldDimension) {
        if self.dimension() == dimension {
            return;
        }
        self.finish_stroke();
        let terrain = if let Some(index) = self
            .other_terrains
            .iter()
            .position(|terrain| terrain.dimension == dimension)
        {
            self.other_terrains.swap_remove(index)
        } else {
            let (width, depth) = self.dimensions();
            let mut terrain = Terrain::from_fn(width, depth, |_, _| 64.0)
                .expect("current terrain dimensions are valid");
            terrain.dimension = dimension;
            self.unsaved = true;
            terrain
        };
        self.other_terrains
            .push(std::mem::replace(&mut self.terrain, terrain));
        self.selection_bounds.take();
        self.tiles.clear();
        self.demo = false;
        self.reset();
    }

    pub fn dimensions(&self) -> (u32, u32) {
        (self.terrain.width(), self.terrain.depth())
    }

    pub fn resize(&mut self, size: (u32, u32), origin: (i32, i32), fill: f32) {
        self.finish_stroke();
        if self.terrain.resize(size, origin, fill) {
            self.unsaved = true;
            self.demo = false;
            self.selection_bounds.take();
            self.tiles.clear();
            self.reset();
        }
    }

    pub fn merge_project(
        &mut self,
        path: &Path,
        origin: (i32, i32),
        fields: MergeFields,
    ) -> Result<Option<Bounds>, String> {
        if !is_project(path)? {
            return Err("Select a Rust .wpt project.".to_owned());
        }
        let source = worldpainter_terrain_core::world_project::open(path)
            .map_err(|error| error.to_string())?
            .into_iter()
            .find(|terrain| terrain.dimension == self.dimension())
            .ok_or("The source project has no terrain for the active dimension.")?;
        self.finish_stroke();
        let bounds = self.terrain.merge_selected_from(&source, origin, fields);
        if let Some(bounds) = bounds {
            self.unsaved = true;
            self.invalidate(bounds);
        }
        Ok(bounds)
    }

    pub fn mirror(&mut self, axis: MirrorAxis) -> bool {
        self.reorient(|terrain| terrain.mirror(axis))
    }

    pub fn rotate(&mut self, rotation: Rotation) -> bool {
        self.reorient(|terrain| terrain.rotate(rotation))
    }

    pub fn scale(
        &mut self,
        size: (u32, u32),
        percent: u16,
        pivot: i16,
    ) -> Result<bool, &'static str> {
        self.finish_stroke();
        let old_size = self.dimensions();
        let changed = self.terrain.scale(size, percent, pivot)?;
        if changed {
            self.refresh_transformed_terrain(old_size);
        }
        Ok(changed)
    }

    fn reorient(&mut self, transform: impl FnOnce(&mut Terrain) -> bool) -> bool {
        self.finish_stroke();
        let old_size = self.dimensions();
        let changed = transform(&mut self.terrain);
        if changed {
            self.refresh_transformed_terrain(old_size);
        }
        changed
    }

    fn refresh_transformed_terrain(&mut self, old_size: (u32, u32)) {
        self.selection_bounds.take();
        self.tiles.clear();
        self.unsaved = true;
        self.demo = false;
        if old_size != self.dimensions() {
            self.reset();
        }
    }

    pub fn shift_height(&mut self, blocks: i16, move_water: bool) -> bool {
        self.finish_stroke();
        if self.terrain.shift_height(blocks, move_water) {
            self.unsaved = true;
            self.selection_bounds.take();
            self.tiles.clear();
            true
        } else {
            false
        }
    }

    pub fn save(&mut self, path: &Path) -> Result<(), String> {
        self.finish_stroke();
        if is_project(path)? {
            worldpainter_terrain_core::world_project::save(
                path,
                &self.terrain,
                &self.other_terrains,
            )
            .map_err(|error| error.to_string())?;
            self.project_path = Some(path.to_owned());
            self.unsaved = false;
            Ok(())
        } else {
            self.terrain
                .save_png(path)
                .map_err(|error| error.to_string())
        }
    }

    pub fn has_unsaved_changes(&self) -> bool {
        self.unsaved
    }

    pub fn project_path(&self) -> Option<&Path> {
        self.project_path.as_deref()
    }

    pub fn replace_project(&mut self, path: &Path) -> Result<(), String> {
        self.finish_stroke();
        worldpainter_terrain_core::world_project::replace(
            path,
            &self.terrain,
            &self.other_terrains,
        )
        .map_err(|error| error.to_string())?;
        self.project_path = Some(path.to_owned());
        self.unsaved = false;
        Ok(())
    }

    pub fn has_multiple_dimensions(&self) -> bool {
        !self.other_terrains.is_empty()
    }

    pub fn export_other_dimensions(&self) -> Vec<Terrain> {
        self.other_terrains
            .iter()
            .map(Terrain::export_snapshot)
            .collect()
    }

    pub fn preview_brush_area(&self, settings: BrushSettings, area: Option<Bounds>) -> u32 {
        let Some(brush) = settings.operation() else {
            return 0;
        };
        let strength = settings.strength_for(brush);
        match area {
            Some(region) => {
                self.terrain
                    .preview_region_brush(strength, brush, settings.filter, region)
            }
            None => self
                .terrain
                .preview_global_brush(strength, brush, settings.filter),
        }
    }

    pub fn apply_brush_area(&mut self, settings: BrushSettings, area: Option<Bounds>) -> u32 {
        let Some(brush) = settings.operation() else {
            return 0;
        };
        self.finish_stroke();
        let strength = settings.strength_for(brush);
        let changed = match area {
            Some(region) => {
                self.terrain
                    .apply_region_brush(strength, brush, settings.filter, region)
            }
            None => self
                .terrain
                .apply_global_brush(strength, brush, settings.filter),
        };
        if changed != 0 {
            self.unsaved = true;
            if let Some(region) = area {
                self.invalidate(region);
            } else {
                self.selection_bounds.take();
                self.tiles.clear();
            }
        }
        changed
    }

    pub fn export_snapshot(&mut self) -> Terrain {
        self.finish_stroke();
        self.terrain.export_snapshot()
    }

    pub fn can_undo(&self) -> bool {
        self.terrain.can_undo()
    }
    pub fn can_redo(&self) -> bool {
        self.terrain.can_redo()
    }
    pub fn undo(&mut self) {
        self.finish_stroke();
        let old_size = self.dimensions();
        if let Some(bounds) = self.terrain.undo() {
            self.refresh_after_history(old_size, bounds);
        }
    }

    pub fn redo(&mut self) {
        self.finish_stroke();
        let old_size = self.dimensions();
        if let Some(bounds) = self.terrain.redo() {
            self.refresh_after_history(old_size, bounds);
        }
    }

    fn refresh_after_history(&mut self, old_size: (u32, u32), bounds: Bounds) {
        self.unsaved = true;
        if old_size == self.dimensions() {
            self.invalidate(bounds);
        } else {
            self.selection_bounds.take();
            self.tiles.clear();
            self.reset();
        }
    }

    pub fn finish_stroke(&mut self) {
        self.terrain.finish_stroke();
        self.last_dab = None;
    }

    fn invalidate(&mut self, bounds: Bounds) {
        self.selection_bounds.take();
        // Shading also depends on the neighbouring sample.
        let min_x = bounds.min_x.saturating_sub(1) / TILE_SIZE;
        let min_z = bounds.min_z.saturating_sub(1) / TILE_SIZE;
        let max_x = (bounds.max_x + 1) / TILE_SIZE;
        let max_z = (bounds.max_z + 1) / TILE_SIZE;
        for z in min_z..=max_z {
            for x in min_x..=max_x {
                self.tiles.remove(&(x, z));
            }
        }
    }

    fn draw_stroke(&mut self, point: Vec2, settings: BrushSettings, brush: Brush) {
        if !(0.0..self.terrain.width() as f32).contains(&point.x)
            || !(0.0..self.terrain.depth() as f32).contains(&point.y)
        {
            self.last_dab = None;
            return;
        }
        let strength = settings.strength_for(brush);
        let start = self.last_dab.unwrap_or(point);
        let distance = (point - start).length();
        let spacing = (settings.radius as f32 / 3.0).max(1.0);
        let steps = if self.last_dab.is_none() {
            1
        } else {
            (distance / spacing).floor() as u32
        };
        for step in 1..=steps {
            let at = if distance > 0.0 {
                start + (point - start) * (step as f32 * spacing / distance).min(1.0)
            } else {
                point
            };
            if let Some(bounds) = self.terrain.dab_filtered(
                (at.x, at.y),
                settings.radius,
                strength,
                brush,
                settings.tip,
                settings.filter,
            ) {
                self.unsaved = true;
                self.invalidate(bounds);
            }
            self.last_dab = Some(at);
        }
    }

    pub fn zoom(&self) -> f32 {
        self.camera.zoom
    }

    pub fn show(
        &mut self,
        ui: &mut egui::Ui,
        contours: bool,
        roads: bool,
        biomes: bool,
        woodland: bool,
        brush: BrushSettings,
    ) {
        let (rect, response) = ui.allocate_exact_size(ui.available_size(), Sense::click_and_drag());
        if rect.width() < 2.0 || rect.height() < 2.0 {
            return;
        }
        let painter = ui.painter_at(rect);
        painter.rect_filled(rect, 0.0, Color32::from_rgb(16, 25, 30));
        let width = self.terrain.width();
        let depth = self.terrain.depth();
        let fit = (rect.width() / width as f32).min(rect.height() / depth as f32) * 0.94;
        let origin = rect.center();
        if brush.tool == Tool::Pan && response.dragged() {
            self.camera.centre -= response.drag_delta() / (fit * self.camera.zoom);
        }
        if let Some(cursor) = response.hover_pos() {
            let scroll = ui.input(|input| input.smooth_scroll_delta.y);
            if scroll != 0.0 {
                self.camera
                    .zoom_at(origin, cursor, fit, (scroll * 0.004).exp());
            }
        }
        let scale = self.camera.zoom * fit;
        if brush.tool == Tool::CopySelection && response.clicked() {
            if let Some(cursor) = response.interact_pointer_pos() {
                let world = self.camera.from_screen(origin, cursor, scale);
                let target = (world.x.floor() as i32, world.y.floor() as i32);
                self.finish_stroke();
                if let Some(bounds) = self.terrain.copy_selection_with_blend(
                    target,
                    brush.copy_fields,
                    brush.replace_woodland,
                    brush.blend_selection,
                ) {
                    self.unsaved = true;
                    self.invalidate(bounds);
                }
            }
        }
        if let Some(operation) = brush.operation() {
            if response.drag_started_by(egui::PointerButton::Primary) || response.clicked() {
                self.terrain.begin_stroke();
                self.last_dab = None;
            }
            if response.dragged_by(egui::PointerButton::Primary) || response.clicked() {
                if let Some(cursor) = response.interact_pointer_pos() {
                    self.draw_stroke(
                        self.camera.from_screen(origin, cursor, scale),
                        brush,
                        operation,
                    );
                }
            }
            if response.clicked() || response.drag_stopped() {
                self.finish_stroke();
            }
        }
        let uv = Rect::from_min_max(Pos2::ZERO, Pos2::new(1.0, 1.0));
        for z in 0..depth.div_ceil(TILE_SIZE) {
            for x in 0..width.div_ceil(TILE_SIZE) {
                let px = x * TILE_SIZE;
                let pz = z * TILE_SIZE;
                let size = [(width - px).min(TILE_SIZE), (depth - pz).min(TILE_SIZE)];
                let min = self
                    .camera
                    .to_screen(origin, Vec2::new(px as f32, pz as f32), scale);
                let destination =
                    Rect::from_min_size(min, Vec2::new(size[0] as f32, size[1] as f32) * scale);
                if !destination.intersects(rect) {
                    continue;
                }
                let tile = self
                    .tiles
                    .entry((x, z))
                    .or_insert_with(|| make_tile(ui.ctx(), &self.terrain, px, pz, size));
                painter.image(tile.terrain.id(), destination, uv, Color32::WHITE);
                if biomes {
                    if let Some(texture) = &tile.biomes {
                        painter.image(texture.id(), destination, uv, Color32::WHITE);
                    }
                }
                if woodland {
                    if let Some(texture) = &tile.woodland {
                        painter.image(texture.id(), destination, uv, Color32::WHITE);
                    }
                }
                if let Some(texture) = &tile.selection {
                    painter.image(texture.id(), destination, uv, Color32::WHITE);
                }
                if contours {
                    painter.image(tile.contours.id(), destination, uv, Color32::WHITE);
                }
            }
        }

        if roads && self.demo {
            let bounds = Rect::from_min_max(
                self.camera.to_screen(origin, Vec2::ZERO, scale),
                self.camera.to_screen(origin, Vec2::splat(SIZE), scale),
            );
            let road_painter = painter.with_clip_rect(rect.intersect(bounds));
            let points: Vec<_> = ROAD
                .iter()
                .map(|&(x, y)| self.camera.to_screen(origin, Vec2::new(x, y), scale))
                .collect();
            let width = (3.0 * scale).clamp(1.2, 10.0);
            road_painter.add(egui::Shape::line(
                points.clone(),
                Stroke::new(width + 2.0, Color32::from_rgb(48, 36, 28)),
            ));
            road_painter.add(egui::Shape::line(
                points,
                Stroke::new(width, Color32::from_rgb(245, 204, 139)),
            ));
        }

        if let Some(cursor) = response.hover_pos() {
            let world = self.camera.from_screen(origin, cursor, scale);
            if brush.tool == Tool::CopySelection {
                if let Some(bounds) = *self
                    .selection_bounds
                    .get_or_init(|| self.terrain.selection_bounds())
                {
                    let top_left = Vec2::new(world.x.floor(), world.y.floor());
                    let size = Vec2::new(
                        (bounds.max_x - bounds.min_x + 1) as f32,
                        (bounds.max_z - bounds.min_z + 1) as f32,
                    );
                    painter.rect_stroke(
                        Rect::from_min_size(
                            self.camera.to_screen(origin, top_left, scale),
                            size * scale,
                        ),
                        0.0,
                        Stroke::new(1.5_f32, Color32::WHITE),
                        egui::StrokeKind::Middle,
                    );
                }
            }
            if let Some(height) = (world.x >= 0.0 && world.y >= 0.0)
                .then(|| self.terrain.height(world.x as u32, world.y as u32))
                .flatten()
            {
                if !matches!(brush.tool, Tool::Pan | Tool::CopySelection) {
                    let radius = brush.radius as f32 * scale;
                    let stroke = Stroke::new(1.5_f32, Color32::WHITE);
                    match brush.tip.shape {
                        BrushShape::Circle => painter.circle_stroke(cursor, radius, stroke),
                        BrushShape::Square => painter.rect_stroke(
                            Rect::from_center_size(cursor, Vec2::splat(2.0 * radius)),
                            0.0,
                            stroke,
                            egui::StrokeKind::Middle,
                        ),
                        BrushShape::Diamond => painter.add(egui::Shape::closed_line(
                            vec![
                                cursor + Vec2::new(0.0, -radius),
                                cursor + Vec2::new(radius, 0.0),
                                cursor + Vec2::new(0.0, radius),
                                cursor + Vec2::new(-radius, 0.0),
                            ],
                            stroke,
                        )),
                    };
                }
                painter.text(
                    rect.left_bottom() + Vec2::new(12.0, -12.0),
                    egui::Align2::LEFT_BOTTOM,
                    {
                        let mut label = format!(
                            "X {}   Z {}   Y {:.0}",
                            world.x as u32, world.y as u32, height
                        );
                        if let Some(level) = self
                            .terrain
                            .water_level(world.x as u32, world.y as u32)
                            .filter(|level| f32::from(*level) > height)
                        {
                            label.push_str(&format!("   Water Y {level}"));
                        }
                        if biomes {
                            if let Some(biome) = self.terrain.biome(world.x as u32, world.y as u32)
                            {
                                label.push_str(&format!("   {}", biome.label()));
                            }
                        }
                        label
                    },
                    egui::FontId::monospace(13.0),
                    Color32::WHITE,
                );
            }
        }
    }
}

pub fn is_project(path: &Path) -> Result<bool, String> {
    let extension = path
        .extension()
        .and_then(|value| value.to_str())
        .unwrap_or_default();
    if extension.eq_ignore_ascii_case("wpt") {
        Ok(true)
    } else if extension.eq_ignore_ascii_case("png") {
        Ok(false)
    } else {
        Err("Use a .wpt terrain project or a .png heightmap.".to_owned())
    }
}

fn elevation(x: f32, y: f32) -> f32 {
    let valley = 83.0 + 29.0 * (x / 69.0).sin() + 0.20 * x;
    let ridge = (-(x - 340.0).powi(2) / 75_000.0 - (y - 125.0).powi(2) / 14_000.0).exp();
    let west = (-(x - 110.0).powi(2) / 16_000.0 - (y - 147.0).powi(2) / 21_000.0).exp();
    let river = (-(y - valley).powi(2) / 230.0).exp();
    70.0 + 113.0 * ridge + 70.0 * west - 27.0 * river
        + 6.0 * (x / 21.0 + y / 30.0).sin() * (y / 19.0).cos()
        + 2.0 * (x / 5.0).sin() * (y / 7.0).cos()
}

fn make_tile(ctx: &egui::Context, model: &Terrain, x: u32, z: u32, size: [u32; 2]) -> Tile {
    let area = (size[0] * size[1]) as usize;
    let mut terrain = Vec::with_capacity(area);
    let mut contours = Vec::with_capacity(area);
    let mut biomes = Vec::with_capacity(area);
    let mut woodland = Vec::with_capacity(area);
    let mut selection = Vec::with_capacity(area);
    for row in 0..size[1] {
        for column in 0..size[0] {
            let px = x + column;
            let pz = z + row;
            selection.push(if model.is_selected(px, pz) {
                Color32::from_rgba_unmultiplied(255, 215, 72, 100)
            } else {
                Color32::TRANSPARENT
            });
            let height = model.height(px, pz).unwrap();
            biomes.push(biome_colour(model.biome(px, pz).unwrap()));
            let density = model.woodland(px, pz).unwrap();
            let alpha = if density == 0 { 0 } else { 35 + density };
            let (r, g, b) = if (px / 2 + pz / 2) % 2 == 0 {
                (33, 99, 55)
            } else {
                (173, 215, 91)
            };
            woodland.push(Color32::from_rgba_unmultiplied(r, g, b, alpha));
            if let Some(level) = model
                .water_level(px, pz)
                .filter(|level| f32::from(*level) > height)
            {
                let depth = (f32::from(level) - height).clamp(0.0, 40.0);
                terrain.push(Color32::from_rgb(
                    28,
                    (115.0 - depth).round() as u8,
                    (145.0 - depth).round() as u8,
                ));
                contours.push(Color32::TRANSPARENT);
                continue;
            }
            let east = model.height(px + 1, pz).unwrap_or(height);
            let north = model.height(px, pz.saturating_sub(1)).unwrap_or(height);
            let base = match model.material(px, pz).unwrap() {
                Material::Grass => [72.0, 113.0, 78.0],
                Material::Dirt => [128.0, 89.0, 62.0],
                Material::Stone => [146.0, 151.0, 153.0],
                Material::Sand => [200.0, 179.0, 125.0],
                Material::Gravel => [126.0, 117.0, 111.0],
                Material::Automatic => match height {
                    h if h < 66.0 => [151.0, 143.0, 101.0],
                    h if h < 100.0 => [72.0, 113.0, 78.0],
                    h if h < 130.0 => [95.0, 130.0, 89.0],
                    h if h < 158.0 => [136.0, 142.0, 105.0],
                    h if h < 180.0 => [170.0, 163.0, 140.0],
                    _ => [206.0, 207.0, 191.0],
                },
            };
            let shade = (0.97 + (north - height + east - height) * 0.14).clamp(0.62, 1.32);
            let [r, g, b] = base.map(|value| (value * shade).clamp(0.0, 255.0) as u8);
            terrain.push(Color32::from_rgb(r, g, b));
            let band = (height / 10.0).floor();
            contours.push(
                if height > 66.0
                    && (band != (east / 10.0).floor() || band != (north / 10.0).floor())
                {
                    Color32::from_black_alpha(65)
                } else {
                    Color32::TRANSPARENT
                },
            );
        }
    }
    let tex = |label, pixels| {
        ctx.load_texture(
            format!("{label}-{x}-{z}"),
            ColorImage::new(size.map(|value| value as usize), pixels),
            egui::TextureOptions::NEAREST,
        )
    };
    Tile {
        terrain: tex("terrain", terrain),
        contours: tex("contours", contours),
        biomes: biomes
            .iter()
            .any(|&colour| colour != Color32::TRANSPARENT)
            .then(|| tex("biomes", biomes)),
        woodland: woodland
            .iter()
            .any(|&colour| colour != Color32::TRANSPARENT)
            .then(|| tex("woodland", woodland)),
        selection: selection
            .iter()
            .any(|&colour| colour != Color32::TRANSPARENT)
            .then(|| tex("selection", selection)),
    }
}

pub fn biome_colour(biome: Biome) -> Color32 {
    let (r, g, b) = match biome {
        Biome::Automatic => return Color32::TRANSPARENT,
        Biome::Plains => (164, 220, 91),
        Biome::Forest => (22, 126, 43),
        Biome::Desert => (255, 195, 72),
        Biome::Swamp => (147, 104, 173),
        Biome::Taiga => (54, 199, 183),
        Biome::SnowyPlains => (219, 239, 255),
        Biome::Ocean => (28, 121, 247),
    };
    Color32::from_rgba_unmultiplied(r, g, b, 145)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn merge_project_uses_the_matching_dimension_and_keeps_destination_history() {
        let path =
            std::env::temp_dir().join(format!("worldpainter-merge-{}.wpt", std::process::id()));
        let mut source = Terrain::from_fn(3, 5, |_, _| 40.0).unwrap();
        source.dimension = WorldDimension::Nether;
        let overworld = Terrain::from_fn(3, 5, |_, _| 90.0).unwrap();
        worldpainter_terrain_core::world_project::save(&path, &overworld, &[source]).unwrap();
        let mut map = Map::default();
        map.select_or_add_dimension(WorldDimension::Nether);
        assert!(map
            .merge_project(&path, (4, 5), MergeFields::default())
            .unwrap()
            .is_some());
        assert!((map.terrain.height(4, 5).unwrap() - 40.0).abs() < 0.01);
        map.undo();
        assert!((map.terrain.height(4, 5).unwrap() - 64.0).abs() < 0.01);
        map.select_or_add_dimension(WorldDimension::End);
        assert!(map
            .merge_project(&path, (0, 0), MergeFields::default())
            .is_err());
        assert!(!map.can_undo());
        std::fs::remove_file(path).unwrap();
    }

    #[test]
    fn editing_dimensions_keeps_their_history_and_saves_them_together() {
        let path = std::env::temp_dir().join(format!(
            "worldpainter-dimensions-{}.wpt",
            std::process::id()
        ));
        let mut map = Map::default();
        map.replace_terrain(Terrain::from_fn(8, 8, |_, _| 80.0).unwrap());
        map.select_or_add_dimension(WorldDimension::Nether);
        map.terrain.begin_stroke();
        map.draw_stroke(Vec2::splat(4.5), BrushSettings::default(), Brush::Raise);
        map.select_or_add_dimension(WorldDimension::Overworld);
        assert_eq!(
            map.terrain.height(4, 4),
            Terrain::from_fn(1, 1, |_, _| 80.0).unwrap().height(0, 0)
        );
        assert!(!map.can_undo());
        map.select_or_add_dimension(WorldDimension::Nether);
        assert!(map.can_undo());
        map.save(&path).unwrap();

        let mut reopened = Map::default();
        reopened.open(&path).unwrap();
        assert_eq!(reopened.dimension(), WorldDimension::Nether);
        assert!(reopened.terrain.height(4, 4).unwrap() > 70.0);
        reopened.select_or_add_dimension(WorldDimension::Overworld);
        assert!(!reopened.has_unsaved_changes());
        assert!((reopened.terrain.height(4, 4).unwrap() - 80.0).abs() < 0.01);
        std::fs::remove_file(path).unwrap();
    }

    #[test]
    fn dirty_state_survives_png_export_and_failed_project_save() {
        let path =
            std::env::temp_dir().join(format!("worldpainter-dirty-{}.wpt", std::process::id()));
        let png = path.with_extension("png");
        let mut map = Map::default();
        assert!(!map.has_unsaved_changes());
        map.replace_terrain(Terrain::from_fn(8, 8, |_, _| 64.0).unwrap());
        assert!(map.has_unsaved_changes());
        map.save(&path).unwrap();
        assert!(!map.has_unsaved_changes());

        map.terrain.begin_stroke();
        map.draw_stroke(Vec2::splat(4.5), BrushSettings::default(), Brush::Raise);
        assert!(map.has_unsaved_changes());
        assert!(map.save(&path).is_err());
        map.save(&png).unwrap();
        assert!(map.has_unsaved_changes());
        map.replace_project(&path).unwrap();
        assert!(!map.has_unsaved_changes());
        map.undo();
        assert!(map.has_unsaved_changes());
        map.open(&path).unwrap();
        assert!(!map.has_unsaved_changes());
        std::fs::remove_file(png).unwrap();
        std::fs::remove_file(path).unwrap();
    }

    #[test]
    fn native_project_target_follows_open_save_and_terrain_replacement() {
        let path = std::env::temp_dir().join(format!(
            "worldpainter-desktop-save-{}.wpt",
            std::process::id()
        ));
        let png = path.with_extension("png");
        let mut map = Map::default();
        map.replace_terrain(Terrain::from_fn(3, 5, |_, _| 64.0).unwrap());
        assert_eq!(map.project_path(), None);
        map.save(&path).unwrap();
        assert_eq!(map.project_path(), Some(path.as_path()));
        map.save(&png).unwrap();
        assert_eq!(map.project_path(), Some(path.as_path()));
        map.open(&png).unwrap();
        assert_eq!(map.project_path(), None);
        map.open(&path).unwrap();
        assert_eq!(map.project_path(), Some(path.as_path()));
        map.replace_terrain(Terrain::from_fn(5, 3, |_, _| 72.0).unwrap());
        assert_eq!(map.project_path(), None);
        map.replace_project(&path).unwrap();
        assert_eq!(map.project_path(), Some(path.as_path()));
        assert_eq!(Terrain::open_project(&path).unwrap().width(), 5);
        std::fs::remove_file(png).unwrap();
        std::fs::remove_file(path).unwrap();
    }

    #[test]
    fn cursor_keeps_its_world_position_when_zooming() {
        let mut camera = Camera::default();
        let origin = Pos2::new(450.0, 310.0);
        let cursor = Pos2::new(530.0, 250.0);
        let before = camera.from_screen(origin, cursor, 0.82);
        camera.zoom_at(origin, cursor, 0.82, 2.0);
        let after = camera.from_screen(origin, cursor, camera.zoom * 0.82);
        assert!((before - after).length() < 0.001);
    }
}
