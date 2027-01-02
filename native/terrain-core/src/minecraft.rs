use std::fs::{self, File};
use std::io::{self, BufWriter, Seek, SeekFrom, Write};
use std::path::Path;
use std::time::{SystemTime, UNIX_EPOCH};

use flate2::{
    write::{GzEncoder, ZlibEncoder},
    Compression,
};

use crate::{Biome, Material, Terrain, MAX_HEIGHT, MIN_HEIGHT};

const DATA_VERSION: i32 = 3700; // Java Edition 1.20.4
const BOTTOM: i16 = MIN_HEIGHT as i16;
const TOP: i16 = MAX_HEIGHT as i16 - 1;
const SECTOR: usize = 4096;
const BLOCK_NAMES: &[&str] = &[
    "air",
    "bedrock",
    "stone",
    "dirt",
    "grass_block",
    "sand",
    "gravel",
    "water",
    "oak_log",
    "oak_leaves",
    "spruce_log",
    "spruce_leaves",
];
const BIOME_NAMES: &[&str] = &[
    "plains",
    "forest",
    "desert",
    "swamp",
    "taiga",
    "snowy_plains",
    "ocean",
];

impl Terrain {
    /// Copy the terrain for a background export without cloning undo history.
    pub fn export_snapshot(&self) -> Self {
        let mut snapshot = Self::from_cells(self.width, self.depth, |x, z| self.cell(x, z));
        snapshot.dimension = self.dimension;
        snapshot
    }

    /// Write a new Java Edition 1.20.4 world directory; existing paths are rejected.
    pub fn export_minecraft(&self, destination: &Path) -> io::Result<()> {
        fs::create_dir(destination)?;
        let region_dir = destination.join("region");
        fs::create_dir(&region_dir)?;
        let chunks_x = self.width().div_ceil(16);
        let chunks_z = self.depth().div_ceil(16);
        for rz in 0..chunks_z.div_ceil(32) {
            for rx in 0..chunks_x.div_ceil(32) {
                let mut file =
                    BufWriter::new(File::create(region_dir.join(format!("r.{rx}.{rz}.mca")))?);
                let mut header = [0; 2 * SECTOR];
                file.write_all(&header)?;
                let mut next_sector = 2_u32;
                for z in rz * 32..((rz + 1) * 32).min(chunks_z) {
                    for x in rx * 32..((rx + 1) * 32).min(chunks_x) {
                        let mut compressed = ZlibEncoder::new(Vec::new(), Compression::fast());
                        compressed.write_all(&chunk(self, x, z).0)?;
                        let compressed = compressed.finish()?;
                        let bytes = compressed.len() + 5;
                        let sectors = bytes.div_ceil(SECTOR);
                        let index = ((z % 32) * 32 + x % 32) as usize * 4;
                        let location = (next_sector << 8) | sectors as u32;
                        header[index..index + 4].copy_from_slice(&location.to_be_bytes());
                        header[SECTOR + index..SECTOR + index + 4]
                            .copy_from_slice(&(timestamp() as u32).to_be_bytes());
                        file.write_all(&((bytes - 4) as u32).to_be_bytes())?;
                        file.write_all(&[2])?; // zlib
                        file.write_all(&compressed)?;
                        file.write_all(&[0; SECTOR][..sectors * SECTOR - bytes])?;
                        next_sector += sectors as u32;
                    }
                }
                file.seek(SeekFrom::Start(0))?;
                file.write_all(&header)?;
                file.flush()?;
            }
        }
        let name = destination
            .file_name()
            .and_then(|name| name.to_str())
            .unwrap_or("WorldPainter");
        let staging = destination.join("level.dat.tmp");
        let mut file = GzEncoder::new(File::create(&staging)?, Compression::fast());
        file.write_all(&level(self, name).0)?;
        file.finish()?.sync_all()?;
        fs::rename(staging, destination.join("level.dat"))
    }
}

fn timestamp() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_secs()
}

#[derive(Clone, Copy)]
struct Column {
    ground: i16,
    water: i16,
    material: u8,
    biome: u8,
}

