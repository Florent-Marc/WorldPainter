#![cfg_attr(target_os = "windows", windows_subsystem = "windows")]

mod map;

use eframe::egui::{self, Color32, RichText, WidgetText};
use egui_dock::{DockArea, DockState, NodeIndex, Style, TabViewer};
use map::Map;
use serde::{Deserialize, Serialize};

const SETTINGS_KEY: &str = "desktop-prototype-v1";
const HIGHLIGHT: Color32 = Color32::from_rgb(125, 219, 180);

fn main() -> eframe::Result {
    let options = eframe::NativeOptions {
        renderer: eframe::Renderer::Wgpu,
        viewport: egui::ViewportBuilder::default()
            .with_app_id("org.pepsoft.WorldPainter.RustPrototype")
            .with_inner_size([1120.0, 770.0])
            .with_min_inner_size([700.0, 460.0]),
        ..Default::default()
    };
    eframe::run_native(
        "WorldPainter · Rust prototype",
        options,
        Box::new(|cc| {
            let mut visuals = egui::Visuals::dark();
            visuals.panel_fill = Color32::from_rgb(27, 38, 44);
            visuals.window_fill = Color32::from_rgb(33, 45, 50);
            visuals.selection.bg_fill = Color32::from_rgb(39, 101, 80);
            cc.egui_ctx.set_visuals(visuals);
            cc.egui_ctx.set_embed_viewports(false);
            Ok(Box::new(Desktop::new(cc.storage)))
        }),
    )
}

#[derive(Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
enum Tab {
    Map,
    Layers,
    Legend,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
enum PaletteMode {
    #[default]
    Docked,
    Floating,
    AutoHide,
}

#[derive(Serialize, Deserialize)]
struct Layout {
    dock: DockState<Tab>,
    palette: PaletteMode,
}

impl Default for Layout {
    fn default() -> Self {
        let mut dock = DockState::new(vec![Tab::Map]);
        dock.main_surface_mut().split_right(
            NodeIndex::root(),
            0.77,
            vec![Tab::Layers, Tab::Legend],
        );
        Self {
            dock,
            palette: PaletteMode::Docked,
        }
    }
}

impl Layout {
    fn set_palette(&mut self, mode: PaletteMode) {
        if let Some(position) = self.dock.find_tab(&Tab::Layers) {
            if mode != PaletteMode::Docked {
                self.dock.remove_tab(position);
            }
        } else if mode == PaletteMode::Docked {
            if let Some((surface, node, _)) = self.dock.find_tab(&Tab::Legend) {
                self.dock.set_focused_node_and_surface((surface, node));
            }
            self.dock.push_to_focused_leaf(Tab::Layers);
        }
        if let Some(position) = self.dock.find_tab(&Tab::Layers) {
            self.dock.set_active_tab(position);
        }
        self.palette = mode;
    }
}

#[derive(Serialize, Deserialize)]
struct Layers {
    contours: bool,
    roads: bool,
}

impl Default for Layers {
    fn default() -> Self {
        Self {
            contours: true,
            roads: true,
        }
    }
}

#[derive(Default, Serialize, Deserialize)]
struct Settings {
    layout: Layout,
    layers: Layers,
}

struct Desktop {
    settings: Settings,
    map: Map,
    drawer: Option<egui::Rect>,
}

impl Desktop {
    fn new(storage: Option<&dyn eframe::Storage>) -> Self {
        let mut settings: Settings = storage
            .and_then(|storage| eframe::get_value(storage, SETTINGS_KEY))
            .unwrap_or_default();
        let mode = settings.layout.palette;
        let has_layers_tab = settings.layout.dock.find_tab(&Tab::Layers).is_some();
        if has_layers_tab != (mode == PaletteMode::Docked) {
            settings.layout.set_palette(mode);
        }
        Self {
            settings,
            map: Map::default(),
            drawer: None,
        }
    }

    fn set_palette(&mut self, mode: PaletteMode) {
        self.drawer = None;
        self.settings.layout.set_palette(mode);
    }

