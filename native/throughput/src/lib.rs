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

// Network quality probes are already completed Android socket timings. A failed
// attempt is represented by -1; never bridge its neighbours for jitter.
const MAX_QUALITY: usize = 256;
const MAX_LATENCY_MS: i64 = 86_400_000;

fn quality_summary(samples: &[i64]) -> Option<[f64; 4]> {
    if samples.len() > MAX_QUALITY || samples.iter().any(|&x| !(-1..=MAX_LATENCY_MS).contains(&x)) {
        return None;
    }
    let mut valid = [0i64; MAX_QUALITY];
    let mut successes = 0usize;
    let mut variation = 0f64;
    let mut pairs = 0usize;
    let mut previous = -1;
    for &ms in samples {
        if ms >= 0 {
            valid[successes] = ms;
            successes += 1;
            if previous >= 0 {
                variation += (previous-ms).abs() as f64;
                pairs += 1;
            }
        }
        previous = ms;
    }
    if successes == 0 { return Some([f64::NAN, f64::NAN, 0.0, f64::NAN]); }
    // Only the upper median is needed, not a sorted copy of all probes.
    let (_,middle,_)=valid[..successes].select_nth_unstable(successes/2);
    let median = *middle as f64;
    let jitter = if pairs == 0 { f64::NAN } else { variation / pairs as f64 };
    let raw = 100.0 - median * 0.35 - (if jitter.is_nan() {0.0} else {jitter}) * 0.7
        - ((samples.len()-successes) * 12) as f64;
    // On this finite bounded input, Kotlin roundToInt is floor(raw + 0.5).
    // After clipping negative values to zero the cast is equivalent.
    let grade = (raw + 0.5).clamp(0.0, 100.0) as i32;
    Some([median, jitter, successes as f64, grade as f64])
}

// SAFETY: the C bridge supplies checked distinct local buffers and their sizes.
// No Android objects, network operations or retained references are involved.
#[no_mangle]
pub unsafe extern "C" fn speedtester_quality_summary(input:*const i64, len:usize, out:*mut f64) -> bool {
    if input.is_null() || out.is_null() || len > MAX_QUALITY { return false; }
    let Some(result) = quality_summary(unsafe { core::slice::from_raw_parts(input, len) }) else { return false; };
    unsafe { core::ptr::copy_nonoverlapping(result.as_ptr(), out, result.len()); }
    true
}

// Only Internet/Browsing endpoints arrive here: triples [attempts, responses,
// response latency or -1]. HTTP response codes are intentionally not used.
fn overall_quality(tcp_grade:i32, endpoints:&[i64]) -> Option<i32> {
    if !(-1..=100).contains(&tcp_grade) || endpoints.len()%3 != 0 || endpoints.len()/3 > MAX_QUALITY {return None;}
    let mut attempts=0i64;
    let mut responses=0i64;
    let mut timings=[0i64;MAX_QUALITY];
    let mut count=0usize;
    for e in endpoints.chunks_exact(3) {
        if !(0..=1000).contains(&e[0]) || !(0..=1000).contains(&e[1]) ||
            !(-1..=MAX_LATENCY_MS).contains(&e[2]) {return None;}
        attempts+=e[0]; responses+=e[1];
        if e[1]>0 && e[2]>=0 {timings[count]=e[2]; count+=1;}
    }
    if attempts==0 || responses==0 || count==0 {return Some(-2);}
    let reliability=100.0*responses.min(attempts) as f64 / attempts as f64;
    let (_,middle,_)=timings[..count].select_nth_unstable(count/2);
    let responsiveness=(100.0-(*middle-100).max(0) as f64 * 0.08).clamp(0.0,100.0);
    let score=if tcp_grade < 0 {
        (reliability*0.70+responsiveness*0.30+0.5).clamp(0.0,79.0)
    } else {
        (tcp_grade as f64*0.60+reliability*0.25+responsiveness*0.15+0.5).clamp(0.0,100.0)
    };
    Some(score as i32)
}
#[no_mangle]
pub unsafe extern "C" fn speedtester_overall_quality(tcp_grade:i32,input:*const i64,len:usize)->i32 {
    if input.is_null() || len > MAX_QUALITY*3 {return -1;}
    overall_quality(tcp_grade,unsafe {core::slice::from_raw_parts(input,len)}).unwrap_or(-1)
}