impl Column {
    fn at(terrain: &Terrain, x: u32, z: u32) -> Self {
        let Some(height) = terrain.height(x, z) else {
            return Self {
                ground: BOTTOM - 1,
                water: BOTTOM - 1,
                material: 0,
                biome: 0,
            };
        };
        let ground = (height.round() as i16).clamp(BOTTOM, TOP);
        let water = terrain
            .water_level(x, z)
            .unwrap_or(ground)
            .clamp(ground, TOP);
        let material = match terrain.material(x, z).unwrap_or_default() {
            Material::Automatic => {
                if water > ground {
                    5
                } else {
                    4
                }
            }
            Material::Grass => 4,
            Material::Stone => 2,
            Material::Dirt => 3,
            Material::Sand => 5,
            Material::Gravel => 6,
        };
        let biome = match terrain.biome(x, z).unwrap_or_default() {
            Biome::Automatic if water > ground => 6,
            Biome::Automatic | Biome::Plains => 0,
            Biome::Forest => 1,
            Biome::Desert => 2,
            Biome::Swamp => 3,
            Biome::Taiga => 4,
            Biome::SnowyPlains => 5,
            Biome::Ocean => 6,
        };
        Self {
            ground,
            water,
            material,
            biome,
        }
    }

    fn block(self, y: i16) -> u8 {
        if y > self.water {
            0
        } else if y > self.ground {
            7
        } else if y == BOTTOM {
            1
        } else if y == self.ground {
            self.material
        } else if y < self.ground - 3 || self.material == 2 {
            2
        } else if self.material == 5 || self.material == 6 {
            self.material
        } else {
            3
        }
    }
}

const TREE_SPACING: u32 = 6;
const CROWN_RADIUS: u32 = 2;

#[derive(Clone, Copy, Default)]
struct TreeColumn {
    trunk: Option<(i16, i16, u8)>,
    leaves: Option<(i16, i16, u8)>,
}

impl TreeColumn {
    fn block(self, y: i16) -> u8 {
        for (start, end, material) in [self.trunk, self.leaves].into_iter().flatten() {
            if (start..=end).contains(&y) {
                return material;
            }
        }
        0
    }

    fn top(self, terrain: i16, include_leaves: bool) -> i16 {
        let trunk = self.trunk.map_or(terrain, |(_, top, _)| top);
        let leaves = if include_leaves {
            self.leaves.map_or(terrain, |(_, top, _)| top)
        } else {
            terrain
        };
        terrain.max(trunk).max(leaves)
    }
}

fn tree_columns(terrain: &Terrain, chunk_x: u32, chunk_z: u32) -> [TreeColumn; 256] {
    let mut result = [TreeColumn::default(); 256];
    let x0 = chunk_x * 16;
    let z0 = chunk_z * 16;
    let x1 = (x0 + 16).min(terrain.width());
    let z1 = (z0 + 16).min(terrain.depth());
    for grid_z in
        z0.saturating_sub(CROWN_RADIUS + 1) / TREE_SPACING..=(z1 + CROWN_RADIUS) / TREE_SPACING
    {
        for grid_x in
            x0.saturating_sub(CROWN_RADIUS + 1) / TREE_SPACING..=(x1 + CROWN_RADIUS) / TREE_SPACING
        {
            // Derive candidates from map coordinates, so both sides of a chunk boundary agree.
            let mut hash =
                grid_x.wrapping_mul(0x9e3779b9) ^ grid_z.wrapping_mul(0x85ebca6b) ^ 0x7f4a7c15;
            hash ^= hash >> 16;
            hash = hash.wrapping_mul(0x7feb352d);
            hash ^= hash >> 15;
            let x = grid_x * TREE_SPACING + 2 + (hash & 1);
            let z = grid_z * TREE_SPACING + 2 + ((hash >> 1) & 1);
            if (hash >> 2) % 100 >= u32::from(terrain.woodland(x, z).unwrap_or(0)) {
                continue;
            }
            let root = Column::at(terrain, x, z);
            if root.ground != root.water || !matches!(root.material, 3 | 4) {
                continue;
            }
            let spruce = matches!(terrain.biome(x, z), Some(Biome::Taiga | Biome::SnowyPlains));
            let (log, leaf, height) = if spruce { (10, 11, 6) } else { (8, 9, 5) };
            let top = root.ground + height;
            if top + 1 > TOP {
                continue;
            }
            for pz in z.saturating_sub(CROWN_RADIUS).max(z0)..(z + CROWN_RADIUS + 1).min(z1) {
                for px in x.saturating_sub(CROWN_RADIUS).max(x0)..(x + CROWN_RADIUS + 1).min(x1) {
                    let distance = x.abs_diff(px) + z.abs_diff(pz);
                    let column = &mut result[((pz - z0) * 16 + px - x0) as usize];
                    let ground = Column::at(terrain, px, pz).water;
                    if distance == 0 {
                        column.trunk = Some((root.ground + 1, top, log));
                    }
                    if distance <= 3 {
                        let crown_top = top
                            + if distance <= 1 {
                                1
                            } else if spruce {
                                -1
                            } else {
                                0
                            };
                        let crown_bottom = (top - 2).max(ground + 1);
                        if crown_bottom <= crown_top {
                            column.leaves = Some((crown_bottom, crown_top, leaf));
                        }
                    }
                }
            }
        }
    }
    result
}