    fn floating_palette(&mut self, ctx: &egui::Context) {
        let mut close = false;
        ctx.show_viewport_immediate(
            egui::ViewportId::from_hash_of("worldpainter-floating-layers"),
            egui::ViewportBuilder::default()
                .with_title("WorldPainter · Layers")
                .with_inner_size([290.0, 240.0])
                .with_min_inner_size([230.0, 160.0]),
            |context, class| {
                close = context.input(|input| input.viewport().close_requested());
                if class == egui::ViewportClass::Embedded {
                    egui::Window::new("Layers").show(context, |ui| {
                        show_layers(ui, &mut self.settings.layers);
                        close |= ui.button("Dock palette").clicked();
                    });
                } else {
                    egui::CentralPanel::default().show(context, |ui| {
                        show_layers(ui, &mut self.settings.layers);
                        ui.add_space(12.0);
                        close |= ui.button("Dock palette").clicked();
                    });
                }
            },
        );
        if close {
            self.set_palette(PaletteMode::Docked);
        }
    }

    fn auto_hide_rail(&mut self, ctx: &egui::Context) {
        let rail = egui::SidePanel::right("auto-hide-tab")
            .resizable(false)
            .exact_width(64.0)
            .show(ctx, |ui| {
                ui.add_space(8.0);
                ui.button("Layers")
                    .on_hover_text("Reveal the layer palette")
            });
        let pointer = ctx.pointer_hover_pos();
        let over_drawer =
            pointer.is_some_and(|p| self.drawer.is_some_and(|rect| rect.expand(4.0).contains(p)));
        let escape = ctx.input(|input| input.key_pressed(egui::Key::Escape));
        if escape || !(rail.inner.hovered() || rail.inner.clicked() || over_drawer) {
            self.drawer = None;
            return;
        }
        let mut dock = false;
        let overlay = egui::Area::new(egui::Id::new("auto-hide-palette"))
            .order(egui::Order::Foreground)
            .movable(false)
            .pivot(egui::Align2::RIGHT_TOP)
            .fixed_pos(rail.response.rect.left_top())
            .show(ctx, |ui| {
                egui::Frame::window(ui.style()).show(ui, |ui| {
                    ui.set_min_width(215.0);
                    show_layers(ui, &mut self.settings.layers);
                    ui.add_space(8.0);
                    dock = ui.button("Dock palette").clicked();
                });
            });
        self.drawer = Some(overlay.response.rect.union(rail.inner.rect));
        if dock {
            self.set_palette(PaletteMode::Docked);
        }
    }
}

impl eframe::App for Desktop {
    fn update(&mut self, ctx: &egui::Context, _frame: &mut eframe::Frame) {
        egui::TopBottomPanel::top("workspace-toolbar").show(ctx, |ui| {
            ui.horizontal(|ui| {
                ui.heading(RichText::new("WorldPainter").color(HIGHLIGHT));
                ui.separator();
                ui.label("Demo terrain");
                ui.separator();
                ui.label("Layers");
                for (mode, label) in [
                    (PaletteMode::Docked, "Docked"),
                    (PaletteMode::Floating, "Floating"),
                    (PaletteMode::AutoHide, "Auto-hide"),
                ] {
                    if ui
                        .selectable_label(self.settings.layout.palette == mode, label)
                        .clicked()
                    {
                        self.set_palette(mode);
                    }
                }
                ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                    if ui.button("Reset view").clicked() {
                        self.map.reset();
                    }
                    ui.label(format!("{:.0}%", self.map.zoom() * 100.0));
                    if ui.button("Reset layout").clicked() {
                        self.settings.layout = Layout::default();
                        self.drawer = None;
                    }
                });
            });
        });
        if self.settings.layout.palette == PaletteMode::AutoHide {
            self.auto_hide_rail(ctx);
        }
        egui::CentralPanel::default().show(ctx, |ui| {
            let style = Style::from_egui(ui.style());
            DockArea::new(&mut self.settings.layout.dock)
                .style(style)
                .show_leaf_collapse_buttons(false)
                .show_leaf_close_all_buttons(false)
                .show_inside(
                    ui,
                    &mut Tabs {
                        map: &mut self.map,
                        layers: &mut self.settings.layers,
                    },
                );
        });
        if self.settings.layout.palette == PaletteMode::Floating {
            self.floating_palette(ctx);
        }
    }

    fn save(&mut self, storage: &mut dyn eframe::Storage) {
        eframe::set_value(storage, SETTINGS_KEY, &self.settings);
    }
}