#[cfg(test)]
mod quality_tests {
    use super::*;
    #[test] fn jitter_never_bridges_failure() {
        let v=quality_summary(&[10,-1,100]).unwrap();
        assert_eq!(v[0],100.0);assert!(v[1].is_nan());assert_eq!(v[2],2.0);assert_eq!(v[3],53.0);
        let pair=quality_summary(&[10,14,-1,100,110]).unwrap();
        assert_eq!(pair[0],100.0);assert_eq!(pair[1],7.0);
    }
    #[test] fn no_invented_score_or_jitter() {
        for s in [&[][..],&[-1,-1][..]] {
            let v=quality_summary(s).unwrap();assert!(v[0].is_nan()&&v[1].is_nan()&&v[3].is_nan());assert_eq!(v[2],0.0);
        }
        assert!(quality_summary(&[-2]).is_none());
        assert!(quality_summary(&[i64::MAX]).is_none());
        assert!(quality_summary(&[1;MAX_QUALITY+1]).is_none());
    }
    #[test] fn selected_median_matches_sorted_reference(){
        let mut seed=17u64;
        for n in 0..=MAX_QUALITY {
            let values:Vec<i64>=(0..n).map(|_|{
                seed=seed.wrapping_mul(6364136223846793005).wrapping_add(1);
                if seed%5==0{-1}else{((seed>>32)%1000) as i64}
            }).collect();
            let mut sorted:Vec<_>=values.iter().copied().filter(|&x|x>=0).collect();
            sorted.sort_unstable();
            let actual=quality_summary(&values).unwrap();
            if sorted.is_empty(){assert!(actual[0].is_nan());}
            else{assert_eq!(actual[0],sorted[sorted.len()/2] as f64);}
            assert_eq!(actual[2],sorted.len() as f64);
        }
    }
    #[test] fn upper_median_and_clip() {
        assert_eq!(quality_summary(&[1,1]).unwrap()[3],100.0);
        let v=quality_summary(&[1,2,3,99]).unwrap();assert_eq!(v[0],3.0);assert_eq!(v[1],98.0/3.0);
        assert_eq!(quality_summary(&[99999]).unwrap()[3],0.0);
        assert_eq!(quality_summary(&[1;MAX_QUALITY]).unwrap()[2],MAX_QUALITY as f64);
    }
    #[test] fn overall_conservative_https_only_and_invalids() {
        assert_eq!(overall_quality(-1,&[1,1,10]),Some(79));
        assert_eq!(overall_quality(100,&[1,1,100]),Some(100));
        assert_eq!(overall_quality(100,&[2,1,100]),Some(88));
        assert_eq!(overall_quality(100,&[1,0,-1]),Some(-2));
        assert_eq!(overall_quality(100,&[1,1,-1]),Some(-2));
        assert_eq!(overall_quality(-1,&[]),Some(-2));
        assert_eq!(overall_quality(101,&[1,1,10]),None);
        assert_eq!(overall_quality(80,&[1,1]),None);
        assert_eq!(overall_quality(80,&[1,1,i64::MAX]),None);
    }
}

// One numeric-only Wi-Fi survey. SSID, BSSID and capabilities never cross FFI.
// Scores intentionally match the existing spectral overlap estimator (not a
// channel-width recommendation or actual measured throughput).
const MAX_WIFI_POINTS: usize = 1024;
const MAX_WIFI_CANDIDATES: usize = 15;
const WIFI_24: [i32;3] = [1,6,11];
const WIFI_5: [i32;8] = [36,40,44,48,149,153,157,161];
const WIFI_6: [i32;15] = [5,21,37,53,69,85,101,117,133,149,165,181,197,213,229];
fn wifi_candidates(band:i32)->Option<&'static [i32]> {
    match band {0=>Some(&WIFI_24),1=>Some(&WIFI_5),2=>Some(&WIFI_6),_=>None}
}
fn wifi_band(freq:i32)->i32 {
    match freq {2400..=2500=>0,4900..=5924=>1,5925..=7125=>2,_=>-1}
}
fn wifi_channel(freq:i32)->i32 {
    match freq {2484=>14,2412..=2472=>(freq-2407)/5,4900..=5924=>(freq-5000)/5,
        5935=>2,5955..=7115=>(freq-5950)/5,_=>0}
}
fn wifi_center(channel:i32,band:i32)->i32 {
    match band {0=>if channel==14 {2484}else{2407+channel*5},1=>5000+channel*5,
        _=>if channel==2{5935}else{5950+channel*5}}
}
// Output [best candidate index (-1 when no band seen), congestion/count pairs].
// Traverse APs once, calculating width/strength once per AP; each candidate
// receives precisely the same ordered sum as the Kotlin per-candidate loop.
fn wifi_survey(band:i32,points:&[i32],out:&mut [f64])->Option<usize>{
    let channels=wifi_candidates(band)?;
    if points.len()%3 != 0 || points.len()/3 > MAX_WIFI_POINTS ||
        out.len()!=1+2*MAX_WIFI_CANDIDATES {return None;}
    if points.chunks_exact(3).any(|p| !(0..=100_000).contains(&p[0]) || !( -1000..=1000).contains(&p[1])) {return None;}
    out.fill(0.0);
    let mut seen_band=false;
    let mut centers=[0;MAX_WIFI_CANDIDATES];
    for (i,&ch) in channels.iter().enumerate(){centers[i]=wifi_center(ch,band);}
    for p in points.chunks_exact(3) {
        let freq=p[0];
        if wifi_band(freq)!=band {continue;}
        seen_band=true;
        if wifi_channel(freq)<=0 {continue;}
        let overlap_width=20+p[2].clamp(20,320);
        let half=overlap_width as f64/2.0;
        let strength=(p[1]+100).clamp(5,75) as f64/75.0;
        let weight=strength*strength;
        // Candidate centers are ascending. Skip disjoint channels using
        // exact integer bounds; stop when every later channel is disjoint.
        for (i,&center) in centers[..channels.len()].iter().enumerate() {
            let delta=2*(center-freq);
            if delta<=-overlap_width {continue;}
            if delta>=overlap_width {break;}
            let sep=(center-freq).abs() as f64;
            let proximity=(1.0-sep/half).clamp(0.0,1.0);
            if proximity>0.0 {out[1+2*i]+=weight*proximity;out[2+2*i]+=1.0;}
        }
    }
    let mut best=0usize;
    for i in 1..channels.len() {
        if out[1+2*i] < out[1+2*best] {best=i;}
    }
    out[0]=if seen_band{best as f64}else{-1.0};
    Some(1+2*channels.len())
}

