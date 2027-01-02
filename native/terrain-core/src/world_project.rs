//! Storage for one or more Rust terrains. The first entry is the active dimension.

use super::{replace_project_bytes, write_new, Terrain, WorldDimension, MAX_SIDE};
use std::fs::File;
use std::io::{self, BufReader, Read};
use std::path::Path;

const MAGIC: [u8; 8] = *b"WPMULT01";
const MAX_ENTRY_SIZE: usize = 17 + (MAX_SIDE * MAX_SIDE) as usize * 7;

pub fn open(path: &Path) -> io::Result<Vec<Terrain>> {
    read(BufReader::new(File::open(path)?))
}

pub fn read(mut reader: impl Read) -> io::Result<Vec<Terrain>> {
    let mut magic = [0; 8];
    reader.read_exact(&mut magic)?;
    if magic != MAGIC {
        return Terrain::read_project(magic.as_slice().chain(reader)).map(|terrain| vec![terrain]);
    }
    let mut count = [0];
    reader.read_exact(&mut count)?;
    if !(2..=3).contains(&count[0]) {
        return Err(invalid("Invalid dimension count"));
    }

    let mut terrains = Vec::with_capacity(usize::from(count[0]));
    let mut seen = [false; 3];
    for _ in 0..count[0] {
        let mut size = [0; 4];
        reader.read_exact(&mut size)?;
        let size = u32::from_le_bytes(size);
        if !(16..=MAX_ENTRY_SIZE as u32).contains(&size) {
            return Err(invalid("Invalid dimension entry size"));
        }
        let mut entry = (&mut reader).take(u64::from(size));
        let terrain = Terrain::read_project(&mut entry)?;
        if entry.limit() != 0 {
            return Err(invalid("Incomplete dimension entry"));
        }
        mark_dimension(&mut seen, terrain.dimension)?;
        terrains.push(terrain);
    }
    if reader.read(&mut [0])? != 0 {
        return Err(invalid("Unexpected data after the last dimension"));
    }
    Ok(terrains)
}

pub fn save(path: &Path, active: &Terrain, others: &[Terrain]) -> io::Result<()> {
    write_new(path, &encode(active, others)?)
}

pub fn replace(path: &Path, active: &Terrain, others: &[Terrain]) -> io::Result<()> {
    replace_project_bytes(path, &encode(active, others)?)
}

pub fn write(
    mut writer: impl std::io::Write,
    active: &Terrain,
    others: &[Terrain],
) -> io::Result<()> {
    writer.write_all(&encode(active, others)?)
}

fn encode(active: &Terrain, others: &[Terrain]) -> io::Result<Vec<u8>> {
    if others.len() > 2 {
        return Err(invalid("Invalid dimension count"));
    }
    if others.is_empty() {
        return Ok(active.project_bytes());
    }
    let mut output = MAGIC.to_vec();
    output.push((1 + others.len()) as u8);
    let mut seen = [false; 3];
    for terrain in std::iter::once(active).chain(others) {
        mark_dimension(&mut seen, terrain.dimension)?;
        let entry = terrain.project_bytes();
        output.extend((entry.len() as u32).to_le_bytes());
        output.extend(entry);
    }
    Ok(output)
}

fn mark_dimension(seen: &mut [bool; 3], dimension: WorldDimension) -> io::Result<()> {
    if std::mem::replace(&mut seen[dimension as usize], true) {
        return Err(invalid("Duplicate terrain dimension"));
    }
    Ok(())
}

fn invalid(message: &str) -> io::Error {
    io::Error::new(io::ErrorKind::InvalidData, message)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reopens_multiple_dimensions_in_order_and_rejects_bad_entries() {
        let mut nether = Terrain::from_fn(11, 5, |_, _| 28.0).unwrap();
        nether.dimension = WorldDimension::Nether;
        let surface = Terrain::from_fn(5, 6, |_, _| 70.0).unwrap();
        let other = [surface];
        let bytes = encode(&nether, &other).unwrap();
        let terrains = read(bytes.as_slice()).unwrap();
        assert_eq!(terrains[0].dimension, WorldDimension::Nether);
        assert!(terrains[0].cells().eq(nether.cells()));
        assert!(terrains[1].cells().eq(other[0].cells()));
        assert!(read(&bytes[..bytes.len() - 1]).is_err());
        assert!(encode(&nether, &[nether.export_snapshot()]).is_err());
        assert_eq!(
            read(encode(&nether, &[]).unwrap().as_slice())
                .unwrap()
                .len(),
            1
        );
    }
}
