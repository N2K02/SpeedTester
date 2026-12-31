//! Bounded payload-window summaries; no sockets, Android state, or calibration.
//! This module receives already measured cumulative bytes and monotonic time.
#![cfg_attr(not(test), no_std)]

// No heap allocations or Rust std runtime in the APK. A panic would indicate
// an internal invariant violation; it must never unwind across the C boundary.
#[cfg(not(test))]
#[panic_handler]
fn panic(_info: &core::panic::PanicInfo<'_>) -> ! {
    unsafe extern "C" { fn abort() -> !; }
    unsafe { abort() }
}

// Some Android core archives retain a DW.ref to this personality even with
// panic=abort. No exception may unwind through the JNI/C ABI; terminate if a
// foreign unwinder ever enters this defensive symbol.
#[cfg(all(not(test), target_os = "android"))]
#[no_mangle]
pub extern "C" fn rust_eh_personality() -> ! {
    unsafe extern "C" { fn abort() -> !; }
    unsafe { abort() }
}
const MAX_POINTS: usize = 256;
const WINDOW_NS: i64 = 1_000_000_000;
const MIN_WINDOWS: usize = 5;

fn valid(points: &[i64]) -> bool {
    if points.len() % 2 != 0 || points.len() / 2 > MAX_POINTS {
        return false;
    }
    if points.is_empty() {
        return true;
    }
    if points[1] < 0 {
        return false;
    }
    // nanoTime may be negative; only differences matter. Check span overflow.
    let last = points.len() - 2;
    if points[last].checked_sub(points[0]).is_none() {
        return false;
    }
    points.chunks_exact(2).zip(points[2..].chunks_exact(2))
        .all(|(a, b)| b[0] > a[0] && b[1] >= a[1])
}

fn time(points: &[i64], i: usize) -> i64 { points[2 * i] }
fn bytes(points: &[i64], i: usize) -> i64 { points[2 * i + 1] }

fn rate(points: &[i64], a: usize, b: usize) -> f64 {
    (bytes(points, b) - bytes(points, a)) as f64 * 8_000.0 /
        (time(points, b) - time(points, a)) as f64
}

fn stable(points: &[i64]) -> bool {
    let n = points.len() / 2;
    if n < 2 { return false; }
    let mut end = n - 1;
    let mut rates = [0.0; 4];
    for bucket in &mut rates {
        let mut start = end;
        while start > 0 && time(points, end) - time(points, start) < WINDOW_NS {
            start -= 1;
        }
        if time(points, end) - time(points, start) < WINDOW_NS {
            return false;
        }
        *bucket = rate(points, start, end);
        end = start;
    }
    let mean = rates.iter().sum::<f64>() / 4.0;
    mean > 0.0 && rates.iter().all(|r| (*r - mean).abs() <= mean * 0.20)
}

/// Result: [stable (0/1), peak Mbps (0 for no complete windows),
/// trimmed diagnostic Mbps (NaN if fewer than five windows)].
/// Kotlin handles all out-of-contract points with its existing implementation.
pub fn summarize(points: &[i64]) -> Option<[f64; 3]> {
    if !valid(points) { return None; }
    let n = points.len() / 2;
    let mut rates = [0.0; MAX_POINTS];
    let mut count = 0;
    let mut peak = 0.0_f64;
    let mut j = 0;
    for i in 0..n {
        if j <= i { j = i + 1; }
        while j < n && time(points, j) - time(points, i) < WINDOW_NS {
            j += 1;
        }
        if j >= n { break; }
        let r = rate(points, i, j);
        peak = peak.max(r);
        rates[count] = r;
        count += 1;
    }
    let trimmed = if count < MIN_WINDOWS {
        f64::NAN
    } else {
        rates[..count].sort_unstable_by(f64::total_cmp);
        let low = (count as f64 * 0.30) as usize;
        let high = (count as f64 * 0.10) as usize;
        let kept = &rates[low..count - high];
        kept.iter().sum::<f64>() / kept.len() as f64
    };
    Some([if stable(points) { 1.0 } else { 0.0 }, peak, trimmed])
}