/// SAFETY: C supplies separate bounded local arrays and output capacity;
/// no input/output ownership is retained across calls.
#[no_mangle]
pub unsafe extern "C" fn speedtester_wifi_survey(band:i32,input:*const i32,len:usize,out:*mut f64,m:usize)->i32{
    if input.is_null()||out.is_null()||len>MAX_WIFI_POINTS*3||m!=1+2*MAX_WIFI_CANDIDATES{return -1;}
    wifi_survey(band,unsafe{core::slice::from_raw_parts(input,len)},unsafe{core::slice::from_raw_parts_mut(out,m)})
        .map_or(-1, |n| n as i32)
}
#[cfg(test)]
mod wifi_tests{
    use super::*;
    #[test]fn neighboring_5ghz_channels_do_not_overlap_at_20mhz(){
        let mut out=[0.0;31];assert_eq!(wifi_survey(1,&[5180,-25,20],&mut out),Some(17));
        assert_eq!(out[0],1.0);assert_eq!(&out[1..5],&[1.0,1.0,0.0,0.0]);
    }
    #[test]fn wide_channels_and_weak_wifi_are_distinct(){
        let mut out=[0.0;31];wifi_survey(0,&[2412,-80,40,2462,-25,20,5955,-25,320],&mut out).unwrap();
        assert_eq!(out[0],1.0);assert_eq!(out[2],1.0);assert_eq!(out[4],1.0);assert_eq!(out[6],1.0);
        assert!(out[1]<out[5]&&out[3]<out[1]);
    }
    #[test]fn no_band_is_unavailable_invalid_channel_preserves_legacy_fallback(){
        let mut out=[0.0;31];wifi_survey(2,&[5180,-20,20],&mut out).unwrap();assert_eq!(out[0],-1.0);
        wifi_survey(2,&[5925,-20,20],&mut out).unwrap();assert_eq!(out[0],0.0);
        assert!(out[1..].iter().all(|&v| v==0.0));
    }
    #[test]fn overlap_pruning_matches_unpruned_reference(){
        let mut seed=9u64;
        let mut points=Vec::new();
        for i in 0..MAX_WIFI_POINTS {
            seed=seed.wrapping_mul(6364136223846793005).wrapping_add(1);
            let freq=match i%3{0=>2400+(seed%101) as i32,1=>4900+(seed%1025) as i32,_=>5925+(seed%1201) as i32};
            points.extend([freq,-100+((seed>>32)%101) as i32,[20,40,80,160,320][i%5]]);
        }
        for band in 0..=2 {
            let channels=wifi_candidates(band).unwrap();
            let mut expected=[0.0;31];let mut actual=[0.0;31];
            for (i,&channel) in channels.iter().enumerate(){
                for p in points.chunks_exact(3){
                    if wifi_band(p[0])!=band||wifi_channel(p[0])<=0{continue;}
                    let half=(20.0+p[2].clamp(20,320) as f64)/2.0;
                    let strength=(p[1]+100).clamp(5,75) as f64/75.0;
                    let sep=(wifi_center(channel,band)-p[0]).abs() as f64;
                    let proximity=(1.0-sep/half).clamp(0.0,1.0);
                    if proximity>0.0 {expected[1+2*i]+=strength*strength*proximity;expected[2+2*i]+=1.0;}
                }
            }
            let mut best=0;
            for i in 1..channels.len(){if expected[1+2*i]<expected[1+2*best]{best=i;}}
            expected[0]=best as f64;
            assert_eq!(wifi_survey(band,&points,&mut actual),Some(1+2*channels.len()));
            assert_eq!(actual,expected);
        }
    }
    #[test]fn bounds_invalid_band_and_malformed_inputs_are_rejected(){
        let mut out=[0.0;31];
        assert_eq!(wifi_survey(3,&[],&mut out),None);
        assert_eq!(wifi_survey(0,&[1,2],&mut out),None);
        assert_eq!(wifi_survey(0,&[2412,i32::MAX,20],&mut out),None);
        assert_eq!(wifi_survey(0,&[0;3075],&mut out),None);
        assert_eq!(wifi_survey(0,&[],&mut out[..30]),None);
    }
}

