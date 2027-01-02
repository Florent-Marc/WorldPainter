use std::collections::HashMap;
use std::fs::File;
use std::io::{self, Read, Seek, SeekFrom};
use std::path::Path;

use fastnbt::LongArray;
use flate2::read::{GzDecoder, ZlibDecoder};
use serde::Deserialize;

use crate::{encode, Biome, Cell, Material, Terrain, DRY, MAX_HEIGHT, MAX_SIDE, MIN_HEIGHT};

const SECTOR: usize = 4096;
const MAX_NBT: usize = 4 * 1024 * 1024;

#[derive(Clone, Copy)]
pub struct ChunkArea {
    pub x: i32,
    pub z: i32,
    pub width: u32,
    pub depth: u32,
}

impl Terrain {
    /// Import the Overworld surface of an explicit rectangle of generated Java 1.18–1.20.4 chunks.
    /// The rectangle's northwest corner becomes (0, 0) in the terrain project.
    pub fn import_minecraft(world: &Path, area: ChunkArea) -> io::Result<Self> {
        if !(1..=MAX_SIDE / 16).contains(&area.width)
            || !(1..=MAX_SIDE / 16).contains(&area.depth)
            || area.x.checked_add(area.width as i32 - 1).is_none()
            || area.z.checked_add(area.depth as i32 - 1).is_none()
        {
            return Err(invalid("Invalid Minecraft chunk rectangle"));
        }
        let width = area.width * 16;
        let depth = area.depth * 16;
        let mut cells = vec![empty_cell(); (width * depth) as usize];
        let mut regions = HashMap::new();
        let directory = world.join("region");
        for dz in 0..area.depth {
            for dx in 0..area.width {
                let x = area.x + dx as i32;
                let z = area.z + dz as i32;
                let key = (x.div_euclid(32), z.div_euclid(32));
                let region = match regions.entry(key) {
                    std::collections::hash_map::Entry::Occupied(region) => region.into_mut(),
                    std::collections::hash_map::Entry::Vacant(slot) => slot.insert(
                        Region::open(&directory.join(format!("r.{}.{}.mca", key.0, key.1)))
                            .map_err(|error| at_chunk(x, z, error))?,
                    ),
                };
                let nbt = region
                    .read(x.rem_euclid(32) as usize, z.rem_euclid(32) as usize)
                    .map_err(|error| at_chunk(x, z, error))?;
                let chunk: Chunk<'_> = fastnbt::from_bytes(&nbt)
                    .map_err(|error| at_chunk(x, z, invalid(error.to_string())))?;
                if (chunk.x, chunk.z) != (x, z) || !(2860..=3700).contains(&chunk.version) {
                    return Err(at_chunk(
                        x,
                        z,
                        invalid(
                            "Expected a Java 1.18–1.20.4 chunk matching its region coordinates",
                        ),
                    ));
                }
                if !matches!(chunk.status, "full" | "minecraft:full") {
                    return Err(at_chunk(x, z, invalid("Chunk generation is incomplete")));
                }
                let surface = chunk.surface().map_err(|error| at_chunk(x, z, error))?;
                for (row, line) in surface.chunks_exact(16).enumerate() {
                    let start = ((dz * 16 + row as u32) * width + dx * 16) as usize;
                    cells[start..start + 16].copy_from_slice(line);
                }
            }
        }
        Ok(Self::from_cells(width, depth, |x, z| {
            cells[(z * width + x) as usize]
        }))
    }
}

fn empty_cell() -> Cell {
    Cell {
        height: encode(MIN_HEIGHT),
        material: Material::Automatic,
        water: DRY,
        biome: Biome::Automatic,
        selected: false,
        woodland: 0,
    }
}

fn invalid(message: impl Into<String>) -> io::Error {
    io::Error::new(io::ErrorKind::InvalidData, message.into())
}