/// JNI shim provides a fixed-size aligned stack buffer, copied from Java, and
/// three writable doubles. This function rejects malformed lengths/inputs.
///
/// # Safety
/// Non-null input and output must refer to valid aligned non-overlapping
/// buffers of respectively `len` i64 values and 3 f64 values.
#[no_mangle]
pub unsafe extern "C" fn speedtester_summarize(input: *const i64, len: usize, output: *mut f64) -> bool {
    if input.is_null() || output.is_null() || len > 2 * MAX_POINTS || len % 2 != 0 {
        return false;
    }
    // SAFETY: validated length, C shim supplies initialized stack memory.
    let points = unsafe { core::slice::from_raw_parts(input, len) };
    let Some(summary) = summarize(points) else { return false; };
    // SAFETY: caller supplies an exclusive 3-element output buffer.
    unsafe { core::ptr::copy_nonoverlapping(summary.as_ptr(), output, 3); }
    true
}

/// Pure per-second adaptive ramp decision. Bounded inputs keep the FFI result
/// compact. No socket ownership, per-packet JNI, allocations or network policy.
pub fn adaptive_plan(target: i32, elapsed_ms: i64, previous: f64, has_previous: bool,
                     latest: f64, upload: bool, active: i32, launched: i32,
                     max_launches: i32, plateau: i32) -> Option<i32> {
    if !(0..=16).contains(&target) || elapsed_ms < 0 ||
        !(0..=20).contains(&active) || !(0..=20).contains(&launched) ||
        !(0..=20).contains(&max_launches) || active > launched || !(0..=20).contains(&plateau) {
        return None;
    }
    let growing = !has_previous || previous <= 0.0 || latest >= previous * 1.10;
    let minimum = if upload { 8 } else { 12 };
    let add = if target >= 16 || elapsed_ms >= 6_000 || !latest.is_finite() || latest <= 0.0 {
        0
    } else if target < minimum || growing {
        4.min(16 - target)
    } else { 0 };
    let replacements = if elapsed_ms < 6_000 {
        (target + add - active).max(0).min((max_launches - launched).max(0))
    } else { 0 };
    let next_plateau = if replacements == 0 && latest > 0.0 { plateau + 1 } else { 0 };
    let settled = replacements == 0 && add == 0 && (elapsed_ms >= 6_000 ||
        (latest.is_finite() && latest > 0.0 && next_plateau >= 2));
    Some(add | (replacements << 8) | (next_plateau << 16) | ((settled as i32) << 24))
}