struct Tabs<'a> {
    map: &'a mut Map,
    layers: &'a mut Layers,
}

impl TabViewer for Tabs<'_> {
    type Tab = Tab;

    fn title(&mut self, tab: &mut Tab) -> WidgetText {
        match tab {
            Tab::Map => "Map",
            Tab::Layers => "Layers",
            Tab::Legend => "Legend",
        }
        .into()
    }

    fn ui(&mut self, ui: &mut egui::Ui, tab: &mut Tab) {
        match tab {
            Tab::Map => self.map.show(ui, self.layers.contours, self.layers.roads),
            Tab::Layers => show_layers(ui, self.layers),
            Tab::Legend => {
                ui.heading("Map legend");
                ui.colored_label(Color32::from_rgb(95, 159, 195), "Blue · water");
                ui.colored_label(Color32::from_rgb(129, 185, 133), "Green · low ground");
                ui.colored_label(Color32::from_rgb(203, 202, 180), "Pale · high ground");
                ui.colored_label(Color32::from_rgb(245, 204, 139), "Amber · road");
                ui.separator();
                ui.label("Drag the map to pan. Scroll to zoom around the pointer.");
            }
        }
    }

    fn is_closeable(&self, _tab: &Tab) -> bool {
        false
    }

    fn allowed_in_windows(&self, _tab: &mut Tab) -> bool {
        false
    }

    fn scroll_bars(&self, tab: &Tab) -> [bool; 2] {
        [*tab != Tab::Map; 2]
    }
}

fn show_layers(ui: &mut egui::Ui, layers: &mut Layers) {
    ui.heading("Map layers");
    ui.add_space(7.0);
    ui.checkbox(&mut layers.contours, "Elevation contours");
    ui.checkbox(&mut layers.roads, "Road alignment");
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn palette_modes_keep_a_single_docked_layer_tab() {
        let mut layout = Layout::default();
        for mode in [
            PaletteMode::Floating,
            PaletteMode::AutoHide,
            PaletteMode::Docked,
            PaletteMode::Docked,
        ] {
            layout.set_palette(mode);
            let count = layout
                .dock
                .iter_all_tabs()
                .filter(|(_, tab)| **tab == Tab::Layers)
                .count();
            assert_eq!(count, usize::from(mode == PaletteMode::Docked));
            assert!(layout.dock.find_tab(&Tab::Map).is_some());
        }
    }
    #[derive(Default)]
    struct MemoryStorage(std::collections::HashMap<String, String>);

    impl eframe::Storage for MemoryStorage {
        fn get_string(&self, key: &str) -> Option<String> {
            self.0.get(key).cloned()
        }
        fn set_string(&mut self, key: &str, value: String) {
            self.0.insert(key.to_owned(), value);
        }
        fn flush(&mut self) {}
    }

    #[test]
    fn reopening_restores_palette_mode_and_layer_visibility() {
        let mut desktop = Desktop::new(None);
        desktop.set_palette(PaletteMode::AutoHide);
        desktop.settings.layers.roads = false;
        let mut storage = MemoryStorage::default();
        eframe::App::save(&mut desktop, &mut storage);
        let reopened = Desktop::new(Some(&storage));
        assert_eq!(reopened.settings.layout.palette, PaletteMode::AutoHide);
        assert!(reopened
            .settings
            .layout
            .dock
            .find_tab(&Tab::Layers)
            .is_none());
        assert!(!reopened.settings.layers.roads);
    }
}
