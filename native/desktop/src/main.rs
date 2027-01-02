#![cfg_attr(target_os = "windows", windows_subsystem = "windows")]

mod map;

use eframe::egui::{self, Color32, RichText, WidgetText};
use egui_dock::{DockArea, DockState, NodeIndex, Style, TabViewer};
use map::{BrushSettings, Map, Tool};
use serde::{Deserialize, Serialize};
use std::path::{Path, PathBuf};
use std::process::{Command, Output, Stdio};
use std::sync::mpsc::{self, Receiver, TryRecvError};
use worldpainter_terrain_core::{
    Biome, Bounds, BrushFalloff, BrushShape, ChunkArea, HillSettings, Material, MergeFields,
    MirrorAxis, Rotation, SelectionFilter, Terrain, WaterFilter, WorldDimension, MAX_HEIGHT,
    MAX_SIDE, MIN_HEIGHT, TILE_SIZE,
};

const SETTINGS_KEY: &str = "desktop-prototype-v1";
const HIGHLIGHT: Color32 = Color32::from_rgb(125, 219, 180);

const UNDO_SHORTCUT: egui::KeyboardShortcut =
    egui::KeyboardShortcut::new(egui::Modifiers::COMMAND, egui::Key::Z);
const REDO_SHORTCUT: egui::KeyboardShortcut = egui::KeyboardShortcut::new(
    egui::Modifiers::COMMAND.plus(egui::Modifiers::SHIFT),
    egui::Key::Z,
);
const REDO_ALTERNATE: egui::KeyboardShortcut =
    egui::KeyboardShortcut::new(egui::Modifiers::CTRL, egui::Key::Y);

#[derive(Clone, Copy)]
struct WorldTileArea {
    x: i32,
    z: i32,
    width: u32,
    depth: u32,
}

fn dimension_label(dimension: WorldDimension) -> &'static str {
    match dimension {
        WorldDimension::Overworld => "Overworld",
        WorldDimension::Nether => "Nether",
        WorldDimension::End => "End",
    }
}

fn dimension_argument(dimension: WorldDimension) -> &'static str {
    match dimension {
        WorldDimension::Overworld => "--dimension=overworld",
        WorldDimension::Nether => "--dimension=nether",
        WorldDimension::End => "--dimension=end",
    }
}

fn dimension_selector(ui: &mut egui::Ui, id: &str, selected: &mut WorldDimension) {
    ui.horizontal(|ui| {
        ui.label("Dimension");
        egui::ComboBox::from_id_salt(id)
            .selected_text(dimension_label(*selected))
            .show_ui(ui, |ui| {
                for dimension in [
                    WorldDimension::Overworld,
                    WorldDimension::Nether,
                    WorldDimension::End,
                ] {
                    ui.selectable_value(selected, dimension, dimension_label(dimension));
                }
            });
    });
}

fn import_java_project(
    path: &Path,
    dimension: Option<WorldDimension>,
    area: Option<WorldTileArea>,
) -> Result<Vec<Terrain>, String> {
    let mut command = java_converter("org.pepsoft.worldpainter.tools.ConvertWorldToWpt")?;
    command.arg(path).arg("-");
    if let Some(area) = area {
        command.args([
            area.x.to_string(),
            area.z.to_string(),
            area.width.to_string(),
            area.depth.to_string(),
        ]);
    }
    match dimension {
        None => {
            command.arg("--dimension=all");
        }
        Some(WorldDimension::Overworld) => {}
        Some(dimension) => {
            command.arg(dimension_argument(dimension));
        }
    }
    let output = command.output().map_err(|error| {
        format!("Could not start Java. Install Java 17 or newer and check PATH. {error}")
    })?;
    let output = check_converter_output(output)?;
    let mut terrains = worldpainter_terrain_core::world_project::read(output.stdout.as_slice())
        .map_err(|error| error.to_string())?;
    if let Some(dimension) = dimension {
        if terrains.len() != 1 {
            return Err(
                "The Java converter returned multiple dimensions for a single-dimension import."
                    .to_owned(),
            );
        }
        terrains[0].dimension = dimension;
    }
    Ok(terrains)
}

fn export_java_project(
    terrain: &Terrain,
    other_terrains: &[Terrain],
    path: &Path,
    dimension: Option<WorldDimension>,
) -> Result<(), String> {
    let mut command = java_converter("org.pepsoft.worldpainter.tools.ConvertWptToWorld")?;
    command.arg("-").arg(path);
    if let Some(dimension) = dimension {
        command.arg(dimension_argument(dimension));
    }
    let mut child = command
        .stdin(Stdio::piped())
        .stdout(Stdio::null())
        .stderr(Stdio::piped())
        .spawn()
        .map_err(|error| {
            format!("Could not start Java. Install Java 17 or newer and check PATH. {error}")
        })?;
    let stdin = child.stdin.take().expect("converter stdin is piped");
    std::thread::scope(|scope| {
        let writer = scope.spawn(move || {
            worldpainter_terrain_core::world_project::write(stdin, terrain, other_terrains)
        });
        let output = child.wait_with_output().map_err(|error| error.to_string());
        let written = writer
            .join()
            .map_err(|_| "Could not send terrain to the Java converter.");
        check_converter_output(output?)?;
        written?.map_err(|error| error.to_string())
    })
}

fn java_converter(class: &str) -> Result<Command, String> {
    let classpath = std::env::var_os("WORLDPAINTER_JAVA_CLASSPATH")
        .filter(|value| !value.is_empty())
        .ok_or("Set WORLDPAINTER_JAVA_CLASSPATH to the WorldPainter.jar built with the .world converters.")?;
    let mut command = Command::new("java");
    command
        .arg("-Djava.awt.headless=true")
        .arg("-cp")
        .arg(classpath)
        .arg(class);
    Ok(command)
}

fn check_converter_output(output: Output) -> Result<Output, String> {
    if output.status.success() {
        return Ok(output);
    }
    let diagnostics = String::from_utf8_lossy(&output.stderr);
    Err(diagnostics
        .lines()
        .rev()
        .find(|line| !line.trim().is_empty())
        .unwrap_or("The Java converter failed.")
        .to_owned())
}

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
    #[serde(default)]
    biomes: bool,
    #[serde(default)]
    woodland: bool,
}

impl Default for Layers {
    fn default() -> Self {
        Self {
            contours: true,
            roads: true,
            biomes: false,
            woodland: false,
        }
    }
}

#[derive(Default, Serialize, Deserialize)]
struct Settings {
    layout: Layout,
    layers: Layers,
}

#[derive(Clone, Copy)]
enum FileAction {
    Open,
    Save,
    Export,
    ExportWorld,
    Import,
}

#[derive(Clone, Copy)]
enum LeaveTerrain {
    New,
    Open,
    Import,
    Close,
}

enum WorldResult {
    Exported,
    ExportedWorld,
    Imported(Terrain),
    ImportedWorld(Result<Vec<Terrain>, String>),
}

struct NewTerrain {
    width: u32,
    depth: u32,
    height: i16,
    hilly: bool,
    hills: HillSettings,
    water: bool,
    water_level: i16,
}

impl Default for NewTerrain {
    fn default() -> Self {
        Self {
            width: 512,
            depth: 512,
            height: 64,
            hilly: false,
            hills: HillSettings::default(),
            water: false,
            water_level: 63,
        }
    }
}