// Local diagnostic history: bounded numeric records only (no SSIDs, servers
// or dates enter FFI). One array per result, not repeated median allocations.
const HISTORY_LIMIT: usize = 20;
fn history_median(values: &mut [f64]) -> f64 {
    for i in 1..values.len() {
        let v=values[i]; let mut j=i;
        while j>0 && values[j-1]>v {values[j]=values[j-1];j-=1;}
        values[j]=v;
    }
    let m=values.len()/2;
    if values.len()%2==0 {(values[m-1]+values[m])/2.0}else{values[m]}
}
fn historical_usual(values: &mut [f64]) -> (f64,f64) {
    if values.len()<3{return (f64::NAN,f64::NAN);}
    let median=history_median(values);
    for v in values.iter_mut(){*v=(*v-median).abs();}
    (median,1.4826*history_median(values))
}
// Rows: down, up, signal (0 unknown), hour (-1 unknown), band (0 unknown,
// 1 other, 2 2.4GHz), same server (0/1). Last three summary values are
// numeric cause code, usual signal, and number of positive downloads.
fn history_insight(input:&[f64], signal:i32, hour:i32, slow_band:bool)->Option<[f64;7]> {
    if input.len()%6!=0 || input.len()>HISTORY_LIMIT*6 ||
        !(-126..=0).contains(&signal)||!(-1..=23).contains(&hour){return None;}
    let mut down=[0.;HISTORY_LIMIT];let mut up=down;let mut signals=down;
    let mut near=down;let mut far=down;
    let (mut d,mut u,mut s,mut n,mut f,mut bands,mut slow,mut matches)=(0,0,0,0,0,0,0,0);
    for r in input.chunks_exact(6){
        if r.iter().any(|v| !v.is_finite())||r[0].abs()>1e9||r[1].abs()>1e9 ||
            r[2]< -126.0||r[2]>0.0||r[2]!=(r[2] as i32) as f64 ||
            r[3]< -1.0||r[3]>23.0||r[3]!=(r[3] as i32) as f64 ||
            ![0.0,1.0,2.0].contains(&r[4])||![0.0,1.0].contains(&r[5]){return None;}
        if r[0]>0.0{down[d]=r[0];d+=1;
            if hour>=0&&r[3]>=0.0{
                let diff=(hour-r[3] as i32).abs();
                if diff.min(24-diff)<=2 {near[n]=r[0];n+=1;} else {far[f]=r[0];f+=1;}
            }
        }
        if r[1]>0.0{up[u]=r[1];u+=1;}
        if r[2]<0.0{signals[s]=r[2];s+=1;}
        if r[4]>0.0{bands+=1;if r[4]==2.0{slow+=1;}}
        if r[5]==1.0{matches+=1;}
    }
    let signal_median=if s>=3{history_median(&mut signals[..s])}else{0.0};
    // Kotlin roundToInt rounds ties toward +infinity, including negative dBm.
    let signal_usual=if signal_median<0.0{(signal_median+0.5) as i32-
        if signal_median+0.5<(signal_median+0.5) as i32 as f64{1}else{0}}else{0};
    let cause=if signal<0&&signal_usual<0&&signal<=-67&&signal_usual-signal>=8{1}
        else if slow_band&&bands>=3&&slow*2<bands{2}
        else if input.len()/6>=3&&matches==0{3}
        else if n>=3&&f>=3&&history_median(&mut near[..n])<history_median(&mut far[..f])*0.75{4}
        else{0};
    let a=historical_usual(&mut down[..d]);let b=historical_usual(&mut up[..u]);
    Some([a.0,a.1,b.0,b.1,cause as f64,signal_usual as f64,d as f64])
}
// SAFETY: C provides disjoint bounded stack arrays; no references escape.
#[no_mangle]
pub unsafe extern "C" fn speedtester_history_insight(input:*const f64,len:usize,signal:i32,hour:i32,slow_band:bool,out:*mut f64)->bool{
    if input.is_null()||out.is_null()||len>HISTORY_LIMIT*6{return false;}
    let Some(summary)=history_insight(unsafe{core::slice::from_raw_parts(input,len)},signal,hour,slow_band)else{return false;};
    unsafe{core::ptr::copy_nonoverlapping(summary.as_ptr(),out,7);}true
}
#[cfg(test)]
mod history_tests{
    use super::*;
    #[test] fn priority_and_robust_baseline(){
        let rows=[100.,20.,-53.,22.,1.,1., 110.,30.,-54.,23.,1.,1., 90.,10.,-55.,0.,1.,1.,900.,40.,-54.,1.,1.,1.];
        let r=history_insight(&rows,-72,0,true).unwrap();
        assert_eq!(r[0],105.); assert_eq!(r[4],1.);assert_eq!(r[5],-54.);
        assert_eq!(history_insight(&rows,-55,0,true).unwrap()[4],2.);
        assert_eq!(history_insight(&[],0,-1,false).unwrap()[6],0.);
    }
    #[test] fn midnight_congestion_and_missing_counts(){
        let rows=[20.,0.,0.,23.,0.,1.,22.,0.,0.,0.,0.,1.,19.,0.,0.,1.,0.,1.,
                  80.,1.,0.,10.,0.,1.,81.,1.,0.,11.,0.,1.,82.,1.,0.,12.,0.,1.];
        let r=history_insight(&rows,0,0,false).unwrap();assert_eq!(r[4],4.);
        assert_eq!(r[2],1.);
        let r=history_insight(&rows[..12],0,-1,false).unwrap();
        assert!(r[0].is_nan());assert!(r[2].is_nan());
    }
    #[test] fn malformed_input_fails_closed(){
        assert!(history_insight(&[0.;121],0,-1,false).is_none());
        assert!(history_insight(&[100.,20.,-70.5,0.,1.,1.],0,-1,false).is_none());
        assert!(history_insight(&[f64::NAN,20.,0.,0.,1.,1.],0,1,false).is_none());
        assert!(history_insight(&[],1,0,false).is_none());
    }
}

