# Release notes

## Experimental
<!-- Compared with: experimental-pr-69-run-483 -->

- Improved: Rust rolling speed gauge validates a proposed sample before compacting retained samples directly, without a second temporary buffer.
- Added: Regression tests for exact gauge rates, state, clock bounds and rejected samples.

## Stable
<!-- Compared with: v11.0 -->

- Added: Optional separate Wi-Fi, mobile and combined-link tests with explicit consent.
- Improved: Native throughput, rolling speed, latency, Wi-Fi analysis and historical insights.
- Improved: Upload sizing respects server request limits without counting unaccepted data.
- Changed: Home, Quality, Wi-Fi and Settings use a consistent charcoal dark design.
- Improved: Bounded APK update metadata processing with the shared updater.
- Improved: Adaptive Android system control colors and verified manual updates.
