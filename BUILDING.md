# Building WorldPainter

Use Maven 3.9 and a JDK 17. Set `JAVA_HOME` to that JDK and put its
`bin` directory first on `PATH`. Check the runtime with `mvn -version`.

## Maven toolchain

Add the following JDK entry to `~/.m2/toolchains.xml`, replacing the example
path with the absolute path to your JDK. Keep any existing toolchains.

```xml
<toolchains>
  <toolchain>
    <type>jdk</type>
    <provides><version>17</version></provides>
    <configuration><jdkHome>/path/to/jdk-17</jdkHome></configuration>
  </toolchain>
</toolchains>
```

## Build and run

From the repository root, run these commands in a graphical session.

```sh
cd WorldPainter
mvn -pl WPGUI -am clean install -DskipTests
mvn -pl WPGUI dependency:tree
mvn -pl WPGUI -Dtest=DockingManagerTest test
mvn -pl WPGUI exec:exec
```

The first build needs access to Maven Central and the WorldPainter repositories.
Maven resolves [Modern Docking](https://github.com/andrewauclair/ModernDocking)
(`io.github.andrewauclair:modern-docking-single-app:1.4.10`) and its API
automatically. The Swing entry point is `org.pepsoft.worldpainter.Main`.

Panel layouts are stored as Modern Docking XML in separate configuration
fields. When only a legacy layout is present, WorldPainter starts with the
default panel arrangement and keeps the legacy data.

## Develop WorldPainter
For a few pointers, pitfalls and gotchas about developing WorldPainter, see [this page](https://www.worldpainter.net/trac/wiki/DevelopingWorldPainter).

## More details
For a more detailed description of the build process, see: https://www.worldpainter.net/doc/building.

## Standalone JAR

From the repository root, build and launch the standalone JAR with Java 17.

```sh
cd WorldPainter
mvn -pl WPGUI -am -Pstandalone clean package -DskipTests
java -jar WPGUI/target/WorldPainter.jar
```

GitHub Actions publishes the same `WorldPainter.jar` as a prerelease after
each successful push build on `master`. Run the downloaded file with
`java -jar WorldPainter.jar`.

The `feature/editable-roads` branch publishes separate `roads-*` prereleases.
For Windows x64, both channels also provide a per-user MSI with Java 17
included. Run the MSI, then open WorldPainter from the Start menu or
desktop shortcut. The roads preview installs under the name
**WorldPainter Roads**.

## Experimental Rust road calculations

The Rust migration branch can run the cubic bend-radius calculation in Rust
through JNI. The road tool, including switchback planning, uses this calculation.
Saving worlds and packaging the standalone JAR still use the standard Java build.
Java remains the default backend, including when a requested native library
cannot be loaded.

On Linux, build the optional library with a JDK 17, Cargo, Rust, and a C compiler.
Run from the repository root after building the standalone JAR.

```sh
cargo test --locked --manifest-path native/road-math/Cargo.toml
native/road-math/build-linux.sh
java -Dorg.pepsoft.worldpainter.rustRoadMath="$PWD/native/road-math/target/release/libworldpainter_road_math.so" \
  -jar WorldPainter/WPGUI/target/WorldPainter.jar
```

The parity test can require the native backend explicitly.

```sh
native_lib="$PWD/native/road-math/target/release/libworldpainter_road_math.so"
cd WorldPainter
mvn -pl WPCore -am -DskipTests=false -Dtest=RoadBendMathTest,RoadTest \
  -Dsurefire.failIfNoSpecifiedTests=false \
  -Dorg.pepsoft.worldpainter.rustRoadMath="$native_lib" \
  -Dorg.pepsoft.worldpainter.requireRustRoadMath=true test
```

## Experimental Rust desktop prototype

On the Rust migration branch, the separate desktop prototype uses egui,
eframe with wgpu, and egui_dock. Install a recent stable Rust toolchain
(verified with Rust 1.101) and a compatible graphics driver, then run from the
repository root.

```sh
cargo run --locked --manifest-path native/desktop/Cargo.toml
cargo test --locked --manifest-path native/desktop/Cargo.toml
```

Drag the demo map to pan and scroll to zoom around the pointer. The Layers
and Legend tabs can be dragged to a new dock position. Select **Floating**
to open Layers in a separate window or **Auto-hide** to reveal the palette
from the right edge on hover. **Dock palette** brings it back. The layout
and layer visibility are saved under the prototype's own application name.

The prototype starts with locally generated terrain and runs separately
from Swing.

### Edit multiple dimensions in one Rust project

Use the **Dimension** selector in the toolbar to switch terrains or add
a dimension. An added dimension starts flat at Y 64 with the current
terrain's width and depth. Every dimension keeps its own terrain and
session undo history. Saving to `.wpt` stores all dimensions and the
active one. Previously saved single-dimension projects still open.

Multi-dimension projects require this version of the Rust editor.
PNG and Minecraft exports use the active terrain. Java `.world` exports
can include all project dimensions. The
Java bridge can also import the available dimensions into a new Rust project.

### Open a WorldPainter project in Rust

Build the Java standalone JAR from this branch. With Java 17 or newer on
PATH, set the classpath when launching the Rust editor.

```sh
WORLDPAINTER_JAVA_CLASSPATH="$PWD/WorldPainter/WPGUI/target/WorldPainter.jar" \
  cargo run --locked --manifest-path native/desktop/Cargo.toml
```

Choose **Open…** and enter a trusted WorldPainter `.world` path. The Java
bridge reads the project and imports the surface of the selected dimension
(**Overworld**, **Nether**, or **End**). Enable **Import all available
dimensions** to import every supported surface into one Rust project.
Each included dimension must form a complete rectangle within the size
limit. Save edits to a new `.wpt`. The source `.world` is read-only
through this workflow.

The bridge imports elevations, water, supported terrain materials and
painted biomes. Tree layers become a single editable woodland density.
Unsupported materials and biomes become **Automatic**. Roads, custom
layers, objects, lava and ceiling dimensions are omitted. The imported
northwest corner becomes (0, 0). The selected area must be a complete
rectangle without void columns, at most 2048 × 2048 blocks.

For a larger or irregular world, enable **Import a rectangle of
WorldPainter tiles** after entering the path. Set the first tile X and Z,
then the width and depth in 128-block tiles. Up to 16 tiles fit per side.
You can correct the selection in the same dialog if the area cannot be
imported.

The command line converter accepts the same four tile values. Append
`--dimension=nether` or `--dimension=end` to select another dimension.
Use `--dimension=all` without tile coordinates to import every available
detail dimension.

```sh
java -Djava.awt.headless=true -cp WorldPainter/WPGUI/target/WorldPainter.jar \
  org.pepsoft.worldpainter.tools.ConvertWorldToWpt input.world output.wpt -2 0 4 3
```

### Convert a Rust terrain to a Java WorldPainter project

Launch the Rust editor with `WORLDPAINTER_JAVA_CLASSPATH` set as above.
Choose **Export .world…** and enter a new file path. For a multi-dimension
project, **Export all project dimensions** is selected by default. Clear
it to export just the active terrain to **Overworld**, **Nether**, or **End**.
Exports include unsaved edits. For single-terrain exports, the dimension
stored in the `.wpt` is preselected after reopening. Older `.wpt` projects default to
Overworld. Nether and End projects use `WPTILE05` and require this
version of the editor or converter.

To convert an existing `.wpt` from the command line, run the converter
from the repository root.

```sh
java -Djava.awt.headless=true -cp WorldPainter/WPGUI/target/WorldPainter.jar \
  org.pepsoft.worldpainter.tools.ConvertWptToWorld terrain.wpt terrain.world
```

Open the new `.world` in WorldPainter Java. The project targets Minecraft
Java 1.19–1.20.4 and includes terrain, water, supported materials and
painted biomes. The command line exports every dimension in a multi-dimension
`.wpt`. For a single terrain it uses the stored dimension. Append `--dimension=overworld`, `--dimension=nether`, or
`--dimension=end` to override it. If the export has no Overworld, the converter adds a single flat Overworld
tile so WorldPainter Java can open at the spawn point. Automatic terrain resolves to grass or
sand, and woodland maps to the deciduous forest layer at its nearest
supported density. Ground and water above Y 319 are capped at Y 319.
Partial edge tiles mark the area outside the terrain as void. The
converter preserves existing files at the output path.

### Rust terrain editing

The desktop now uses the separate `native/terrain-core` crate for height
storage, PNG heightmaps and brush history. This crate has no UI dependency.

- Use **New…** to create a flat or hilly terrain. Set its width and depth (1–2048
  blocks each), ground elevation, and optional water level. Water fills the
  terrain only below that level. In **Hills** mode, the seed reproduces the
  relief, amplitude bounds the elevation offset from the base, and scale
  controls the spacing of the hills. Save the generated terrain as a
  `.wpt` project.
- **Open…** with a PNG path accepts grayscale or colour PNGs up to 2048 × 2048.
  Eight-bit grayscale values map directly to heights 0–255. Sixteen-bit
  values span Y −64 to 320 and preserve all sample values on round-trip.
- Choose **Raise** or **Lower**, set radius and strength, and click or
  drag. Each stroke is one step in **Undo** (Ctrl+Z or Command+Z) and
  **Redo** (Ctrl+Shift+Z, Ctrl+Y, or Command+Shift+Z).
- Choose a **Circle**, **Square**, or **Diamond** footprint for any brush.
  The cursor shows its outline. Relief tools also offer **Linear edge**,
  **Smooth edge**, and **Hard edge** profiles. The hard edge applies full
  strength inside the footprint.
- Use **Filters** while a brush is active to limit it by altitude, slope
  in degrees, water coverage, material, biome, or woodland density. All
  active filters must match. The material and biome filters use stored
  values, including **Automatic**. Slope uses the steepest angle to an
  adjacent column. Filters are evaluated before each dab.
- With a brush active, use **Apply to map…** to see how many columns will
  change in the active dimension. Enable **Limit to a rectangle** to set
  inclusive X/Z bounds and preview just that area. Confirm to apply one
  full-coverage pass with the current filters and strength. Undo restores the pass in one step.
- Use **Add to selection** or **Remove from selection** with a brush or
  **Apply to map…**. The map highlights selected columns. **In selection**
  and **Outside selection** in **Filters** restrict other tools to the
  corresponding columns. Projects with a selection use `WPTILE06`, and
  the Java bridge converts between it and WorldPainter selection layers.
  Choose **Copy Selection** and click to place the top-left corner of the
  selected area. You can choose which supported fields to copy. Overlap
  uses the original source columns, the selection itself stays in place,
  and Undo reverts the placement in one step. **Blend edges** uses the
  Java tool's 16-block transition on existing terrain. For water blending,
  a dry column contributes its ground level.
- Use **Save…** and enter an absolute path for the first save.
  Once a `.wpt` is open or saved, **Save** (Ctrl+S or Command+S) updates that
  project. **Save As…** writes to another path and asks before replacing an
  existing project. Project updates write to a temporary file in the same
  folder before replacing the original. Saving to PNG creates a new 16-bit
  grayscale image and leaves the active project path unchanged.
- Closing the editor or replacing the terrain asks for confirmation if
  there are unsaved changes. Cancel to continue editing or save to a
  `.wpt` project. PNG exports preserve heights only and leave the
  unsaved changes indicator active.
- **Resize…** crops or extends the map. The origin fields choose which old
  coordinates become (0, 0). Overlapping columns keep their full terrain
  data. New columns start dry at the selected elevation. Undo and Redo
  can step through a resize along with brush edits, subject to the
  session's history limit. The current project path is preserved.
- **Shift height…** raises or lowers the entire terrain by a uniform
  offset. Move the water levels with it or keep them fixed. The editor
  rejects a shift that would exceed the height range. Undo restores the
  previous elevations in one step.

The Rust terrain core exposes `Terrain::merge_from` for overlaying a
source terrain at a signed block offset. It clips to the destination map,
copies complete columns and records one undo step. In the editor, choose
**Merge terrain…**, enter another `.wpt` path and set the signed X/Z offset.
The source must contain the active dimension. Choose which fields to merge:
height, materials, water, biomes and woodland. All are selected by default.
Undo restores the copied fields in one step. The **Transform** menu flips
the active terrain east–west or north–south, or rotates it by 90° or 180°.
Each transform moves all column data and is undoable in one step. A 90°
turn swaps the width and depth.
- **Scale terrain…** stretches or compresses the whole map
  to a new width and depth and can adjust relief around a reference Y.
  Heights interpolate between source columns. Other fields come from
  their nearest column, and vertical scaling keeps water levels fixed.
  The editor rejects out-of-range elevations and records one undo step.

Run the standalone terrain tests from the repository root.

```sh
cargo test --locked --manifest-path native/terrain-core/Cargo.toml
```

The terrain model stores heights and material IDs in 128 × 128 tiles.
**Smooth** averages neighbouring heights across tile boundaries.
**Flatten** moves the terrain toward the chosen Y level, with the
percentage controlling blending. **Paint** applies a material without
changing heights. Use **Automatic** to restore elevation-based colour.

Use **Open…** and **Save…** with a `.wpt` path to preserve both terrain
heights and painted materials in the Rust prototype. PNG stays a
heightmap format. Undo history is kept for the editing session.

**Water** paints a horizontal water level where the ground is lower than
the selected Y. **Drain** clears water in the brush area. Both support
undo and redo and leave the underlying terrain unchanged.
The new `.wpt` format stores water alongside heights and materials.
Older `.wpt` files open as dry terrain. PNG continues to store only heights.

**Biome** paints an editable biome overlay without changing the underlying
terrain. **Automatic** clears the painted biome for the selected area.
Toggle **Painted biomes** in the Layers palette to inspect the relief.
The `.wpt` format stores painted biomes. Earlier projects load with
automatic biomes. This editor overlay does not generate Minecraft biomes.

### Minecraft export from Rust

Choose **Export Minecraft…** and enter a new world folder inside Minecraft
Java's `saves` directory. This writes Java Edition 1.20.4 Anvil regions and
`level.dat` in the background. Existing folders are preserved.

The export includes surface materials, heights, water, and painted
biomes. Minecraft stores one biome per 4 × 4 × 4 cell, so the exporter samples
the centre of each 4 × 4 area and repeats that biome vertically. The world
opens in Creative and generates void outside the exported map. Roads,
structures, entities and Minecraft's native terrain features
are omitted.

**Woodland** paints tree density from 0% (clear) to 100%. The Layers palette
can hide the density overlay. The `.wpt` stores density, and earlier project
versions open with no woodland. Minecraft export places deterministic oaks
or spruce on dry grass and dirt. Taiga and snowy plains use spruce. The
overlay shows density rather than individual tree positions.

### Minecraft surface import

Choose **Import Minecraft…** and enter a Java 1.18–1.20.4 world folder,
the first X/Z chunk coordinates and the rectangle size in chunks. Every
selected chunk must be fully generated. The source files are read-only,
and the imported northwest corner becomes (0, 0) in the Rust editor.

The importer recovers one ground height and water level per column,
approximates surface materials, and maps supported biomes. Buildings,
caves, trees, entities and unsupported block details are not reconstructed.
Exporting the edited terrain creates a new Minecraft world.