impl NewTerrain {
    fn build(&self) -> Option<Terrain> {
        let ground = |x, z| {
            let offset = if self.hilly {
                self.hills.offset(x, z)
            } else {
                0.0
            };
            (f32::from(self.height) + offset).clamp(MIN_HEIGHT, MAX_HEIGHT)
        };
        if self.water && (self.hilly || self.water_level > self.height) {
            Terrain::from_fn_with_water(self.width, self.depth, self.water_level, ground)
        } else {
            Terrain::from_fn(self.width, self.depth, ground)
        }
    }
}

struct ResizeTerrain {
    width: u32,
    depth: u32,
    x: i32,
    z: i32,
    fill: i16,
}

struct ScaleTerrain {
    width: u32,
    depth: u32,
    percent: u16,
    pivot: i16,
    error: Option<&'static str>,
}

struct HeightShift {
    blocks: i16,
    move_water: bool,
    out_of_range: bool,
}

#[derive(Default)]
struct MergeTerrain {
    fields: MergeFields,
    path: String,
    x: i32,
    z: i32,
    error: Option<String>,
}

struct BrushAreaPreview {
    rectangle: bool,
    region: Bounds,
    count: Option<u32>,
}

struct Desktop {
    settings: Settings,
    map: Map,
    drawer: Option<egui::Rect>,
    brush: BrushSettings,
    file_action: Option<FileAction>,
    new_terrain: Option<NewTerrain>,
    resize_terrain: Option<ResizeTerrain>,
    scale_terrain: Option<ScaleTerrain>,
    merge_terrain: Option<MergeTerrain>,
    global_brush_preview: Option<BrushAreaPreview>,
    height_shift: Option<HeightShift>,
    file_path: String,
    file_error: Option<String>,
    replace_project: Option<PathBuf>,
    leave_terrain: Option<LeaveTerrain>,
    close_confirmed: bool,
    world_job: Option<Receiver<Result<WorldResult, String>>>,
    world_status: Option<String>,
    import_area: ChunkArea,
    world_dimension: WorldDimension,
    export_world_dimension: WorldDimension,
    export_all_dimensions: bool,
    world_crop: bool,
    import_all_dimensions: bool,
    world_area: WorldTileArea,
    importing: bool,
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
            brush: BrushSettings::default(),
            file_action: None,
            new_terrain: None,
            resize_terrain: None,
            scale_terrain: None,
            merge_terrain: None,
            global_brush_preview: None,
            height_shift: None,
            file_path: String::new(),
            file_error: None,
            replace_project: None,
            leave_terrain: None,
            close_confirmed: false,
            world_job: None,
            world_status: None,
            import_area: ChunkArea {
                x: 0,
                z: 0,
                width: 1,
                depth: 1,
            },
            world_dimension: WorldDimension::default(),
            export_world_dimension: WorldDimension::default(),
            export_all_dimensions: false,
            world_crop: false,
            import_all_dimensions: false,
            world_area: WorldTileArea {
                x: 0,
                z: 0,
                width: 1,
                depth: 1,
            },
            importing: false,
        }
    }

    fn set_palette(&mut self, mode: PaletteMode) {
        self.drawer = None;
        self.settings.layout.set_palette(mode);
    }

    fn save_as(&mut self) {
        self.file_action = Some(FileAction::Save);
        self.file_error = None;
        self.file_path.clear();
    }

    fn save_current(&mut self) {
        if let Some(path) = self.map.project_path().map(Path::to_owned) {
            self.world_status = Some(match self.map.replace_project(&path) {
                Ok(()) => format!("Saved {}.", path.display()),
                Err(error) => format!("Could not save {}. {error}", path.display()),
            });
        } else {
            self.save_as();
        }
    }

    fn handle_edit_shortcuts(&mut self, ctx: &egui::Context) {
        if self.replacing_terrain() || self.file_action.is_some() || self.replace_project.is_some()
        {
            return;
        }
        if ctx.input_mut(|input| input.consume_key(egui::Modifiers::COMMAND, egui::Key::S)) {
            self.save_current();
            return;
        }
        if ctx.wants_keyboard_input() {
            return;
        }
        if ctx.input_mut(|input| {
            input.consume_shortcut(&REDO_SHORTCUT) || input.consume_shortcut(&REDO_ALTERNATE)
        }) {
            self.map.redo();
        } else if ctx.input_mut(|input| input.consume_shortcut(&UNDO_SHORTCUT)) {
            self.map.undo();
        }
    }

    fn replacing_terrain(&self) -> bool {
        self.importing
            || matches!(
                self.file_action,
                Some(FileAction::Open | FileAction::Import)
            )
            || self.new_terrain.is_some()
            || self.resize_terrain.is_some()
            || self.scale_terrain.is_some()
            || self.merge_terrain.is_some()
            || self.global_brush_preview.is_some()
            || self.height_shift.is_some()
            || self.leave_terrain.is_some()
    }

    fn request_leave_terrain(&mut self, action: LeaveTerrain, ctx: &egui::Context) {
        if self.map.has_unsaved_changes() {
            self.leave_terrain = Some(action);
        } else {
            self.leave_terrain(action, ctx);
        }
    }

    fn leave_terrain(&mut self, action: LeaveTerrain, ctx: &egui::Context) {
        match action {
            LeaveTerrain::New => {
                self.file_action = None;
                self.new_terrain = Some(NewTerrain::default());
            }
            LeaveTerrain::Open | LeaveTerrain::Import => {
                self.file_action = Some(match action {
                    LeaveTerrain::Open => FileAction::Open,
                    _ => FileAction::Import,
                });
                self.file_error = None;
                self.file_path.clear();
                self.world_dimension = WorldDimension::default();
                self.world_crop = false;
                self.import_all_dimensions = false;
            }
            LeaveTerrain::Close => {
                self.close_confirmed = true;
                ctx.send_viewport_cmd(egui::ViewportCommand::Close);
            }
        }
    }

    fn unsaved_changes_dialog(&mut self, ctx: &egui::Context) {
        let Some(action) = self.leave_terrain else {
            return;
        };
        let response = egui::Modal::new(egui::Id::new("unsaved-terrain")).show(ctx, |ui| {
            ui.heading("Unsaved terrain changes");
            ui.label("Cancel to return to the terrain and save your work.");
            ui.horizontal(|ui| {
                let discard = ui.button("Discard changes").clicked();
                if ui.button("Cancel").clicked() {
                    ui.close();
                }
                discard
            })
            .inner
        });
        if response.inner {
            self.leave_terrain = None;
            self.leave_terrain(action, ctx);
        } else if response.should_close() {
            self.leave_terrain = None;
        }
    }

    fn terrain_toolbar(&mut self, ui: &mut egui::Ui) {
        ui.horizontal_wrapped(|ui| {
            if ui.button("New…").clicked() {
                self.request_leave_terrain(LeaveTerrain::New, ui.ctx());
            }
            if ui.button("Open…").clicked() {
                self.request_leave_terrain(LeaveTerrain::Open, ui.ctx());
            }
            let save_label = if self.map.project_path().is_some() {
                "Save"
            } else {
                "Save…"
            };
            if ui.button(save_label).clicked() {
                self.save_current();
            }
            if self.map.project_path().is_some() && ui.button("Save As…").clicked() {
                self.save_as();
            }
            if ui
                .add_enabled(
                    self.world_job.is_none(),
                    egui::Button::new("Export Minecraft…"),
                )
                .clicked()
            {
                self.file_action = Some(FileAction::Export);
                self.file_error = None;
                self.file_path.clear();
            }
            if ui
                .add_enabled(
                    self.world_job.is_none(),
                    egui::Button::new("Import Minecraft…"),
                )
                .clicked()
            {
                self.request_leave_terrain(LeaveTerrain::Import, ui.ctx());
            }
            if ui
                .add_enabled(
                    self.world_job.is_none(),
                    egui::Button::new("Export .world…"),
                )
                .clicked()
            {
                self.file_action = Some(FileAction::ExportWorld);
                self.export_world_dimension = self.map.dimension();
                self.export_all_dimensions = self.map.has_multiple_dimensions();
                self.file_error = None;
                self.file_path.clear();
            }
            if ui.button("Merge terrain…").clicked() {
                self.file_action = None;
                self.merge_terrain = Some(MergeTerrain::default());
            }
            ui.menu_button("Transform", |ui| {
                for (rotation, label) in [
                    (Rotation::Clockwise, "Rotate 90° clockwise"),
                    (Rotation::Counterclockwise, "Rotate 90° counterclockwise"),
                    (Rotation::HalfTurn, "Rotate 180°"),
                ] {
                    if ui.button(label).clicked() {
                        if self.map.rotate(rotation) {
                            self.world_status = Some("Terrain rotated.".to_owned());
                        }
                        ui.close();
                    }
                }
                ui.separator();
                for (axis, label) in [
                    (MirrorAxis::X, "Flip east–west"),
                    (MirrorAxis::Z, "Flip north–south"),
                ] {
                    if ui.button(label).clicked() {
                        if self.map.mirror(axis) {
                            self.world_status = Some("Terrain mirrored.".to_owned());
                        }
                        ui.close();
                    }
                }
            });
            if ui.button("Scale terrain…").clicked() {
                let (width, depth) = self.map.dimensions();
                self.file_action = None;
                self.scale_terrain = Some(ScaleTerrain {
                    width,
                    depth,
                    percent: 100,
                    pivot: 64,
                    error: None,
                });
            }
            if ui.button("Resize…").clicked() {
                let (width, depth) = self.map.dimensions();
                self.file_action = None;
                self.resize_terrain = Some(ResizeTerrain {
                    width,
                    depth,
                    x: 0,
                    z: 0,
                    fill: 64,
                });
            }
            if ui.button("Shift height…").clicked() {
                self.file_action = None;
                self.height_shift = Some(HeightShift {
                    blocks: 0,
                    move_water: true,
                    out_of_range: false,
                });
            }
            ui.separator();
            for (tool, label) in [
                (Tool::Pan, "Pan"),
                (Tool::Raise, "Raise"),
                (Tool::Lower, "Lower"),
                (Tool::Smooth, "Smooth"),
                (Tool::Flatten, "Flatten"),
                (Tool::Paint, "Paint"),
                (Tool::Water, "Water"),
                (Tool::Drain, "Drain"),
                (Tool::Biome, "Biome"),
                (Tool::Woodland, "Woodland"),
                (Tool::AddSelection, "Add to selection"),
                (Tool::RemoveSelection, "Remove from selection"),
                (Tool::CopySelection, "Copy Selection"),
            ] {
                if ui
                    .selectable_label(self.brush.tool == tool, label)
                    .clicked()
                {
                    self.map.finish_stroke();
                    self.brush.tool = tool;
                    if tool == Tool::Biome {
                        self.settings.layers.biomes = true;
                    }
                    if tool == Tool::Woodland {
                        self.settings.layers.woodland = true;
                    }
                }
            }
            ui.separator();
            if ui
                .add_enabled(self.map.can_undo(), egui::Button::new("Undo"))
                .on_hover_text(ui.ctx().format_shortcut(&UNDO_SHORTCUT))
                .clicked()
            {
                self.map.undo();
            }
            if ui
                .add_enabled(self.map.can_redo(), egui::Button::new("Redo"))
                .on_hover_text(ui.ctx().format_shortcut(&REDO_SHORTCUT))
                .clicked()
            {
                self.map.redo();
            }
        });
        if self.brush.tool == Tool::CopySelection {
            ui.horizontal_wrapped(|ui| {
                ui.label("Click on the map to place the selection.");
                let fields = &mut self.brush.copy_fields;
                ui.checkbox(&mut fields.height, "Height");
                ui.checkbox(&mut fields.material, "Materials");
                ui.checkbox(&mut fields.water, "Water");
                ui.checkbox(&mut fields.biome, "Biomes");
                ui.checkbox(&mut fields.woodland, "Woodland");
                ui.checkbox(&mut self.brush.blend_selection, "Blend edges");
                ui.add_enabled_ui(fields.woodland, |ui| {
                    ui.checkbox(
                        &mut self.brush.replace_woodland,
                        "Replace existing woodland",
                    );
                });
            });
            return;
        }
        if self.brush.tool == Tool::Pan {
            return;
        }
        ui.horizontal_wrapped(|ui| {
            ui.add(
                egui::DragValue::new(&mut self.brush.radius)
                    .range(1..=128)
                    .prefix("Radius "),
            );
            if ui.button("Apply to map…").clicked() {
                self.file_action = None;
                let (width, depth) = self.map.dimensions();
                self.global_brush_preview = Some(BrushAreaPreview {
                    rectangle: false,
                    region: Bounds {
                        min_x: 0,
                        min_z: 0,
                        max_x: width - 1,
                        max_z: depth - 1,
                    },
                    count: Some(self.map.preview_brush_area(self.brush, None)),
                });
            }
            let filter = &mut self.brush.filter;
            let filtered = filter.is_active();
            ui.menu_button(
                if filtered {
                    "Filters (active)"
                } else {
                    "Filters"
                },
                |ui| {
                    let mut use_altitude = filter.altitude.is_some();
                    if ui.checkbox(&mut use_altitude, "Limit altitude").changed() {
                        filter.altitude =
                            use_altitude.then_some((MIN_HEIGHT as i16, MAX_HEIGHT as i16));
                    }
                    if let Some((min, max)) = &mut filter.altitude {
                        ui.horizontal(|ui| {
                            ui.add(egui::DragValue::new(min).range(MIN_HEIGHT as i16..=*max));
                            ui.label("to");
                            ui.add(egui::DragValue::new(max).range(*min..=MAX_HEIGHT as i16));
                            ui.label("Y");
                        });
                    }
                    let mut use_slope = filter.slope.is_some();
                    if ui.checkbox(&mut use_slope, "Limit slope").changed() {
                        filter.slope = use_slope.then_some((0, 90));
                    }
                    if let Some((min, max)) = &mut filter.slope {
                        ui.horizontal(|ui| {
                            ui.add(egui::DragValue::new(min).range(0..=*max).suffix("°"));
                            ui.label("to");
                            ui.add(egui::DragValue::new(max).range(*min..=90).suffix("°"));
                        });
                    }
                    ui.separator();
                    ui.radio_value(
                        &mut filter.selection,
                        SelectionFilter::Any,
                        "Ignore selection",
                    );
                    ui.radio_value(
                        &mut filter.selection,
                        SelectionFilter::Inside,
                        "In selection",
                    );
                    ui.radio_value(
                        &mut filter.selection,
                        SelectionFilter::Outside,
                        "Outside selection",
                    );
                    ui.separator();
                    ui.radio_value(&mut filter.water, WaterFilter::Any, "Any water coverage");
                    ui.radio_value(&mut filter.water, WaterFilter::Dry, "Dry ground only");
                    ui.radio_value(&mut filter.water, WaterFilter::Submerged, "Underwater only");
                    ui.separator();
                    let material = filter
                        .material
                        .map_or_else(|| "Any".to_owned(), |material| format!("{material:?}"));
                    egui::CollapsingHeader::new(format!("Material: {material}"))
                        .id_salt("filter-material")
                        .show(ui, |ui| {
                            ui.selectable_value(&mut filter.material, None, "Any");
                            for material in Material::ALL {
                                ui.selectable_value(
                                    &mut filter.material,
                                    Some(material),
                                    format!("{material:?}"),
                                );
                            }
                        });
                    let biome = filter.biome.map_or("Any", Biome::label);
                    egui::CollapsingHeader::new(format!("Biome: {biome}"))
                        .id_salt("filter-biome")
                        .show(ui, |ui| {
                            ui.selectable_value(&mut filter.biome, None, "Any");
                            for biome in Biome::ALL {
                                ui.selectable_value(&mut filter.biome, Some(biome), biome.label());
                            }
                        });
                    let mut use_woodland = filter.woodland.is_some();
                    if ui
                        .checkbox(&mut use_woodland, "Limit woodland density")
                        .changed()
                    {
                        filter.woodland = use_woodland.then_some((0, 100));
                    }
                    if let Some((min, max)) = &mut filter.woodland {
                        ui.horizontal(|ui| {
                            ui.add(egui::DragValue::new(min).range(0..=*max).suffix("%"));
                            ui.label("to");
                            ui.add(egui::DragValue::new(max).range(*min..=100).suffix("%"));
                        });
                    }
                },
            );
            let shapes = [
                (BrushShape::Circle, "Circle"),
                (BrushShape::Square, "Square"),
                (BrushShape::Diamond, "Diamond"),
            ];
            let shape_label = match self.brush.tip.shape {
                BrushShape::Circle => "Circle",
                BrushShape::Square => "Square",
                BrushShape::Diamond => "Diamond",
            };
            egui::ComboBox::from_id_salt("brush-shape")
                .selected_text(shape_label)
                .show_ui(ui, |ui| {
                    for (shape, label) in shapes {
                        ui.selectable_value(&mut self.brush.tip.shape, shape, label);
                    }
                });
            if matches!(
                self.brush.tool,
                Tool::Raise | Tool::Lower | Tool::Smooth | Tool::Flatten
            ) {
                let falloff_label = match self.brush.tip.falloff {
                    BrushFalloff::Linear => "Linear edge",
                    BrushFalloff::Smooth => "Smooth edge",
                    BrushFalloff::Hard => "Hard edge",
                };
                egui::ComboBox::from_id_salt("brush-falloff")
                    .selected_text(falloff_label)
                    .show_ui(ui, |ui| {
                        for (falloff, label) in [
                            (BrushFalloff::Linear, "Linear edge"),
                            (BrushFalloff::Smooth, "Smooth edge"),
                            (BrushFalloff::Hard, "Hard edge"),
                        ] {
                            ui.selectable_value(&mut self.brush.tip.falloff, falloff, label);
                        }
                    });
            }
            match self.brush.tool {
                Tool::Raise | Tool::Lower => {
                    ui.add(
                        egui::DragValue::new(&mut self.brush.strength)
                            .range(0.5..=64.0)
                            .prefix("Strength "),
                    );
                }
                Tool::Smooth | Tool::Flatten => {
                    ui.add(
                        egui::DragValue::new(&mut self.brush.blend)
                            .range(1..=100)
                            .suffix("%"),
                    );
                    if self.brush.tool == Tool::Flatten {
                        ui.add(
                            egui::DragValue::new(&mut self.brush.target)
                                .range(MIN_HEIGHT..=MAX_HEIGHT)
                                .prefix("Y "),
                        );
                    }
                }
                Tool::Paint => {
                    egui::ComboBox::from_id_salt("paint-material")
                        .selected_text(format!("{:?}", self.brush.material))
                        .show_ui(ui, |ui| {
                            for material in Material::ALL {
                                ui.selectable_value(
                                    &mut self.brush.material,
                                    material,
                                    format!("{material:?}"),
                                );
                            }
                        });
                }
                Tool::Water => {
                    ui.add(
                        egui::DragValue::new(&mut self.brush.water_level)
                            .range(MIN_HEIGHT as i16..=MAX_HEIGHT as i16)
                            .prefix("Water Y "),
                    );
                }
                Tool::Biome => {
                    egui::ComboBox::from_id_salt("paint-biome")
                        .selected_text(self.brush.biome.label())
                        .show_ui(ui, |ui| {
                            for biome in Biome::ALL {
                                let label = if biome == Biome::Automatic {
                                    RichText::new(biome.label())
                                } else {
                                    RichText::new(biome.label()).color(map::biome_colour(biome))
                                };
                                ui.selectable_value(&mut self.brush.biome, biome, label);
                            }
                        });
                }
                Tool::Woodland => {
                    ui.add(
                        egui::DragValue::new(&mut self.brush.woodland)
                            .range(0..=100)
                            .prefix("Density ")
                            .suffix("%"),
                    )
                    .on_hover_text("Use 0% to clear woodland");
                }
                Tool::Pan
                | Tool::Drain
                | Tool::AddSelection
                | Tool::RemoveSelection
                | Tool::CopySelection => {}
            }
        });
    }

    fn start_world_job(
        &mut self,
        ctx: &egui::Context,
        importing: bool,
        status: &'static str,
        work: impl FnOnce() -> Result<WorldResult, String> + Send + 'static,
    ) {
        let (sender, receiver) = mpsc::channel();
        let context = ctx.clone();
        let job = std::thread::Builder::new()
            .name("terrain-io".to_owned())
            .spawn(move || {
                let _ = sender.send(work());
                context.request_repaint();
            });
        match job {
            Ok(_) => {
                self.importing = importing;
                self.world_job = Some(receiver);
                self.world_status = Some(status.to_owned());
                self.file_action = None;
            }
            Err(error) => self.file_error = Some(error.to_string()),
        }
    }

    fn poll_world_job(&mut self) {
        let Some(job) = &self.world_job else { return };
        let status = match job.try_recv() {
            Ok(Ok(WorldResult::Exported)) => "Minecraft world exported.".to_owned(),
            Ok(Ok(WorldResult::ExportedWorld)) => "WorldPainter .world exported.".to_owned(),
            Ok(Ok(WorldResult::Imported(terrain))) => {
                let status = format!(
                    "Imported Minecraft terrain ({} × {} blocks).",
                    terrain.width(),
                    terrain.depth()
                );
                self.map.replace_terrain(terrain);
                status
            }
            Ok(Ok(WorldResult::ImportedWorld(Ok(mut terrains)))) => {
                let active = terrains.remove(0);
                let status = if terrains.is_empty() {
                    format!(
                        "Imported WorldPainter {} surface ({} × {} blocks). Save as .wpt.",
                        dimension_label(active.dimension),
                        active.width(),
                        active.depth()
                    )
                } else {
                    format!(
                        "Imported {} WorldPainter dimensions. Save as .wpt.",
                        1 + terrains.len()
                    )
                };
                self.map.replace_dimensions(active, terrains);
                status
            }
            Ok(Ok(WorldResult::ImportedWorld(Err(error)))) => {
                self.file_error = Some(error);
                self.file_action = Some(FileAction::Open);
                "WorldPainter import failed.".to_owned()
            }
            Ok(Err(error)) => format!("Terrain operation failed. {error}"),
            Err(TryRecvError::Disconnected) => "Terrain operation stopped unexpectedly.".to_owned(),
            Err(TryRecvError::Empty) => return,
        };
        self.world_status = Some(status);
        self.world_job = None;
        self.importing = false;
    }

    fn scale_terrain_dialog(&mut self, ctx: &egui::Context) {
        let Some(options) = &mut self.scale_terrain else {
            return;
        };
        let response = egui::Modal::new(egui::Id::new("scale-terrain")).show(ctx, |ui| {
            ui.heading("Scale terrain");
            egui::Grid::new("scale-terrain-fields").show(ui, |ui| {
                for (label, value) in [
                    ("Width (blocks)", &mut options.width),
                    ("Depth (blocks)", &mut options.depth),
                ] {
                    ui.label(label);
                    ui.add(egui::DragValue::new(value).range(1..=MAX_SIDE));
                    ui.end_row();
                }
                ui.label("Relief scale");
                ui.add(
                    egui::DragValue::new(&mut options.percent)
                        .range(0..=400)
                        .suffix("%"),
                );
                ui.end_row();
                ui.label("Reference altitude Y");
                ui.add(
                    egui::DragValue::new(&mut options.pivot)
                        .range(MIN_HEIGHT as i16..=MAX_HEIGHT as i16),
                );
                ui.end_row();
            });
            ui.label(
                "Relief scales around the reference altitude. Water levels stay fixed vertically.",
            );
            if let Some(error) = options.error {
                ui.colored_label(ui.visuals().error_fg_color, error);
            }
            ui.horizontal(|ui| {
                let apply = ui.button("Apply scale").clicked();
                if ui.button("Cancel").clicked() {
                    ui.close();
                }
                apply
            })
            .inner
        });
        if response.inner {
            match self.map.scale(
                (options.width, options.depth),
                options.percent,
                options.pivot,
            ) {
                Ok(changed) => {
                    self.world_status = Some(
                        if changed {
                            "Terrain scaled."
                        } else {
                            "Terrain already matches these settings."
                        }
                        .to_owned(),
                    );
                    self.scale_terrain = None;
                }
                Err(error) => options.error = Some(error),
            }
        } else if response.response.should_close()
            || (response.is_top_modal
                && ctx
                    .input_mut(|input| input.consume_key(egui::Modifiers::NONE, egui::Key::Escape)))
        {
            self.scale_terrain = None;
        }
    }

    fn height_shift_dialog(&mut self, ctx: &egui::Context) {
        let Some(options) = &mut self.height_shift else {
            return;
        };
        let response = egui::Modal::new(egui::Id::new("height-shift")).show(ctx, |ui| {
            ui.heading("Shift terrain height");
            let span = (MAX_HEIGHT - MIN_HEIGHT) as i16;
            ui.horizontal(|ui| {
                ui.label("Vertical offset (blocks)");
                if ui
                    .add(egui::DragValue::new(&mut options.blocks).range(-span..=span))
                    .changed()
                {
                    options.out_of_range = false;
                }
            });
            if ui
                .checkbox(&mut options.move_water, "Move water levels with the ground")
                .changed()
            {
                options.out_of_range = false;
            }
            if options.out_of_range {
                ui.colored_label(
                    ui.visuals().error_fg_color,
                    "The shift would exceed Y −64 to 320. Choose a smaller offset.",
                );
            }
            ui.horizontal(|ui| {
                let apply = ui
                    .add_enabled(options.blocks != 0, egui::Button::new("Apply shift"))
                    .clicked();
                if ui.button("Cancel").clicked() {
                    ui.close();
                }
                apply
            })
            .inner
        });
        if response.inner {
            if self.map.shift_height(options.blocks, options.move_water) {
                self.world_status =
                    Some(format!("Shifted terrain by {:+} blocks.", options.blocks));
                self.height_shift = None;
            } else {
                options.out_of_range = true;
            }
        } else if response.should_close() {
            self.height_shift = None;
        }
    }

    fn global_brush_dialog(&mut self, ctx: &egui::Context) {
        let Some(preview) = &mut self.global_brush_preview else {
            return;
        };
        let (width, depth) = self.map.dimensions();
        let response = egui::Modal::new(egui::Id::new("apply-global-brush")).show(ctx, |ui| {
            ui.heading("Apply tool to map");
            if ui
                .checkbox(&mut preview.rectangle, "Limit to a rectangle")
                .changed()
            {
                preview.count = None;
            }
            if preview.rectangle {
                let area = &mut preview.region;
                egui::Grid::new("regional-brush-fields").show(ui, |ui| {
                    let mut changed = false;
                    ui.label("X from");
                    changed |= ui
                        .add(egui::DragValue::new(&mut area.min_x).range(0..=area.max_x))
                        .changed();
                    ui.label("to");
                    changed |= ui
                        .add(egui::DragValue::new(&mut area.max_x).range(area.min_x..=width - 1))
                        .changed();
                    ui.end_row();
                    ui.label("Z from");
                    changed |= ui
                        .add(egui::DragValue::new(&mut area.min_z).range(0..=area.max_z))
                        .changed();
                    ui.label("to");
                    changed |= ui
                        .add(egui::DragValue::new(&mut area.max_z).range(area.min_z..=depth - 1))
                        .changed();
                    ui.end_row();
                    if changed {
                        preview.count = None;
                    }
                });
            }
            let region = preview.rectangle.then_some(preview.region);
            if preview.count.is_none() && ui.button("Preview changes").clicked() {
                preview.count = Some(self.map.preview_brush_area(self.brush, region));
            }
            if let Some(columns) = preview.count {
                ui.label(format!("{columns} columns will change."));
            }
            ui.label(
                "The current filters and strength apply at full coverage. Undo restores one pass.",
            );
            ui.horizontal(|ui| {
                let apply = ui
                    .add_enabled(
                        preview.count.is_some_and(|count| count != 0),
                        egui::Button::new("Apply"),
                    )
                    .clicked();
                if ui.button("Cancel").clicked() {
                    ui.close();
                }
                apply
            })
            .inner
        });
        if response.inner {
            let region = preview.rectangle.then_some(preview.region);
            let changed = self.map.apply_brush_area(self.brush, region);
            self.world_status = Some(format!("Changed {changed} columns."));
            self.global_brush_preview = None;
        } else if response.response.should_close()
            || (response.is_top_modal
                && ctx
                    .input_mut(|input| input.consume_key(egui::Modifiers::NONE, egui::Key::Escape)))
        {
            self.global_brush_preview = None;
        }
    }

    fn merge_terrain_dialog(&mut self, ctx: &egui::Context) {
        let Some(options) = &mut self.merge_terrain else {
            return;
        };
        let response = egui::Modal::new(egui::Id::new("merge-terrain")).show(ctx, |ui| {
            ui.heading("Merge terrain");
            ui.label(format!(
                "Source project must contain {}.",
                dimension_label(self.map.dimension())
            ));
            ui.add(
                egui::TextEdit::singleline(&mut options.path)
                    .hint_text("Source .wpt path")
                    .desired_width(325.0),
            );
            ui.horizontal(|ui| {
                ui.label("Offset X");
                ui.add(egui::DragValue::new(&mut options.x));
                ui.label("Offset Z");
                ui.add(egui::DragValue::new(&mut options.z));
            });
            ui.horizontal_wrapped(|ui| {
                ui.checkbox(&mut options.fields.height, "Height");
                ui.checkbox(&mut options.fields.material, "Materials");
                ui.checkbox(&mut options.fields.water, "Water");
                ui.checkbox(&mut options.fields.biome, "Biomes");
                ui.checkbox(&mut options.fields.woodland, "Woodland");
            });
            ui.label("Undo restores the merged fields in one step.");
            if let Some(error) = &options.error {
                ui.colored_label(ui.visuals().error_fg_color, error);
            }
            ui.horizontal(|ui| {
                let apply = ui
                    .add_enabled(
                        !options.path.trim().is_empty() && options.fields.any(),
                        egui::Button::new("Apply merge"),
                    )
                    .clicked();
                if ui.button("Cancel").clicked() {
                    ui.close();
                }
                apply
            })
            .inner
        });
        if response.inner {
            match self.map.merge_project(
                Path::new(options.path.trim()),
                (options.x, options.z),
                options.fields,
            ) {
                Ok(Some(_)) => {
                    self.world_status = Some("Terrain merged.".to_owned());
                    self.merge_terrain = None;
                }
                Ok(None) => {
                    options.error =
                        Some("No overlapping columns changed. Check the offset.".to_owned())
                }
                Err(error) => options.error = Some(error),
            }
        } else if response.should_close() {
            self.merge_terrain = None;
        }
    }

    fn resize_terrain_dialog(&mut self, ctx: &egui::Context) {
        let Some(options) = &mut self.resize_terrain else {
            return;
        };
        let (old_width, old_depth) = self.map.dimensions();
        let response = egui::Modal::new(egui::Id::new("resize-terrain")).show(ctx, |ui| {
            ui.heading("Resize terrain");
            ui.label("The origin is the old map position that becomes (0, 0).");
            egui::Grid::new("resize-terrain-options").show(ui, |ui| {
                for (label, value) in [
                    ("Width (blocks)", &mut options.width),
                    ("Depth (blocks)", &mut options.depth),
                ] {
                    ui.label(label);
                    ui.add(egui::DragValue::new(value).range(1..=MAX_SIDE));
                    ui.end_row();
                }
                for (label, value, size, old_size) in [
                    ("Origin X", &mut options.x, options.width, old_width),
                    ("Origin Z", &mut options.z, options.depth, old_depth),
                ] {
                    ui.label(label);
                    ui.add(
                        egui::DragValue::new(value).range(1 - size as i32..=old_size as i32 - 1),
                    );
                    ui.end_row();
                }
                ui.label("New ground Y");
                ui.add(
                    egui::DragValue::new(&mut options.fill)
                        .range(MIN_HEIGHT as i16..=MAX_HEIGHT as i16),
                );
                ui.end_row();
            });
            let overlap = |origin: i32, size: u32, old_size: u32| {
                ((origin + size as i32).min(old_size as i32) - origin.max(0)).max(0) as u32
            };
            let kept = overlap(options.x, options.width, old_width)
                * overlap(options.z, options.depth, old_depth);
            let removed = old_width * old_depth - kept;
            let added = options.width * options.depth - kept;
            ui.label(format!("{removed} columns removed, {added} added."));
            ui.label("Undo restores the terrain before resizing.");
            ui.horizontal(|ui| {
                let apply = ui
                    .add_enabled(
                        kept > 0 && (removed > 0 || added > 0),
                        egui::Button::new("Resize terrain"),
                    )
                    .clicked();
                if ui.button("Cancel").clicked() {
                    ui.close();
                }
                apply
            })
            .inner
        });
        if response.inner {
            self.map.resize(
                (options.width, options.depth),
                (options.x, options.z),
                f32::from(options.fill),
            );
            self.world_status = None;
            self.resize_terrain = None;
        } else if response.should_close() {
            self.resize_terrain = None;
        }
    }

    fn new_terrain_dialog(&mut self, ctx: &egui::Context) {
        let Some(options) = &mut self.new_terrain else {
            return;
        };
        let response = egui::Modal::new(egui::Id::new("new-terrain")).show(ctx, |ui| {
            ui.heading("New terrain");
            egui::Grid::new("new-terrain-options").show(ui, |ui| {
                for (label, value) in [
                    ("Width (blocks)", &mut options.width),
                    ("Depth (blocks)", &mut options.depth),
                ] {
                    ui.label(label);
                    ui.add(egui::DragValue::new(value).range(1..=MAX_SIDE));
                    ui.end_row();
                }
                let levels = MIN_HEIGHT as i16..=MAX_HEIGHT as i16;
                ui.label("Relief");
                ui.horizontal(|ui| {
                    ui.selectable_value(&mut options.hilly, false, "Flat");
                    ui.selectable_value(&mut options.hilly, true, "Hills");
                });
                ui.end_row();
                if options.hilly {
                    ui.label("Seed");
                    ui.add(egui::DragValue::new(&mut options.hills.seed));
                    ui.end_row();
                    ui.label("Amplitude (blocks)");
                    ui.add(
                        egui::DragValue::new(&mut options.hills.amplitude)
                            .range(HillSettings::AMPLITUDE),
                    );
                    ui.end_row();
                    ui.label("Scale (blocks)");
                    ui.add(
                        egui::DragValue::new(&mut options.hills.scale).range(HillSettings::SCALE),
                    );
                    ui.end_row();
                }
                ui.label("Ground Y");
                ui.add(egui::DragValue::new(&mut options.height).range(levels.clone()));
                ui.end_row();
                ui.checkbox(&mut options.water, "Water Y");
                ui.add_enabled(
                    options.water,
                    egui::DragValue::new(&mut options.water_level).range(levels),
                );
                ui.end_row();
            });
            ui.label("Creating terrain replaces the current terrain and its edit history.");
            ui.horizontal(|ui| {
                let create = ui.button("Create terrain").clicked();
                if ui.button("Cancel").clicked() {
                    ui.close();
                }
                create
            })
            .inner
        });
        if response.inner {
            if let Some(terrain) = options.build() {
                self.world_status = Some(format!(
                    "Created terrain ({} × {} blocks).",
                    terrain.width(),
                    terrain.depth()
                ));
                self.map.replace_terrain(terrain);
                self.new_terrain = None;
            }
        } else if response.should_close() {
            self.new_terrain = None;
        }
    }

    fn file_dialog(&mut self, ctx: &egui::Context) {
        let Some(action) = self.file_action else {
            return;
        };
        let (title, label, help) = match action {
            FileAction::Open => (
                "Open terrain",
                "Replace terrain",
                "Open a .wpt, .png, or a trusted .world project. The Java bridge imports WorldPainter terrain.",
            ),
            FileAction::Save => (
                "Save terrain",
                "Save",
                "Use .wpt for heights, materials, water, biomes and woodland. PNG stores heights only.",
            ),
            FileAction::Export => (
                "Export Minecraft Java 1.20.4",
                "Export world",
                "Enter the path of a new world folder. Existing folders are preserved.",
            ),
            FileAction::ExportWorld => (
                "Export WorldPainter project",
                "Export .world",
                "Enter a new .world path. The file can be opened in WorldPainter Java.",
            ),
            FileAction::Import => (
                "Import Minecraft Java",
                "Replace terrain",
                "Select a world folder and a rectangle of generated Overworld chunks.",
            ),
        };
        let mut open = true;
        egui::Window::new(title)
            .open(&mut open)
            .collapsible(false)
            .show(ctx, |ui| {
                ui.label(help);
                ui.add(
                    egui::TextEdit::singleline(&mut self.file_path)
                        .hint_text(
                            if matches!(action, FileAction::Import | FileAction::Export) {
                                "World folder path"
                            } else {
                                "Terrain file path"
                            },
                        )
                        .desired_width(325.0),
                );
                let world_project = matches!(action, FileAction::Open)
                    && Path::new(self.file_path.trim())
                        .extension()
                        .is_some_and(|ext| ext.eq_ignore_ascii_case("world"));
                if matches!(action, FileAction::ExportWorld) {
                    if self.map.has_multiple_dimensions() {
                        ui.checkbox(
                            &mut self.export_all_dimensions,
                            "Export all project dimensions",
                        );
                    }
                    if !self.export_all_dimensions {
                        dimension_selector(
                            ui,
                            "world-export-dimension",
                            &mut self.export_world_dimension,
                        );
                    }
                }
                if world_project {
                    ui.checkbox(
                        &mut self.import_all_dimensions,
                        "Import all available dimensions",
                    );
                    if self.import_all_dimensions {
                        ui.label("Each dimension must fit in a complete tile rectangle.");
                    } else {
                        dimension_selector(ui, "world-import-dimension", &mut self.world_dimension);
                        ui.checkbox(
                            &mut self.world_crop,
                            "Import a rectangle of WorldPainter tiles",
                        );
                        if self.world_crop {
                            egui::Grid::new("world-import-area").show(ui, |ui| {
                                for (label, value) in [
                                    ("First tile X", &mut self.world_area.x),
                                    ("First tile Z", &mut self.world_area.z),
                                ] {
                                    ui.label(label);
                                    ui.add(egui::DragValue::new(value));
                                    ui.end_row();
                                }
                                for (label, value) in [
                                    ("Width (tiles)", &mut self.world_area.width),
                                    ("Depth (tiles)", &mut self.world_area.depth),
                                ] {
                                    ui.label(label);
                                    ui.add(
                                        egui::DragValue::new(value).range(1..=MAX_SIDE / TILE_SIZE),
                                    );
                                    ui.end_row();
                                }
                            });
                            ui.label(format!(
                                "{} × {} blocks. Every selected tile must exist.",
                                self.world_area.width * TILE_SIZE,
                                self.world_area.depth * TILE_SIZE
                            ));
                        }
                    }
                }
                if matches!(action, FileAction::Import) {
                    const LIMIT: u32 = 2048 / 16;
                    for (label, value) in [
                        ("First chunk X", &mut self.import_area.x),
                        ("First chunk Z", &mut self.import_area.z),
                    ] {
                        ui.horizontal(|ui| {
                            ui.label(label);
                            ui.add(egui::DragValue::new(value));
                        });
                    }
                    for (label, value) in [
                        ("Width (chunks)", &mut self.import_area.width),
                        ("Depth (chunks)", &mut self.import_area.depth),
                    ] {
                        ui.horizontal(|ui| {
                            ui.label(label);
                            ui.add(egui::DragValue::new(value).range(1..=LIMIT));
                        });
                    }
                    ui.label(format!(
                        "{} × {} blocks. Replaces current terrain and history.",
                        self.import_area.width * TILE_SIZE,
                        self.import_area.depth * TILE_SIZE
                    ));
                }
                if ui
                    .add_enabled(!self.file_path.trim().is_empty(), egui::Button::new(label))
                    .clicked()
                {
                    let path = Path::new(self.file_path.trim()).to_path_buf();
                    match action {
                        FileAction::Export => {
                            let terrain = self.map.export_snapshot();
                            self.start_world_job(
                                ctx,
                                false,
                                "Exporting Minecraft world…",
                                move || {
                                    terrain
                                        .export_minecraft(&path)
                                        .map(|()| WorldResult::Exported)
                                        .map_err(|error| error.to_string())
                                },
                            );
                        }
                        FileAction::ExportWorld => {
                            if !path
                                .extension()
                                .is_some_and(|ext| ext.eq_ignore_ascii_case("world"))
                            {
                                self.file_error = Some("Enter a path ending in .world.".to_owned());
                            } else if self.world_job.is_some() {
                                self.file_error = Some(
                                    "Wait for the current terrain operation to finish.".to_owned(),
                                );
                            } else {
                                let dimension = (!self.export_all_dimensions)
                                    .then_some(self.export_world_dimension);
                                let others = if self.export_all_dimensions {
                                    self.map.export_other_dimensions()
                                } else {
                                    Vec::new()
                                };
                                let terrain = self.map.export_snapshot();
                                self.start_world_job(
                                    ctx,
                                    false,
                                    "Exporting WorldPainter project…",
                                    move || {
                                        export_java_project(&terrain, &others, &path, dimension)
                                            .map(|()| WorldResult::ExportedWorld)
                                    },
                                );
                            }
                        }
                        FileAction::Import => {
                            let area = self.import_area;
                            self.start_world_job(
                                ctx,
                                true,
                                "Importing Minecraft terrain…",
                                move || {
                                    Terrain::import_minecraft(&path, area)
                                        .map(WorldResult::Imported)
                                        .map_err(|error| error.to_string())
                                },
                            );
                        }
                        FileAction::Open if world_project => {
                            if self.world_job.is_some() {
                                self.file_error = Some(
                                    "Wait for the current terrain operation to finish.".to_owned(),
                                );
                            } else {
                                let dimension =
                                    (!self.import_all_dimensions).then_some(self.world_dimension);
                                let area = (dimension.is_some() && self.world_crop)
                                    .then_some(self.world_area);
                                self.start_world_job(
                                    ctx,
                                    true,
                                    "Importing WorldPainter project…",
                                    move || {
                                        Ok(WorldResult::ImportedWorld(import_java_project(
                                            &path, dimension, area,
                                        )))
                                    },
                                );
                            }
                        }
                        FileAction::Open | FileAction::Save => {
                            if matches!(action, FileAction::Save)
                                && map::is_project(&path) == Ok(true)
                                && path
                                    .symlink_metadata()
                                    .is_ok_and(|metadata| metadata.is_file())
                            {
                                self.file_error = None;
                                self.replace_project = Some(path);
                                return;
                            }
                            let result = if matches!(action, FileAction::Open) {
                                self.map.open(&path)
                            } else {
                                self.map.save(&path)
                            };
                            match result {
                                Ok(()) => self.file_action = None,
                                Err(error) => self.file_error = Some(error),
                            }
                        }
                    }
                }
                if let Some(error) = &self.file_error {
                    ui.colored_label(ui.visuals().error_fg_color, error);
                }
            });
        if !open {
            self.file_action = None;
        }
    }

    fn replace_project_dialog(&mut self, ctx: &egui::Context) {
        let Some(path) = &self.replace_project else {
            return;
        };
        let response = egui::Modal::new(egui::Id::new("replace-project")).show(ctx, |ui| {
            ui.heading("Replace existing project?");
            ui.label(path.display().to_string());
            ui.horizontal(|ui| {
                let replace = ui.button("Replace project").clicked();
                if ui.button("Cancel").clicked() {
                    ui.close();
                }
                replace
            })
            .inner
        });
        if response.inner {
            match self.map.replace_project(path) {
                Ok(()) => {
                    self.file_action = None;
                    self.world_status = Some("Project saved.".to_owned());
                }
                Err(error) => self.file_error = Some(error),
            }
            self.replace_project = None;
        } else if response.should_close() {
            self.replace_project = None;
        }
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
        self.poll_world_job();
        if !self.close_confirmed
            && self.map.has_unsaved_changes()
            && ctx.input(|input| input.viewport().close_requested())
        {
            ctx.send_viewport_cmd(egui::ViewportCommand::CancelClose);
            self.request_leave_terrain(LeaveTerrain::Close, ctx);
        }
        self.handle_edit_shortcuts(ctx);
        if self.world_status.is_some() || self.map.has_unsaved_changes() {
            egui::TopBottomPanel::bottom("export-status").show(ctx, |ui| {
                ui.horizontal(|ui| {
                    if self.map.has_unsaved_changes() {
                        ui.label("Unsaved changes");
                    }
                    if let Some(status) = &self.world_status {
                        ui.label(status);
                    }
                });
            });
        }
        egui::TopBottomPanel::top("workspace-toolbar").show(ctx, |ui| {
            ui.horizontal(|ui| {
                ui.heading(RichText::new("WorldPainter").color(HIGHLIGHT));
                ui.separator();
                ui.label("Terrain");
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
            ui.add_enabled_ui(
                !self.replacing_terrain() && self.file_action.is_none(),
                |ui| {
                    ui.horizontal(|ui| {
                        ui.label("Dimension");
                        egui::ComboBox::from_id_salt("active-project-dimension")
                            .selected_text(dimension_label(self.map.dimension()))
                            .show_ui(ui, |ui| {
                                for dimension in [
                                    WorldDimension::Overworld,
                                    WorldDimension::Nether,
                                    WorldDimension::End,
                                ] {
                                    let label = if self.map.has_dimension(dimension) {
                                        dimension_label(dimension).to_owned()
                                    } else {
                                        format!("Add {}", dimension_label(dimension))
                                    };
                                    if ui
                                        .selectable_label(self.map.dimension() == dimension, label)
                                        .clicked()
                                    {
                                        self.map.select_or_add_dimension(dimension);
                                    }
                                }
                            });
                    });
                },
            );
            ui.add_enabled_ui(!self.replacing_terrain(), |ui| self.terrain_toolbar(ui));
        });
        if self.settings.layout.palette == PaletteMode::AutoHide {
            self.auto_hide_rail(ctx);
        }
        egui::CentralPanel::default().show(ctx, |ui| {
            if self.replacing_terrain() {
                ui.disable();
            }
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
                        brush: self.brush,
                    },
                );
        });
        if self.settings.layout.palette == PaletteMode::Floating {
            self.floating_palette(ctx);
        }
        self.file_dialog(ctx);
        self.replace_project_dialog(ctx);
        self.new_terrain_dialog(ctx);
        self.resize_terrain_dialog(ctx);
        self.scale_terrain_dialog(ctx);
        self.merge_terrain_dialog(ctx);
        self.global_brush_dialog(ctx);
        self.height_shift_dialog(ctx);
        self.unsaved_changes_dialog(ctx);
    }

    fn save(&mut self, storage: &mut dyn eframe::Storage) {
        eframe::set_value(storage, SETTINGS_KEY, &self.settings);
    }
}