fn at_chunk(x: i32, z: i32, error: io::Error) -> io::Error {
    io::Error::new(error.kind(), format!("Chunk ({x}, {z}): {error}"))
}

struct Region {
    file: File,
    locations: [u8; SECTOR],
    length: u64,
}

impl Region {
    fn open(path: &Path) -> io::Result<Self> {
        let mut file = File::open(path)?;
        let length = file.metadata()?.len();
        let mut locations = [0; SECTOR];
        file.read_exact(&mut locations)?;
        if length < 2 * SECTOR as u64 {
            return Err(invalid("Incomplete Anvil header"));
        }
        Ok(Self {
            file,
            locations,
            length,
        })
    }

    fn read(&mut self, x: usize, z: usize) -> io::Result<Vec<u8>> {
        let index = (x + 32 * z) * 4;
        let entry = u32::from_be_bytes(self.locations[index..index + 4].try_into().unwrap());
        if entry == 0 {
            return Err(io::Error::new(
                io::ErrorKind::NotFound,
                "This chunk has not been generated",
            ));
        }
        let start = u64::from(entry >> 8) * SECTOR as u64;
        let sectors = usize::from(entry as u8);
        if start < 2 * SECTOR as u64
            || sectors == 0
            || start + (sectors * SECTOR) as u64 > self.length
        {
            return Err(invalid("Invalid Anvil chunk location"));
        }
        self.file.seek(SeekFrom::Start(start))?;
        let mut header = [0; 5];
        self.file.read_exact(&mut header)?;
        let size = u32::from_be_bytes(header[..4].try_into().unwrap()) as usize;
        if size < 2 || size > sectors * SECTOR - 4 {
            return Err(invalid("Invalid Anvil chunk length"));
        }
        let mut compressed = vec![0; size - 1];
        self.file.read_exact(&mut compressed)?;
        let mut nbt = Vec::new();
        let limit = (MAX_NBT + 1) as u64;
        match header[4] {
            1 => GzDecoder::new(&compressed[..])
                .take(limit)
                .read_to_end(&mut nbt)?,
            2 => ZlibDecoder::new(&compressed[..])
                .take(limit)
                .read_to_end(&mut nbt)?,
            3 => {
                nbt = compressed;
                nbt.len()
            }
            _ => {
                return Err(invalid(
                    "Unsupported Anvil chunk compression or external chunk",
                ))
            }
        };
        if nbt.len() > MAX_NBT {
            return Err(invalid("Uncompressed chunk exceeds the import limit"));
        }
        Ok(nbt)
    }
}

#[derive(Deserialize)]
struct Chunk<'a> {
    #[serde(rename = "DataVersion")]
    version: i32,
    #[serde(rename = "xPos")]
    x: i32,
    #[serde(rename = "zPos")]
    z: i32,
    #[serde(rename = "Status")]
    status: &'a str,
    #[serde(borrow)]
    sections: Vec<Section<'a>>,
}

#[derive(Deserialize)]
struct Section<'a> {
    #[serde(rename = "Y")]
    y: i8,
    #[serde(borrow)]
    block_states: Option<Palette<Block<'a>>>,
    #[serde(borrow)]
    biomes: Option<Palette<&'a str>>,
}

#[derive(Deserialize)]
struct Palette<T> {
    palette: Vec<T>,
    data: Option<LongArray>,
}

#[derive(Deserialize)]
struct Block<'a> {
    #[serde(rename = "Name")]
    name: &'a str,
}

