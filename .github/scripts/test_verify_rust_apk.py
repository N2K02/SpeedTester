"""Synthetic archives establish that package/size guards fail closed."""
import io
import unittest
import warnings
from zipfile import ZipFile, ZIP_DEFLATED

from verify_rust_apk import native_sizes, ABIS, NAME, MAX_ABI_BYTES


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


if __name__ == "__main__":
    unittest.main()