fn chunk(terrain: &Terrain, x: u32, z: u32) -> Nbt {
    let columns: [Column; 256] = std::array::from_fn(|i| {
        Column::at(terrain, x * 16 + i as u32 % 16, z * 16 + i as u32 / 16)
    });
    let biomes: [u8; 64] = std::array::from_fn(|i| {
        // Anvil uses one biome per 4 × 4 × 4 cell. Use the centre column on each vertical slice.
        let bx = x * 16 + (i as u32 % 4) * 4 + 2;
        let bz = z * 16 + ((i as u32 / 4) % 4) * 4 + 2;
        Column::at(
            terrain,
            bx.min(terrain.width() - 1),
            bz.min(terrain.depth() - 1),
        )
        .biome
    });
    let trees = tree_columns(terrain, x, z);
    let maximum = columns
        .iter()
        .zip(&trees)
        .map(|(column, tree)| tree.top(column.water, true))
        .max()
        .unwrap();
    let mut tag = Nbt::root();
    tag.int("DataVersion", DATA_VERSION);
    tag.int("xPos", x as i32);
    tag.int("zPos", z as i32);
    tag.int("yPos", i32::from(BOTTOM / 16));
    tag.string("Status", "minecraft:full");
    tag.long("LastUpdate", 0);
    tag.long("InhabitedTime", 0);
    tag.byte("isLightOn", 0);
    tag.list("block_entities", 10, 0);
    tag.list("block_ticks", 10, 0);
    tag.list("fluid_ticks", 10, 0);
    tag.list("sections", 10, i32::from((TOP - BOTTOM + 1) / 16));
    for sy in BOTTOM / 16..=TOP / 16 {
        let base = sy * 16;
        tag.byte("Y", sy as i8);
        if base > maximum {
            palette(&mut tag, "block_states", &[0], BLOCK_NAMES, true);
        } else {
            let blocks: [u8; 4096] = std::array::from_fn(|i| {
                let index = i % 256;
                let y = base + (i / 256) as i16;
                let block = columns[index].block(y);
                if block == 0 {
                    trees[index].block(y)
                } else {
                    block
                }
            });
            palette(&mut tag, "block_states", &blocks, BLOCK_NAMES, true);
        }
        palette(&mut tag, "biomes", &biomes, BIOME_NAMES, false);
        tag.end();
    }
    tag.compound("Heightmaps");
    let surface = pack(
        columns
            .iter()
            .zip(&trees)
            .map(|(c, tree)| (tree.top(c.water, true) - BOTTOM + 1) as u16),
        9,
        256,
    );
    let floor = pack(
        columns
            .iter()
            .zip(&trees)
            .map(|(c, tree)| (tree.top(c.ground, true) - BOTTOM + 1) as u16),
        9,
        256,
    );
    for name in ["WORLD_SURFACE", "MOTION_BLOCKING"] {
        tag.longs(name, &surface);
    }
    let no_leaves = pack(
        columns
            .iter()
            .zip(&trees)
            .map(|(c, tree)| (tree.top(c.water, false) - BOTTOM + 1) as u16),
        9,
        256,
    );
    tag.longs("MOTION_BLOCKING_NO_LEAVES", &no_leaves);
    tag.longs("OCEAN_FLOOR", &floor);
    tag.end();
    tag.end();
    tag
}

fn palette(tag: &mut Nbt, name: &str, values: &[u8], names: &[&str], blocks: bool) {
    let mut local = [u8::MAX; 12];
    let mut palette = Vec::new();
    for &value in values {
        if local[value as usize] == u8::MAX {
            local[value as usize] = palette.len() as u8;
            palette.push(value);
        }
    }
    tag.compound(name);
    tag.list("palette", if blocks { 10 } else { 8 }, palette.len() as i32);
    for &value in &palette {
        let id = format!("minecraft:{}", names[value as usize]);
        if blocks {
            tag.string("Name", &id);
            if matches!(value, 8..=11) {
                tag.compound("Properties");
                if value % 2 == 0 {
                    tag.string("axis", "y");
                } else {
                    tag.string("persistent", "true");
                    tag.string("distance", "7");
                    tag.string("waterlogged", "false");
                }
                tag.end();
            }
            tag.end();
        } else {
            tag.text(&id);
        }
    }
    if palette.len() > 1 {
        let bits = (palette.len() - 1).ilog2() as usize + 1;
        let words = pack(
            values.iter().map(|&v| u16::from(local[v as usize])),
            bits.max(if blocks { 4 } else { 1 }),
            values.len(),
        );
        tag.longs("data", &words);
    }
    tag.end();
}