// Complete bounded latency/session metrics; no endpoints or user identifiers cross JNI.
fn latency_metrics(samples: &[i64]) -> Option<[f64;4]> {
    if samples.len()>256 || samples.iter().any(|&v| !(-1..=86_400_000).contains(&v)) {return None;}
    let mut sorted=[0i64;256]; let mut n=0; let mut sum=0i64; let mut variation=0i64; let mut previous:Option<i64>=None;
    for &v in samples {
        if v<0 {continue;}
        sorted[n]=v; n+=1; sum+=v;
        if let Some(p)=previous {variation+=(v-p).abs();}
        previous=Some(v);
    }
    let median=if n<2 {-1} else {
        let (lower,middle,_)=sorted[..n].select_nth_unstable(n/2);
        if n%2==1 {*middle} else {
            let low=*lower.iter().max()?;
            low+(*middle-low)/2
        }
    };
    let mean=if n==0 {-1} else {sum/n as i64};
    Some([median as f64,mean as f64,if n<2 {0.0} else {variation as f64/(n-1) as f64},n as f64])
}
#[no_mangle]
pub unsafe extern "C" fn speedtester_latency_metrics(input:*const i64,len:usize,out:*mut f64)->bool {
    if input.is_null() || out.is_null() || len>256{return false;}
    // SAFETY: checked JNI owns bounded input and four writable output doubles.
    let Some(metrics)=latency_metrics(unsafe{core::slice::from_raw_parts(input,len)}) else{return false;};
    unsafe{core::ptr::copy_nonoverlapping(metrics.as_ptr(),out,4)};true
}
// Stateless ownership of a bounded rolling gauge buffer. Caller owns storage and
// can recover the exact same samples for the Kotlin fallback. No native handles.
fn gauge_update(state:&mut [i64],now:i64,total:i64,window:i64)->Option<f32>{
    if state.len()!=129||window<=0{return None;}
    let n=usize::try_from(state[0]).ok()?;
    if !(1..=64).contains(&n){return None;}
    for i in 0..n {
        if state[2+2*i]<0 || i>0 && (state[1+2*i].checked_sub(state[1+2*(i-1)])?<=0 || state[2+2*i]<state[2+2*(i-1)]) {return None;}
    }
    let append=now.checked_sub(state[1+2*(n-1)])?>0;
    if append && n==64{return None;}
    let next=n+usize::from(append);
    let appended_bytes=total.max(state[2+2*(n-1)]);
    // Treat the proposed sample as a virtual final row. Do not mutate caller
    // storage until all checked arithmetic and rate validation have succeeded.
    let timestamp=|i:usize| if append&&i==n {now}else{state[1+2*i]};
    let amount=|i:usize| if append&&i==n {appended_bytes}else{state[2+2*i]};
    let latest=next-1;
    let mut start=0;
    while next-start>2 && timestamp(latest).checked_sub(timestamp(start+1))?>=window{start+=1;}
    let elapsed=timestamp(latest).checked_sub(timestamp(start))?;
    let moved=amount(latest).checked_sub(amount(start))?;
    let rate=if elapsed<=0{0.0}else if elapsed<=window{moved as f64*8000.0/elapsed as f64}else{
        let delta=timestamp(start+1).checked_sub(timestamp(start))?;
        let expired=(elapsed-window) as f64/delta as f64;
        (moved as f64-(amount(start+1)-amount(start)) as f64*expired)*8000.0/window as f64
    };
    let r=rate as f32;
    if !r.is_finite()||r<0.0{return None;}
    // Compact only the retained original rows, then append the validated row.
    // The caller's trailing unused slots retain exactly their prior contents.
    if start!=0 {state.copy_within(1+2*start..1+2*n,1);}
    let count=next-start;
    if append {
        state[1+2*(count-1)]=now;
        state[2+2*(count-1)]=appended_bytes;
    }
    state[0]=count as i64;
    Some(r)
}
#[no_mangle]
pub unsafe extern "C" fn speedtester_gauge_update(state:*mut i64,len:usize,now:i64,total:i64,window:i64)->f32{
    if state.is_null()||len!=129{return f32::NAN;}
    // SAFETY: JNI copies the bounded numeric array into exclusive local storage.
    gauge_update(unsafe{core::slice::from_raw_parts_mut(state,len)},now,total,window).unwrap_or(f32::NAN)
}
// HTTP request-size policy only; actual requests, cancellation, response validation,
// atomic per-phase ceiling and network permissions remain managed.
const UPLOAD_MIN:i32=256*1024;
const UPLOAD_MAX:i32=2*1024*1024;
#[no_mangle]
pub extern "C" fn speedtester_upload_policy(kind:i32,previous:i32,nanos:i64,last_accepted:i32)->i32{
    match kind {
        0=>{let c=previous.clamp(UPLOAD_MIN,UPLOAD_MAX);if nanos<=0{return c;}
            (c as f64*300_000_000.0/nanos as f64).clamp(c as f64/2.0,c as f64*2.0).clamp(UPLOAD_MIN as f64,UPLOAD_MAX as f64) as i32},
        1=>if nanos<1_000_000_000 {UPLOAD_MIN}else{previous.clamp(UPLOAD_MIN,UPLOAD_MAX)},
        2 if (UPLOAD_MIN+1..=UPLOAD_MAX).contains(&previous)=>if (UPLOAD_MIN..previous).contains(&last_accepted){last_accepted}else{(previous/2).max(UPLOAD_MIN)},
        _=>-1
    }
}
#[cfg(test)]
mod session_tests {
    use super::*;
    #[test] fn selected_latency_and_endpoint_medians_match_sorted_reference(){
        let mut seed=29u64;
        for n in 0..=256 {
            let samples:Vec<i64>=(0..n).map(|i|{
                seed=seed.wrapping_mul(6364136223846793005).wrapping_add(1);
                if i%7==0 {-1} else {((seed>>32)%86_400_001) as i64}
            }).collect();
            let mut sorted:Vec<_>=samples.iter().copied().filter(|&x|x>=0).collect();
            sorted.sort_unstable();
            let k=sorted.len();
            let median=if k<2 {-1} else if k%2==1 {sorted[k/2]} else {sorted[k/2-1]+(sorted[k/2]-sorted[k/2-1])/2};
            assert_eq!(latency_metrics(&samples).unwrap()[0],median as f64);
        }
        for n in 1..=MAX_QUALITY {
            let mut timings:Vec<i64>=(0..n).map(|i| ((i*7919)%9999) as i64).collect();
            let endpoints:Vec<i64>=timings.iter().flat_map(|&t|[1,1,t]).collect();
            timings.sort_unstable();
            let responsiveness=(100.0-(timings[n/2]-100).max(0) as f64*0.08).clamp(0.0,100.0);
            let expected=(80.0*0.60+100.0*0.25+responsiveness*0.15+0.5).clamp(0.0,100.0) as i32;
            assert_eq!(overall_quality(80,&endpoints),Some(expected));
        }
    }
    #[test] fn latency_missing_and_even_median(){
        assert_eq!(latency_metrics(&[]),Some([-1.0,-1.0,0.0,0.0]));
        assert_eq!(latency_metrics(&[20,-1,10,40,30]),Some([25.0,25.0,50.0/3.0,4.0]));
        assert_eq!(latency_metrics(&[8]),Some([-1.0,8.0,0.0,1.0]));
        assert!(latency_metrics(&[-2]).is_none());assert!(latency_metrics(&[i64::MAX]).is_none());
        assert!(latency_metrics(&[1;257]).is_none());
    }
    fn gauge_reference(state:&mut [i64],now:i64,total:i64,window:i64)->Option<f32>{
        if state.len()!=129||window<=0{return None;}
        let n=usize::try_from(state[0]).ok()?;
        if !(1..=64).contains(&n){return None;}
        for i in 0..n {
            if state[2+2*i]<0 || i>0 && (state[1+2*i].checked_sub(state[1+2*(i-1)])?<=0 || state[2+2*i]<state[2+2*(i-1)]) {return None;}
        }
        let mut next=n;
        let mut temp=[0i64;129];temp[..1+2*n].copy_from_slice(&state[..1+2*n]);
        if now.checked_sub(temp[1+2*(n-1)])?>0 {
            if n==64{return None;}
            temp[1+2*n]=now;temp[2+2*n]=total.max(temp[2+2*(n-1)]);next+=1;
        }
        let latest=1+2*(next-1);
        let mut start=0;
        while next-start>2 && temp[latest].checked_sub(temp[1+2*(start+1)])?>=window{start+=1;}
        let baseline=1+2*start;
        let elapsed=temp[latest].checked_sub(temp[baseline])?;
        let moved=temp[latest+1].checked_sub(temp[baseline+1])?;
        let rate=if elapsed<=0{0.0}else if elapsed<=window{moved as f64*8000.0/elapsed as f64}else{
            let delta=temp[baseline+2].checked_sub(temp[baseline])?;
            let expired=(elapsed-window) as f64/delta as f64;
            (moved as f64-(temp[baseline+3]-temp[baseline+1]) as f64*expired)*8000.0/window as f64
        };
        let r=rate as f32;
        if !r.is_finite()||r<0.0{return None;}
        let count=next-start;
        state[0]=count as i64;
        state[1..1+2*count].copy_from_slice(&temp[baseline..baseline+2*count]);
        Some(r)
    }
        #[test] fn gauge_in_place_matches_original_state_and_rate(){
        let mut seed=7u64;
        for window in [1,750_000_000, i64::MAX] {
            let mut a=[-123i64;129];a[0]=1;a[1]=0;a[2]=0;
            let mut b=a;
            let mut now=0i64;let mut bytes=0i64;
            for i in 0..512 {
                seed=seed.wrapping_mul(6364136223846793005).wrapping_add(1);
                now+=((seed>>32)%100_000_001) as i64;
                bytes+=((seed>>16)%1_000_000) as i64;
                let t=if i%31==0{i64::MIN}else if i%11==0{now-300_000_000}else{now};
                let total=if i%13==0{-1}else{bytes};
                let before=b;
                let expected=gauge_reference(&mut a,t,total,window).map(f32::to_bits);
                let actual=gauge_update(&mut b,t,total,window).map(f32::to_bits);
                assert_eq!(actual,expected,"window={window} sample={i}");
                assert_eq!(a,b);
                if actual.is_none(){assert_eq!(b,before);}
            }
        }
        let mut state=[0i64;129];state[0]=2;state[1]=i64::MIN;state[3]=i64::MAX;
        let before=state;
        assert!(gauge_update(&mut state,0,0,1).is_none());
        assert_eq!(state,before);
    }
    #[test] fn scoring_and_upload_boundaries(){
        let mut s=[0;129];s[0]=1;
        assert_eq!(gauge_update(&mut s,500_000_000,500_000,750_000_000),Some(8.0));
        assert_eq!(gauge_update(&mut s,1_000_000_000,1_000_000,750_000_000),Some(8.0));
        let prior=s;
        assert!(gauge_update(&mut s,i64::MIN,0,750_000_000).is_none());
        assert_eq!(s,prior);
        assert_eq!(speedtester_upload_policy(0,UPLOAD_MIN,1,0),UPLOAD_MIN*2);
        assert_eq!(speedtester_upload_policy(0,UPLOAD_MAX,i64::MAX,0),UPLOAD_MAX/2);
        assert_eq!(speedtester_upload_policy(1,UPLOAD_MAX,999_999_999,0),UPLOAD_MIN);
        assert_eq!(speedtester_upload_policy(2,UPLOAD_MAX,0,UPLOAD_MIN),UPLOAD_MIN);
        assert_eq!(speedtester_upload_policy(2,UPLOAD_MIN,0,0),-1);
        assert_eq!(speedtester_upload_policy(3,0,0,0),-1);
    }
}


