const COORDINATES_PER_CUBIC: usize = 8;

fn minimum_radius([x, y, x1, y1, x2, y2, x3, y3]: [f64; COORDINATES_PER_CUBIC]) -> f64 {
    let mut radius = f64::INFINITY;
    for sample in 0..=24 {
        let t = f64::from(sample) / 24.0;
        let s = 1.0 - t;
        let dx = 3.0 * (s * s * (x1 - x) + 2.0 * t * s * (x2 - x1) + t * t * (x3 - x2));
        let dy = 3.0 * (s * s * (y1 - y) + 2.0 * t * s * (y2 - y1) + t * t * (y3 - y2));
        let ddx = 6.0 * (s * (x2 - 2.0 * x1 + x) + t * (x3 - 2.0 * x2 + x1));
        let ddy = 6.0 * (s * (y2 - 2.0 * y1 + y) + t * (y3 - 2.0 * y2 + y1));
        let speed = dx.hypot(dy);
        let turn = (dx * ddy - dy * ddx).abs();
        if speed < 1e-8 {
            return 0.0;
        }
        if turn > 1e-8 {
            radius = radius.min(speed * speed * speed / turn);
        }
    }
    radius
}

/// Calculate one minimum sampled bend radius per cubic.
///
/// # Safety
/// For a nonzero count, the caller provides count * 8 readable coordinates
/// and count writable radii in aligned, non-overlapping arrays.
#[no_mangle]
pub unsafe extern "C" fn wp_road_bend_radii(
    coordinates: *const f64,
    radii: *mut f64,
    count: usize,
) {
    if count == 0 {
        return;
    }
    let curves = unsafe {
        std::slice::from_raw_parts(coordinates.cast::<[f64; COORDINATES_PER_CUBIC]>(), count)
    };
    let output = unsafe { std::slice::from_raw_parts_mut(radii, count) };
    for (&curve, radius) in curves.iter().zip(output) {
        *radius = minimum_radius(curve);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn distinguishes_straight_curved_and_stationary_segments() {
        assert_eq!(
            minimum_radius([0.0, 0.0, 1.0, 0.0, 2.0, 0.0, 3.0, 0.0]),
            f64::INFINITY
        );
        assert_eq!(minimum_radius([0.0; 8]), 0.0);
        let bend = minimum_radius([0.0, 0.0, 0.0, 10.0, 10.0, 10.0, 10.0, 0.0]);
        assert!((bend - 3.75).abs() < 1e-12);
    }
}