fn pack(values: impl Iterator<Item = u16>, bits: usize, count: usize) -> Vec<u64> {
    let per_word = 64 / bits;
    let mut words = vec![0; count.div_ceil(per_word)];
    for (i, value) in values.enumerate() {
        words[i / per_word] |= u64::from(value) << ((i % per_word) * bits);
    }
    words
}

fn level(terrain: &Terrain, name: &str) -> Nbt {
    let x = terrain.width() / 2;
    let z = terrain.depth() / 2;
    let tree = tree_columns(terrain, x / 16, z / 16)[((z % 16) * 16 + x % 16) as usize];
    let y = tree.top(Column::at(terrain, x, z).water, true) + 1;
    let mut tag = Nbt::root();
    tag.compound("Data");
    tag.int("DataVersion", DATA_VERSION);
    tag.int("version", 19133);
    tag.string("LevelName", name);
    tag.int("GameType", 1);
    tag.byte("allowCommands", 1);
    tag.byte("initialized", 1);
    tag.byte("Difficulty", 2);
    tag.int("SpawnX", x as i32);
    tag.int("SpawnY", i32::from(y));
    tag.int("SpawnZ", z as i32);
    tag.long("LastPlayed", (timestamp() * 1000) as i64);
    tag.compound("Version");
    tag.int("Id", DATA_VERSION);
    tag.string("Name", "1.20.4");
    tag.string("Series", "main");
    tag.byte("Snapshot", 0);
    tag.end();
    tag.compound("WorldGenSettings");
    tag.long("seed", 0);
    tag.byte("generate_features", 0);
    tag.byte("bonus_chest", 0);
    tag.compound("dimensions");
    tag.compound("minecraft:overworld");
    tag.string("type", "minecraft:overworld");
    tag.compound("generator");
    tag.string("type", "minecraft:flat");
    tag.compound("settings");
    tag.string("biome", "minecraft:the_void");
    tag.byte("features", 0);
    tag.byte("lakes", 0);
    tag.list("layers", 10, 1);
    tag.int("height", 1);
    tag.string("block", "minecraft:air");
    tag.end();
    tag.list("structure_overrides", 8, 0);
    tag.end();
    tag.end();
    tag.end();
    noise_dimension(&mut tag, "minecraft:the_nether", "minecraft:nether", true);
    noise_dimension(&mut tag, "minecraft:the_end", "minecraft:end", false);
    for _ in 0..4 {
        tag.end();
    }
    tag
}

fn noise_dimension(tag: &mut Nbt, name: &str, settings: &str, nether: bool) {
    tag.compound(name);
    tag.string("type", name);
    tag.compound("generator");
    tag.string("type", "minecraft:noise");
    tag.string("settings", settings);
    tag.compound("biome_source");
    if nether {
        tag.string("type", "minecraft:multi_noise");
        tag.string("preset", "minecraft:nether");
    } else {
        tag.string("type", "minecraft:the_end");
    }
    for _ in 0..3 {
        tag.end();
    }
}

/// Minimal writer for the NBT types used by the Anvil exporter.
struct Nbt(Vec<u8>);