// Local server-history policy. Each candidate receives the first ten positive
// historical downloads, zero padded. Only numbers cross JNI, no SSID or host.
fn choose_server(latencies:&[i64], history:&[f64])->Option<i32>{
    if latencies.is_empty() || latencies.len()>256 || history.len()!=latencies.len()*10 ||
        latencies.iter().any(|&v|v< -1) ||
        history.iter().any(|v| !v.is_finite() || *v<0.0 || *v>1e9) {return None;}
    let mut quickest:Option<usize>=None;
    let mut proven:Option<(usize,f64)>=None;
    for (i,&latency) in latencies.iter().enumerate(){
        if latency<0 {continue;}
        if quickest.map_or(true,|j|latency<latencies[j]){quickest=Some(i);}
        let mut values=[0.0;10];let mut n=0;
        for &v in &history[10*i..10*i+10]{
            if v>0.0{values[n]=v;n+=1;}
        }
        if n<2 {continue;}
        // Bounded insertion sort; same upper median as the managed policy.
        for k in 1..n {let v=values[k];let mut j=k;
            while j>0&&values[j-1]>v{values[j]=values[j-1];j-=1;}
            values[j]=v;
        }
        let median=values[n/2];
        if proven.map_or(true,|(_,best)|median>best){proven=Some((i,median));}
    }
    Some(proven.map(|(i,_)|i).or(quickest).unwrap_or(0) as i32)
}

