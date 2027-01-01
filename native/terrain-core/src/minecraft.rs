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
        Self::from_cells(self.width, self.depth, |x, z| self.cell(x, z))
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
    let maximum = columns.iter().map(|column| column.water).max().unwrap();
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
            let blocks: [u8; 4096] =
                std::array::from_fn(|i| columns[i % 256].block(base + (i / 256) as i16));
            palette(&mut tag, "block_states", &blocks, BLOCK_NAMES, true);
        }
        palette(&mut tag, "biomes", &biomes, BIOME_NAMES, false);
        tag.end();
    }
    tag.compound("Heightmaps");
    let surface = pack(
        columns.iter().map(|c| (c.water - BOTTOM + 1) as u16),
        9,
        256,
    );
    let floor = pack(
        columns.iter().map(|c| (c.ground - BOTTOM + 1) as u16),
        9,
        256,
    );
    for name in [
        "WORLD_SURFACE",
        "MOTION_BLOCKING",
        "MOTION_BLOCKING_NO_LEAVES",
    ] {
        tag.longs(name, &surface);
    }
    tag.longs("OCEAN_FLOOR", &floor);
    tag.end();
    tag.end();
    tag
}

fn palette(tag: &mut Nbt, name: &str, values: &[u8], names: &[&str], blocks: bool) {
    let mut local = [u8::MAX; 8];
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
    let y = Column::at(terrain, x, z).water + 1;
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
