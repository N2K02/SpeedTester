"""Measure packaged native code and enforce the small, universal Rust payload."""
import argparse
import json
import struct
from pathlib import Path
from zipfile import ZipFile

ABIS = {"arm64-v8a", "armeabi-v7a", "x86_64", "x86"}
NAME = "libspeedtester_throughput.so"
MAX_ABI_BYTES = 512 * 1024
ARNE_NAME = "libn2k02_network_jni.so"
MAX_ARNE_ABI_BYTES = 8 * 1024 * 1024


def verify_elf_page_loads(data):
    """A 16 KiB-aligned ELF load table, separate from APK zip alignment."""
    if len(data) < 64 or data[:4] != b'\x7fELF' or data[5] != 1:
        raise ValueError("Expected little-endian Android ELF")
    if data[4] == 1:
        phoff, entsize, num = struct.unpack_from('<I10xHH', data, 28)
        fields = (32, '<IIIIIIII')
    elif data[4] == 2:
        phoff, entsize, num = struct.unpack_from('<Q14xHH', data, 32)
        fields = (56, '<IIQQQQQQ')
    else:
        raise ValueError("Unknown ELF class")
    if entsize != fields[0] or not num or num > 128 or phoff + entsize * num > len(data):
        raise ValueError("Invalid ELF program header table")
    loads = 0
    for i in range(num):
        row = struct.unpack_from(fields[1], data, phoff + i * entsize)
        if row[0] != 1:
            continue
        loads += 1
        offset, addr = (row[1], row[2]) if data[4] == 1 else (row[2], row[3])
        if row[-1] < 16384 or (addr - offset) % 16384:
            raise ValueError("ARNE ELF PT_LOAD is not 16 KiB aligned")
    if not loads:
        raise ValueError("ELF has no PT_LOAD entries")


def arne_sizes(archive):
    files = [i for i in archive.infolist() if i.filename.startswith('lib/') and i.filename.endswith('/' + ARNE_NAME)]
    expected = {f'lib/{abi}/{ARNE_NAME}' for abi in ABIS}
    if len(files) != len(expected) or {i.filename for i in files} != expected:
        raise ValueError("ARNE JNI must be present exactly once per Android ABI")
    result = {}
    for item in files:
        if not 0 < item.file_size <= MAX_ARNE_ABI_BYTES:
            raise ValueError("ARNE ABI outside bounded package size")
        verify_elf_page_loads(archive.read(item))
        result[item.filename] = {"raw_bytes": item.file_size, "zip_bytes": item.compress_size}
    return result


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
        arne = arne_sizes(archive)
    return {
        "apk_bytes": apk.stat().st_size,
        "rust_total_raw_bytes": sum(x["raw_bytes"] for x in native.values()),
        "rust_total_zip_bytes": sum(x["zip_bytes"] for x in native.values()),
        "rust_abis": native,
        "arne_abis": arne,
        "arne_total_raw_bytes": sum(x["raw_bytes"] for x in arne.values()),
        "arne_total_zip_bytes": sum(x["zip_bytes"] for x in arne.values()),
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