impl<T> Palette<T> {
    fn indices(&self, count: usize, minimum_bits: usize) -> io::Result<Vec<usize>> {
        let size = self.palette.len();
        if size == 0 || size > count {
            return Err(invalid("Invalid chunk palette"));
        }
        if size == 1 {
            return Ok(vec![0; count]);
        }
        let bits = ((size - 1).ilog2() as usize + 1).max(minimum_bits);
        let per_word = 64 / bits;
        let data = self
            .data
            .as_ref()
            .filter(|data| data.len() == count.div_ceil(per_word))
            .ok_or_else(|| invalid("Missing or incomplete packed chunk palette"))?;
        (0..count)
            .map(|i| {
                let word = data[i / per_word] as u64;
                let index = ((word >> ((i % per_word) * bits)) & ((1 << bits) - 1)) as usize;
                if index < size {
                    Ok(index)
                } else {
                    Err(invalid("Chunk palette index out of bounds"))
                }
            })
            .collect()
    }
}

impl Chunk<'_> {
    fn surface(mut self) -> io::Result<[Cell; 256]> {
        self.sections
            .sort_unstable_by_key(|section| std::cmp::Reverse(section.y));
        let mut result = [empty_cell(); 256];
        let mut found = [false; 256];
        for section in self.sections {
            let floor = i16::from(section.y) * 16;
            if !(MIN_HEIGHT as i16..MAX_HEIGHT as i16).contains(&floor) {
                continue;
            }
            let Some(blocks) = section.block_states else {
                continue;
            };
            if blocks.palette.len() == 1 && ignored(blocks.palette[0].name) {
                continue;
            }
            let indices = blocks.indices(4096, 4)?;
            let biomes = section
                .biomes
                .as_ref()
                .map(|palette| palette.indices(64, 1))
                .transpose()?;
            for y in (0..16).rev() {
                let level = floor + y as i16;
                for i in 0..256 {
                    if found[i] {
                        continue;
                    }
                    let name = blocks.palette[indices[y * 256 + i]].name;
                    if name == "minecraft:water" {
                        result[i].water = result[i].water.max(level);
                    } else if !ignored(name) {
                        result[i].height = encode(f32::from(level));
                        result[i].material = material(name);
                        if let (Some(palette), Some(indices)) = (&section.biomes, &biomes) {
                            let index = (y / 4) * 16 + (i / 64) * 4 + (i % 16) / 4;
                            result[i].biome = biome(palette.palette[indices[index]]);
                        }
                        found[i] = true;
                    }
                }
            }
            if found.iter().all(|&value| value) {
                break;
            }
        }
        Ok(result)
    }
}

fn ignored(name: &str) -> bool {
    matches!(
        name,
        "minecraft:air"
            | "minecraft:cave_air"
            | "minecraft:void_air"
            | "minecraft:lava"
            | "minecraft:snow"
            | "minecraft:short_grass"
            | "minecraft:grass"
            | "minecraft:tall_grass"
            | "minecraft:fern"
            | "minecraft:seagrass"
            | "minecraft:tall_seagrass"
            | "minecraft:kelp"
            | "minecraft:kelp_plant"
            | "minecraft:vine"
            | "minecraft:lily_pad"
            | "minecraft:large_fern"
            | "minecraft:dandelion"
            | "minecraft:poppy"
            | "minecraft:sugar_cane"
            | "minecraft:dead_bush"
    ) || ["_leaves", "_log", "_wood", "_stem", "_sapling", "_flower"]
        .iter()
        .any(|suffix| name.ends_with(suffix))
}

fn material(name: &str) -> Material {
    match name {
        "minecraft:grass_block" | "minecraft:moss_block" | "minecraft:mycelium" => Material::Grass,
        "minecraft:dirt"
        | "minecraft:coarse_dirt"
        | "minecraft:podzol"
        | "minecraft:rooted_dirt" => Material::Dirt,
        "minecraft:sand" | "minecraft:red_sand" => Material::Sand,
        "minecraft:gravel" => Material::Gravel,
        _ => Material::Stone,
    }
}

