"""Measure packaged native code and enforce the small, universal Rust payload."""
import argparse
import json
from pathlib import Path
from zipfile import ZipFile

ABIS = {"arm64-v8a", "armeabi-v7a", "x86_64", "x86"}
NAME = "libspeedtester_throughput.so"
MAX_ABI_BYTES = 512 * 1024


def native_sizes(archive):
    files = [i for i in archive.infolist() if i.filename.startswith("lib/")
             and i.filename.endswith("/" + NAME)]
    expected = {f"lib/{abi}/{NAME}" for abi in ABIS}
    if len(files) != len(expected) or {i.filename for i in files} != expected:
        raise ValueError("Rust JNI library must be present exactly once for all four Android ABIs")
    result = {}
    for item in files:
        if not 0 < item.file_size <= MAX_ABI_BYTES:
            raise ValueError(f"{item.filename}: unexpected size {item.file_size}; bounded no_std ABI budget exceeded")
        result[item.filename] = {"raw_bytes": item.file_size, "zip_bytes": item.compress_size}
    return result


def measure(apk):
    with ZipFile(apk) as archive:
        native = native_sizes(archive)
    return {
        "apk_bytes": apk.stat().st_size,
        "rust_total_raw_bytes": sum(x["raw_bytes"] for x in native.values()),
        "rust_total_zip_bytes": sum(x["zip_bytes"] for x in native.values()),
        "rust_abis": native,
    }


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("apk", type=Path)
    parser.add_argument("--out", type=Path)
    options = parser.parse_args()
    report = json.dumps(measure(options.apk), indent=2, sort_keys=True)
    print(report)
    if options.out:
        options.out.write_text(report + "\n")