struct Tabs<'a> {
    map: &'a mut Map,
    layers: &'a mut Layers,
    brush: BrushSettings,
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
            Tab::Map => self.map.show(
                ui,
                self.layers.contours,
                self.layers.roads,
                self.layers.biomes,
                self.layers.woodland,
                self.brush,
            ),
            Tab::Layers => show_layers(ui, self.layers),
            Tab::Legend => {
                ui.heading("Map legend");
                ui.colored_label(Color32::from_rgb(95, 159, 195), "Blue · water");
                ui.colored_label(Color32::from_rgb(129, 185, 133), "Green · low ground");
                ui.colored_label(Color32::from_rgb(203, 202, 180), "Pale · high ground");
                ui.colored_label(Color32::from_rgb(245, 204, 139), "Amber · road");
                ui.separator();
                ui.label(
                    "Use Pan to move the map and scroll to zoom. Switch tools to edit the terrain.",
                );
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
    ui.checkbox(&mut layers.biomes, "Painted biomes");
    ui.checkbox(&mut layers.woodland, "Woodland density");
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn history_shortcuts_restore_and_reapply_the_resize_outside_file_dialogs() {
        let ctx = egui::Context::default();
        let mut desktop = Desktop::new(None);
        desktop
            .map
            .replace_terrain(Terrain::from_fn(8, 8, |_, _| 64.0).unwrap());
        desktop.map.resize((6, 8), (1, 0), 64.0);
        let press = |desktop: &mut Desktop, shortcut: egui::KeyboardShortcut| {
            let input = egui::RawInput {
                events: vec![egui::Event::Key {
                    key: shortcut.logical_key,
                    physical_key: None,
                    pressed: true,
                    repeat: false,
                    modifiers: shortcut.modifiers,
                }],
                ..Default::default()
            };
            let _ = ctx.run(input, |ctx| desktop.handle_edit_shortcuts(ctx));
        };
        desktop.file_action = Some(FileAction::Save);
        press(&mut desktop, UNDO_SHORTCUT);
        assert_eq!(desktop.map.dimensions(), (6, 8));
        desktop.file_action = None;
        press(&mut desktop, UNDO_SHORTCUT);
        assert_eq!(desktop.map.dimensions(), (8, 8));
        press(&mut desktop, REDO_SHORTCUT);
        assert_eq!(desktop.map.dimensions(), (6, 8));
        press(&mut desktop, UNDO_SHORTCUT);
        press(&mut desktop, REDO_ALTERNATE);
        assert_eq!(desktop.map.dimensions(), (6, 8));
    }

    #[test]
    fn new_terrain_starts_with_selected_dimensions_height_and_water() {
        let mut options = NewTerrain {
            width: 129,
            depth: 33,
            height: 55,
            water: true,
            water_level: 63,
            ..NewTerrain::default()
        };
        let terrain = options.build().unwrap();
        assert_eq!((terrain.width(), terrain.depth()), (129, 33));
        assert!((terrain.height(128, 32).unwrap() - 55.0).abs() < 0.01);
        assert_eq!(terrain.water_level(128, 32), Some(63));
        assert!(!terrain.can_undo());

        options.water = false;
        assert_eq!(options.build().unwrap().water_level(128, 32), None);
        options.water = true;
        options.water_level = options.height;
        assert_eq!(options.build().unwrap().water_level(128, 32), None);
        options.width = MAX_SIDE + 1;
        assert!(options.build().is_none());
    }

    #[test]
    fn new_hills_fill_valleys_below_the_water_level() {
        let options = NewTerrain {
            width: 256,
            depth: 256,
            hilly: true,
            height: 64,
            water: true,
            water_level: 64,
            ..NewTerrain::default()
        };
        let terrain = options.build().unwrap();
        let same_seed = options.build().unwrap();
        let mut dry = 0;
        let mut wet = 0;
        for z in 0..options.depth {
            for x in 0..options.width {
                assert_eq!(terrain.height(x, z), same_seed.height(x, z));
                if terrain.water_level(x, z).is_some() {
                    assert!(terrain.height(x, z).unwrap() < 64.0);
                    wet += 1;
                } else {
                    dry += 1;
                }
            }
        }
        assert!(wet > 0 && dry > 0);
    }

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