/// SAFETY: JNI owns two disjoint initialized numeric buffers for this call.
#[no_mangle]
pub unsafe extern "C" fn speedtester_choose_server(latencies:*const i64,n:usize,history:*const f64,m:usize)->i32{
    if latencies.is_null()||history.is_null()||n==0||n>256||m!=n*10{return -1;}
    choose_server(unsafe{core::slice::from_raw_parts(latencies,n)},
        unsafe{core::slice::from_raw_parts(history,m)}).unwrap_or(-1)
}

// Data estimate uses the same upper median and rounding to ten MB.
// Unexpected inputs defer to the managed implementation.
fn estimate_data(rows:&[f64],short:bool)->Option<i32>{
    if rows.is_empty()||rows.len()>20||rows.len()%2!=0{return None;}
    let mut estimates=[0.0;10];let n=rows.len()/2;
    let seconds=if short{8.0}else{12.0};
    for (i,r) in rows.chunks_exact(2).enumerate(){
        if !r[0].is_finite()||!r[1].is_finite()||r[0]<=0.0||r[0]>1e8||r[1]<0.0||r[1]>1e8{return None;}
        estimates[i]=(r[0]+r[1])*seconds/8.0;
    }
    for i in 1..n {let v=estimates[i];let mut j=i;
        while j>0&&estimates[j-1]>v{estimates[j]=estimates[j-1];j-=1;}
        estimates[j]=v;
    }
    let value=estimates[n/2]/10.0;
    let base=value as i32;
    let rounded=base+if value-base as f64>=0.5{1}else{0};
    rounded.max(1).checked_mul(10)
}

