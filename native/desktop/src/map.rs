use eframe::egui::{self, Color32, ColorImage, Pos2, Rect, Sense, Stroke, TextureHandle, Vec2};

const TILE: usize = 128;
const GRID: usize = 4;
const SIZE: f32 = (GRID * TILE) as f32;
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

#[derive(Default)]
pub struct Map {
    tiles: Vec<Tile>,
    camera: Camera,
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
}

impl Map {
    pub fn reset(&mut self) {
        self.camera = Camera::default();
    }

    pub fn zoom(&self) -> f32 {
        self.camera.zoom
    }

    pub fn show(&mut self, ui: &mut egui::Ui, contours: bool, roads: bool) {
        let (rect, response) = ui.allocate_exact_size(ui.available_size(), Sense::drag());
        if rect.width() < 2.0 || rect.height() < 2.0 {
            return;
        }
        let painter = ui.painter_at(rect);
        painter.rect_filled(rect, 0.0, Color32::from_rgb(16, 25, 30));
        if self.tiles.is_empty() {
            for y in 0..GRID {
                for x in 0..GRID {
                    self.tiles.push(make_tile(ui.ctx(), x, y));
                }
            }
        }

        let fit = (rect.width().min(rect.height()) / SIZE * 0.94).max(0.001);
        let origin = rect.center();
        if response.dragged() {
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
        let uv = Rect::from_min_max(Pos2::ZERO, Pos2::new(1.0, 1.0));
        for y in 0..GRID {
            for x in 0..GRID {
                let min = self.camera.to_screen(
                    origin,
                    Vec2::new((x * TILE) as f32, (y * TILE) as f32),
                    scale,
                );
                let destination = Rect::from_min_size(min, Vec2::splat(TILE as f32 * scale));
                if !destination.intersects(rect) {
                    continue;
                }
                let tile = &self.tiles[y * GRID + x];
                painter.image(tile.terrain.id(), destination, uv, Color32::WHITE);
                if contours {
                    painter.image(tile.contours.id(), destination, uv, Color32::WHITE);
                }
            }
        }

        if roads {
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
            if (0.0..SIZE).contains(&world.x) && (0.0..SIZE).contains(&world.y) {
                painter.text(
                    rect.left_bottom() + Vec2::new(12.0, -12.0),
                    egui::Align2::LEFT_BOTTOM,
                    format!(
                        "X {:.0}   Z {:.0}   Y {:.0}",
                        world.x,
                        world.y,
                        elevation(world.x, world.y)
                    ),
                    egui::FontId::monospace(13.0),
                    Color32::WHITE,
                );
            }
        }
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

fn make_tile(ctx: &egui::Context, x: usize, y: usize) -> Tile {
    let mut terrain = Vec::with_capacity(TILE * TILE);
    let mut contours = Vec::with_capacity(TILE * TILE);
    for row in 0..TILE {
        for column in 0..TILE {
            let px = (x * TILE + column) as f32;
            let py = (y * TILE + row) as f32;
            let height = elevation(px, py);
            let east = elevation(px + 1.0, py);
            let north = elevation(px, py - 1.0);
            let base = match height {
                h if h < 63.0 => [28.0, 88.0, 113.0],
                h if h < 66.0 => [151.0, 143.0, 101.0],
                h if h < 100.0 => [72.0, 113.0, 78.0],
                h if h < 130.0 => [95.0, 130.0, 89.0],
                h if h < 158.0 => [136.0, 142.0, 105.0],
                h if h < 180.0 => [170.0, 163.0, 140.0],
                _ => [206.0, 207.0, 191.0],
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
            format!("{label}-{x}-{y}"),
            ColorImage::new([TILE, TILE], pixels),
            egui::TextureOptions::NEAREST,
        )
    };
    Tile {
        terrain: tex("terrain", terrain),
        contours: tex("contours", contours),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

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
