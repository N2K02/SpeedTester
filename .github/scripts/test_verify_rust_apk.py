"""Synthetic archives establish that package/size guards fail closed."""
import io
import struct
import unittest
import warnings
from zipfile import ZipFile, ZIP_DEFLATED

from verify_rust_apk import native_sizes, arne_sizes, verify_elf_page_loads, ARNE_NAME, ABIS, NAME, MAX_ABI_BYTES


def check(abis, size=200, duplicate=False):
    data = io.BytesIO()
    with ZipFile(data, "w", ZIP_DEFLATED) as archive:
        for abi in abis:
            archive.writestr(f"lib/{abi}/{NAME}", bytes(size))
        if duplicate:
            with warnings.catch_warnings():
                warnings.simplefilter("ignore")
                archive.writestr(f"lib/arm64-v8a/{NAME}", b"x")
    with ZipFile(data) as archive:
        return native_sizes(archive)


class ApkNativeGuard(unittest.TestCase):
    def test_all_abis_and_compressed_sizes(self):
        result = check(ABIS)
        self.assertEqual(len(result), 4)
        self.assertEqual(sum(i["raw_bytes"] for i in result.values()), 800)
        self.assertTrue(all(i["zip_bytes"] > 0 for i in result.values()))

    def test_missing_or_wrong_abi_is_rejected(self):
        for abis in [ABIS - {"arm64-v8a"}, ABIS | {"riscv64"}, {"x86_64"}]:
            with self.assertRaises(ValueError):
                check(abis)

    def test_duplicates_and_empty_or_oversized_payload_are_rejected(self):
        for size in [0, MAX_ABI_BYTES + 1]:
            with self.assertRaises(ValueError):
                check(ABIS, size)
        with self.assertRaises(ValueError):
            check(ABIS, duplicate=True)


def fake_elf(bits=64, alignment=16384):
    data = bytearray(128)
    data[:6] = b'\x7fELF' + bytes([1 if bits == 32 else 2, 1])
    if bits == 32:
        struct.pack_into('<I10xHH', data, 28, 64, 32, 1)
        struct.pack_into('<IIIIIIII', data, 64, 1, 0, 0, 0, 128, 128, 5, alignment)
    else:
        struct.pack_into('<Q14xHH', data, 32, 64, 56, 1)
        struct.pack_into('<IIQQQQQQ', data, 64, 1, 5, 0, 0, 0, 128, 128, alignment)
    return data


class ArneNativeGuard(unittest.TestCase):
    def test_load_segments_both_elf_classes(self):
        for bits in (32, 64):
            verify_elf_page_loads(fake_elf(bits))
            with self.assertRaises(ValueError):
                verify_elf_page_loads(fake_elf(bits, 4096))
        with self.assertRaises(ValueError):
            verify_elf_page_loads(b'not an ELF')

    def test_exact_four_abis(self):
        for abis in (ABIS, ABIS - {"x86"}):
            data = io.BytesIO()
            with ZipFile(data, "w", ZIP_DEFLATED) as archive:
                for abi in abis:
                    archive.writestr(f"lib/{abi}/{ARNE_NAME}", fake_elf(32 if abi in {"x86","armeabi-v7a"} else 64))
            with ZipFile(data) as archive:
                if abis == ABIS:
                    self.assertEqual(len(arne_sizes(archive)), 4)
                else:
                    with self.assertRaises(ValueError):
                        arne_sizes(archive)


if __name__ == "__main__":
    unittest.main()