/// SAFETY: JNI provides a bounded read-only initialized array.
#[no_mangle]
pub unsafe extern "C" fn speedtester_estimate_data(rows:*const f64,n:usize,short:bool)->i32{
    if rows.is_null()||n==0||n>20||n%2!=0{return -1;}
    estimate_data(unsafe{core::slice::from_raw_parts(rows,n)},short).unwrap_or(-1)
}

#[cfg(test)]
mod choice_tests{
    use super::*;
    #[test]fn proven_upper_median_and_first_tie_win(){
        let mut a=[0.0;30];a[0]=60.;a[1]=62.;a[10]=100.;a[11]=120.;a[20]=500.;a[21]=500.;
        assert_eq!(choose_server(&[3,9,-1],&a),Some(1));
        a[11]=62.;a[10]=61.;
        assert_eq!(choose_server(&[3,9,-1],&a),Some(0));
        assert_eq!(choose_server(&[-1,9,2],&[0.;30]),Some(2));
        assert_eq!(choose_server(&[-1,-1,-1],&a),Some(0));
        assert!(choose_server(&[1],&[f64::NAN;10]).is_none());
        assert!(choose_server(&[1],&[0.;9]).is_none());
    }
    #[test]fn metered_estimate_rounding_and_bounds(){
        assert_eq!(estimate_data(&[60.,20.],false),Some(120));
        assert_eq!(estimate_data(&[60.,20.],true),Some(80));
        assert_eq!(estimate_data(&[1.,0.],true),Some(10));
        assert_eq!(estimate_data(&[15.,0.],true),Some(20));
        assert_eq!(estimate_data(&[1.,0.,25.,0.],true),Some(30));
        assert_eq!(estimate_data(&[1.,-1.],true),None);
        assert_eq!(estimate_data(&[f64::INFINITY,0.],true),None);
    }
}


// Filter and order access points with the same stable RSSI tie break as
// Kotlin. Only frequency, signal and source indices enter this kernel.
fn wifi_order(band:i32,points:&[i32],out:&mut [i32])->Option<usize>{
    wifi_candidates(band)?;
    if points.len()%2!=0 || points.len()/2>MAX_WIFI_POINTS || out.len()<points.len()/2{return None;}
    let mut count=0;
    for (i,p) in points.chunks_exact(2).enumerate(){
        if wifi_band(p[0])==band && wifi_channel(p[0])>0{
            out[count]=i as i32;count+=1;
        }
    }
    // Explicit original-index tie break gives stable ordering without heap allocation.
    out[..count].sort_unstable_by(|a,b|{
        points[*b as usize*2+1].cmp(&points[*a as usize*2+1]).then_with(||a.cmp(b))
    });
    Some(count)
}

/// SAFETY: JNI supplies disjoint initialized bounded input and writable output.
#[no_mangle]
pub unsafe extern "C" fn speedtester_wifi_order(band:i32,input:*const i32,len:usize,out:*mut i32,m:usize)->i32{
    if input.is_null()||out.is_null()||!input.is_aligned()||!out.is_aligned()||
        len>MAX_WIFI_POINTS*2||len%2!=0||m!=len/2{return -1;}
    wifi_order(band,unsafe{core::slice::from_raw_parts(input,len)},
        unsafe{core::slice::from_raw_parts_mut(out,m)}).map_or(-1,|n|n as i32)
}
#[cfg(test)]
mod wifi_order_tests{
    use super::*;
    #[test]fn stable_signal_order_and_band_filter(){
        let p=[2412,-60,5180,-10,2437,-30,2462,-30,2400,-1,2484,i32::MIN,2500,i32::MAX];
        let mut out=[0;7];
        assert_eq!(wifi_order(0,&p,&mut out),Some(4));
        assert_eq!(&out[..4],&[2,3,0,5]);
        assert_eq!(wifi_order(1,&p,&mut out),Some(1));
        assert_eq!(out[0],1);
        assert_eq!(wifi_order(2,&p,&mut out),Some(0));
    }
    #[test]fn bounds_and_full_capacity(){
        let p=[2412,-50].repeat(MAX_WIFI_POINTS);
        let mut out=[0;MAX_WIFI_POINTS];
        assert_eq!(wifi_order(0,&p,&mut out),Some(MAX_WIFI_POINTS));
        assert!(out.iter().enumerate().all(|(i,&v)|i==v as usize));
        assert_eq!(wifi_order(0,&p,&mut out[..1023]),None);
        assert_eq!(wifi_order(3,&[],&mut out),None);
        assert_eq!(wifi_order(0,&[2412],&mut out),None);
        assert_eq!(wifi_order(0,&[0;2050],&mut out),None);
    }
}