fn biome(name: &str) -> Biome {
    match name {
        "minecraft:plains" | "minecraft:sunflower_plains" => Biome::Plains,
        "minecraft:forest"
        | "minecraft:birch_forest"
        | "minecraft:dark_forest"
        | "minecraft:flower_forest" => Biome::Forest,
        "minecraft:desert" | "minecraft:badlands" => Biome::Desert,
        "minecraft:swamp" | "minecraft:mangrove_swamp" => Biome::Swamp,
        "minecraft:taiga"
        | "minecraft:old_growth_pine_taiga"
        | "minecraft:old_growth_spruce_taiga" => Biome::Taiga,
        "minecraft:snowy_plains" | "minecraft:snowy_taiga" => Biome::SnowyPlains,
        value if value.starts_with("minecraft:") && value.ends_with("ocean") => Biome::Ocean,
        _ => Biome::Automatic,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::Brush;
    use flate2::{write::ZlibEncoder, Compression};
    use std::io::Write;

    #[test]
    fn imports_negative_chunks_and_preserves_terrain_under_woodland() {
        let path = std::env::temp_dir().join(format!("worldpainter-import-{}", std::process::id()));
        let mut terrain =
            Terrain::from_fn_with_water(16, 16, 68, |x, _| if x < 8 { 61.0 } else { 77.0 })
                .unwrap();
        terrain.begin_stroke();
        terrain
            .dab(4.5, 8.5, 5, 1.0, Brush::Paint(Material::Sand))
            .unwrap();
        terrain
            .dab(4.5, 8.5, 5, 1.0, Brush::Biome(Biome::Swamp))
            .unwrap();
        terrain
            .dab(12.5, 8.5, 8, 1.0, Brush::Woodland(100))
            .unwrap();
        terrain.finish_stroke();
        terrain.export_minecraft(&path).unwrap();

        // Relocate the exported chunk into the last slot of a negative region.
        let original = path.join("region/r.0.0.mca");
        let raw = fs_read(&original);
        let mut region = Region::open(&original).unwrap();
        let data = region.read(0, 0).unwrap();
        let mut tags: HashMap<String, fastnbt::Value> = fastnbt::from_bytes(&data).unwrap();
        tags.insert("xPos".into(), fastnbt::Value::Int(-1));
        tags.insert("zPos".into(), fastnbt::Value::Int(-1));
        let mut writer = ZlibEncoder::new(Vec::new(), Compression::fast());
        writer
            .write_all(&fastnbt::to_bytes(&tags).unwrap())
            .unwrap();
        let compressed = writer.finish().unwrap();
        let sectors = (compressed.len() + 5).div_ceil(SECTOR);
        let mut result = vec![0; (2 + sectors) * SECTOR];
        result[4092..4096].copy_from_slice(&((2 << 8) | sectors as u32).to_be_bytes());
        result[8192..8196].copy_from_slice(&((compressed.len() + 1) as u32).to_be_bytes());
        result[8196] = 2;
        result[8197..8197 + compressed.len()].copy_from_slice(&compressed);
        std::fs::write(path.join("region/r.-1.-1.mca"), result).unwrap();

        let area = ChunkArea {
            x: -1,
            z: -1,
            width: 1,
            depth: 1,
        };
        let imported = Terrain::import_minecraft(&path, area).unwrap();
        assert_eq!((imported.width(), imported.depth()), (16, 16));
        assert_eq!(imported.cell(4, 8).height, encode(61.0));
        assert_eq!(imported.water_level(4, 8), Some(68));
        assert_eq!(imported.material(4, 8), Some(Material::Sand));
        assert_eq!(imported.biome(4, 8), Some(Biome::Swamp));
        assert_eq!(imported.cell(12, 8).height, encode(77.0));
        assert_eq!(imported.woodland(12, 8), Some(0));
        assert!(Terrain::import_minecraft(&path, ChunkArea { width: 2, ..area }).is_err());
        assert_eq!(fs_read(&original), raw);
        std::fs::remove_dir_all(path).unwrap();
    }

    fn fs_read(path: &Path) -> Vec<u8> {
        std::fs::read(path).unwrap()
    }
}