impl Nbt {
    fn root() -> Self {
        Self(vec![10, 0, 0])
    }
    fn text(&mut self, value: &str) {
        // Java NBT strings use modified UTF-8 rather than ordinary UTF-8.
        let mut bytes = Vec::with_capacity(value.len());
        for unit in value.encode_utf16() {
            match unit {
                1..=0x7f => bytes.push(unit as u8),
                0..=0x7ff => bytes.extend([(0xc0 | (unit >> 6)) as u8, (0x80 | (unit & 63)) as u8]),
                _ => bytes.extend([
                    (0xe0 | (unit >> 12)) as u8,
                    (0x80 | ((unit >> 6) & 63)) as u8,
                    (0x80 | (unit & 63)) as u8,
                ]),
            }
        }
        self.0.extend((bytes.len() as u16).to_be_bytes());
        self.0.extend(bytes);
    }
    fn named(&mut self, kind: u8, name: &str) {
        self.0.push(kind);
        self.text(name);
    }
    fn compound(&mut self, name: &str) {
        self.named(10, name);
    }
    fn end(&mut self) {
        self.0.push(0);
    }
    fn byte(&mut self, name: &str, value: i8) {
        self.named(1, name);
        self.0.push(value as u8);
    }
    fn int(&mut self, name: &str, value: i32) {
        self.named(3, name);
        self.0.extend(value.to_be_bytes());
    }
    fn long(&mut self, name: &str, value: i64) {
        self.named(4, name);
        self.0.extend(value.to_be_bytes());
    }
    fn string(&mut self, name: &str, value: &str) {
        self.named(8, name);
        self.text(value);
    }
    fn list(&mut self, name: &str, kind: u8, count: i32) {
        self.named(9, name);
        self.0.push(kind);
        self.0.extend(count.to_be_bytes());
    }
    fn longs(&mut self, name: &str, values: &[u64]) {
        self.named(12, name);
        self.0.extend((values.len() as i32).to_be_bytes());
        for value in values {
            self.0.extend(value.to_be_bytes());
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use flate2::read::{GzDecoder, ZlibDecoder};
    use std::io::Read;

    #[test]
    fn woodland_canopies_cross_chunks_and_roots_stay_dry() {
        let mut terrain =
            Terrain::from_fn_with_water(40, 40, 65, |_, z| if z < 32 { 70.0 } else { 60.0 })
                .unwrap();
        terrain.begin_stroke();
        terrain
            .dab(20.0, 20.0, 40, 1.0, crate::Brush::Woodland(100))
            .unwrap();
        terrain
            .dab(24.0, 12.0, 18, 1.0, crate::Brush::Biome(Biome::Taiga))
            .unwrap();
        terrain.finish_stroke();
        let west = tree_columns(&terrain, 0, 0);
        let east = tree_columns(&terrain, 1, 0);
        assert!(west.iter().any(|column| column.trunk.is_some()));
        assert!(east
            .iter()
            .any(|column| column.trunk.is_some_and(|(_, _, block)| block == 10)));
        assert!((0..16).any(|z| {
            let a = west[z * 16 + 15];
            let b = east[z * 16];
            a.leaves.is_some() && b.leaves.is_some()
        }));
        assert!(tree_columns(&terrain, 0, 2)
            .iter()
            .all(|column| column.trunk.is_none()));
        assert_eq!(
            chunk(&terrain, 1, 0).0,
            chunk(&terrain.export_snapshot(), 1, 0).0
        );
        assert!(chunk(&terrain, 1, 0)
            .0
            .windows(20)
            .any(|s| s == b"minecraft:spruce_log"));
    }

    #[test]
    fn padded_indices_do_not_cross_word_boundaries() {
        let values = [1_u16, 2, 3, 4, 5, 6, 7, 8];
        let packed = pack(values.into_iter(), 9, values.len());
        assert_eq!(packed[0] >> 63, 0);
        assert_eq!(packed[1], 8);
        for (i, value) in values.iter().enumerate() {
            assert_eq!(packed[i / 7] >> ((i % 7) * 9) & 511, u64::from(*value));
        }
    }

    #[test]
    fn exports_partial_chunks_and_rejects_an_existing_destination() {
        let terrain = Terrain::from_fn_with_water(17, 7, 68, |_, _| 63.0).unwrap();
        let directory =
            std::env::temp_dir().join(format!("worldpainter-anvil-test-{}", std::process::id()));
        terrain.export_minecraft(&directory).unwrap();
        let region_file = directory.join("region/r.0.0.mca");
        let raw = fs::read(&region_file).unwrap();
        let mut previous = 1;
        for i in [0, 4] {
            let location = u32::from_be_bytes(raw[i..i + 4].try_into().unwrap());
            let sectors = (location & 255) as usize;
            let sector = (location >> 8) as usize;
            assert!(sectors > 0 && sector > previous);
            previous = sector;
            let offset = sector * SECTOR;
            let bytes = u32::from_be_bytes(raw[offset..offset + 4].try_into().unwrap()) as usize;
            assert_eq!(raw[offset + 4], 2);
            let mut chunk = Vec::new();
            ZlibDecoder::new(&raw[offset + 5..offset + 4 + bytes])
                .read_to_end(&mut chunk)
                .unwrap();
            assert!(chunk.windows(15).any(|s| s == b"minecraft:water"));
        }
        let mut level = Vec::new();
        GzDecoder::new(File::open(directory.join("level.dat")).unwrap())
            .read_to_end(&mut level)
            .unwrap();
        assert!(level.windows(6).any(|s| s == b"1.20.4"));
        assert_eq!(
            terrain.export_minecraft(&directory).unwrap_err().kind(),
            io::ErrorKind::AlreadyExists
        );
        assert_eq!(fs::read(region_file).unwrap(), raw);
        fs::remove_dir_all(directory).unwrap();
    }
}
