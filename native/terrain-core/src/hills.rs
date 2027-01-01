/// Parameters for reproducible rolling hills. Scale is the broadest grid spacing in blocks.
#[derive(Clone, Copy, Debug)]
pub struct HillSettings {
    pub seed: i32,
    pub amplitude: u16,
    pub scale: u16,
}

impl Default for HillSettings {
    fn default() -> Self {
        Self {
            seed: 0,
            amplitude: 48,
            scale: 128,
        }
    }
}

impl HillSettings {
    pub const AMPLITUDE: std::ops::RangeInclusive<u16> = 1..=192;
    pub const SCALE: std::ops::RangeInclusive<u16> = 8..=512;

    /// Offset in blocks from the base elevation.
    pub fn offset(self, x: u32, z: u32) -> f32 {
        let scale = f32::from(self.scale.clamp(*Self::SCALE.start(), *Self::SCALE.end()));
        let x = x as f32 / scale;
        let z = z as f32 / scale;
        let seed = self.seed as u64;
        let value = noise(seed, x, z) * 0.65
            + noise(seed.wrapping_add(1), x * 2.0, z * 2.0) * 0.25
            + noise(seed.wrapping_add(2), x * 4.0, z * 4.0) * 0.10;
        value * f32::from(self.amplitude)
    }
}

fn noise(seed: u64, x: f32, z: f32) -> f32 {
    let (column, row) = (x as u64, z as u64);
    let fade = |t: f32| t * t * (3.0 - 2.0 * t);
    let tx = fade(x.fract());
    let tz = fade(z.fract());
    let lerp = |a, b, t| a + (b - a) * t;
    let top = lerp(
        lattice(seed, column, row),
        lattice(seed, column + 1, row),
        tx,
    );
    let bottom = lerp(
        lattice(seed, column, row + 1),
        lattice(seed, column + 1, row + 1),
        tx,
    );
    lerp(top, bottom, tz)
}

fn lattice(seed: u64, x: u64, z: u64) -> f32 {
    let mut value = seed ^ x.wrapping_mul(0x9e3779b97f4a7c15) ^ z.wrapping_mul(0xd1b54a32d192ed03);
    value = (value ^ (value >> 30)).wrapping_mul(0xbf58476d1ce4e5b9);
    value = (value ^ (value >> 27)).wrapping_mul(0x94d049bb133111eb);
    value ^= value >> 31;
    ((value >> 40) as f32 / 16_777_215.0) * 2.0 - 1.0
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn seeded_hills_are_bounded_and_continuous_across_tiles() {
        let hills = HillSettings {
            seed: -32,
            ..HillSettings::default()
        };
        let other = HillSettings { seed: 74, ..hills };
        let mut min = f32::INFINITY;
        let mut max = f32::NEG_INFINITY;
        for z in 0..256 {
            let at = hills.offset(128, z);
            assert!(at.abs() <= f32::from(hills.amplitude));
            assert!((hills.offset(127, z) - at).abs() < 3.0);
            min = min.min(at);
            max = max.max(at);
        }
        assert!(max - min > 10.0);
        assert_ne!(hills.offset(128, 128), other.offset(128, 128));
    }
}