#[no_mangle]
pub extern "C" fn speedtester_adaptive_plan(target: i32, elapsed_ms: i64, previous: f64,
    has_previous: bool, latest: f64, upload: bool, active: i32, launched: i32,
    max_launches: i32, plateau: i32) -> i32 {
    adaptive_plan(target, elapsed_ms, previous, has_previous, latest, upload, active,
        launched, max_launches, plateau).unwrap_or(-1)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ramp_plan_boundaries_and_replacement_budget() {
        // Four active workers -> eight, no plateau before new workers warm up.
        assert_eq!(adaptive_plan(4, 1000, 50.0, true, 50.0, false, 4, 4, 20, 0), Some(4 | (4 << 8)));
        // Flat upload plateau settles only after two observations.
        assert_eq!(adaptive_plan(8, 3000, 100.0, true, 100.0, true, 8, 8, 20, 1), Some((2 << 16) | (1 << 24)));
        // Stalled workers cannot exceed their lifetime launch budget.
        assert_eq!(adaptive_plan(16, 4000, 20.0, true, 0.0, false, 10, 19, 20, 1), Some(1 << 8));
        assert_eq!(adaptive_plan(16, 6000, 20.0, true, 0.0, false, 15, 19, 20, 0), Some(1 << 24));
        assert_eq!(adaptive_plan(17, 1000, 0.0, false, 10.0, false, 4, 4, 20, 0), None);
        assert_eq!(adaptive_plan(4, -1, 0.0, false, 10.0, false, 4, 4, 20, 0), None);
        assert_eq!(adaptive_plan(4, 1000, 0.0, false, f64::NAN, false, 4, 4, 20, 0), Some(0));
    }

    fn steady(rate_mbps: i64, seconds: usize) -> Vec<i64> {
        (0..=seconds * 4).flat_map(|i| {
            [i as i64 * 250_000_000, i as i64 * rate_mbps * 31_250]
        }).collect()
    }

    fn reference(points: &[i64]) -> (f64, f64) {
        let mut rates = Vec::new();
        let n = points.len() / 2;
        for i in 0..n {
            if let Some(j) = (i + 1..n).find(|&j| time(points, j) - time(points, i) >= WINDOW_NS) {
                // Independent brute-force window search.
                rates.push((bytes(points, j) - bytes(points, i)) as f64 * 8_000.0 /
                    (time(points, j) - time(points, i)) as f64);
            }
        }
        let peak = rates.iter().copied().fold(0.0_f64, f64::max);
        rates.sort_by(f64::total_cmp);
        let len = rates.len();
        let trim = if len >= 5 {
            let kept = &rates[(len as f64 * 0.3) as usize..len - (len as f64 * 0.1) as usize];
            kept.iter().sum::<f64>() / kept.len() as f64
        } else { f64::NAN };
        (peak, trim)
    }

    #[test]
    fn rates_and_stability() {
        for rate in [10, 30, 50, 100, 300, 500, 1000] {
            assert_eq!(summarize(&steady(rate, 8)), Some([1.0, rate as f64, rate as f64]));
            assert_eq!(summarize(&steady(rate, 3)).unwrap()[0], 0.0);
        }
        assert_eq!(summarize(&steady(0, 8)), Some([0.0, 0.0, 0.0]));
    }

    #[test]
    fn incomplete_windows() {
        for p in [vec![], vec![0, 0], steady(50, 1)] {
            assert!(summarize(&p).unwrap()[2].is_nan());
        }
    }

    #[test]
    fn malformed_rejected() {
        for p in [
            vec![0], vec![0, -1], vec![0, 2, 0, 3], vec![1, 1, 0, 2],
            vec![0, 2, 1, 1], vec![i64::MIN, 0, i64::MAX, 1],
            steady(100, 64)
        ] {
            assert!(summarize(&p).is_none(), "{p:?}");
        }
        let p = [i64::MIN, 0, i64::MIN + WINDOW_NS, 10];
        assert!(summarize(&p).is_some());
    }

    #[test]
    fn irregular_and_lumpy_points_match_reference() {
        let mut rng = 981_223_713_u64;
        for n in 0..=MAX_POINTS {
            let (mut t, mut b) = (-9_000_000_000_i64, 0_i64);
            let mut p = Vec::new();
            for _ in 0..n {
                rng = rng.wrapping_mul(6364136223846793005).wrapping_add(1);
                t += 1 + ((rng >> 33) % 400_000_000) as i64;
                b += if rng % 3 == 0 { 0 } else { (rng >> 40) as i64 * 128 };
                p.extend([t, b]);
            }
            let expected = reference(&p);
            let result = summarize(&p).unwrap();
            assert_eq!(result[1], expected.0);
            if expected.1.is_nan() { assert!(result[2].is_nan()); }
            else { assert_eq!(result[2], expected.1); }
        }
    }

    #[test]
    fn ffi_bounds_and_no_partial_writes() {
        let input = steady(90, 8);
        let mut out = [-1.0; 3];
        unsafe {
            assert!(!speedtester_summarize(input.as_ptr(), 513, out.as_mut_ptr()));
            assert!(!speedtester_summarize(input.as_ptr(), 1, out.as_mut_ptr()));
            assert!(!speedtester_summarize(core::ptr::null(), 0, out.as_mut_ptr()));
            assert!(!speedtester_summarize(input.as_ptr(), 0, core::ptr::null_mut()));
            assert_eq!(out, [-1.0; 3]);
            assert!(speedtester_summarize(input.as_ptr(), input.len(), out.as_mut_ptr()));
        }
        assert_eq!(out, [1.0, 90.0, 90.0]);
    }
}
