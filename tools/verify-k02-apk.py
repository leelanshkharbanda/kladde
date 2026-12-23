#!/usr/bin/env python3
"""Check the packaged SQLCipher APK and its native 64-bit libraries."""

import argparse
import struct
import subprocess
import zipfile


def load_alignments(elf):
    if elf[:6] != b"\x7fELF\x02\x01":
        raise ValueError("Expected a little-endian ELF64 library")
    offset = struct.unpack_from("<Q", elf, 32)[0]
    header_size, count = struct.unpack_from("<HH", elf, 54)
    if header_size != 56:
        raise ValueError(f"Unexpected ELF64 program header size: {header_size}")
    for index in range(count):
        kind, _, file_offset, address, _, _, _, alignment = struct.unpack_from(
            "<IIQQQQQQ", elf, offset + index * header_size
        )
        if kind == 1:
            if alignment < 16384 or address % 16384 != file_offset % 16384:
                raise ValueError(f"LOAD offset or alignment fails 16 KB: {alignment}")
            yield alignment


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk")
    parser.add_argument("--zipalign", default="zipalign")
    args = parser.parse_args()

    with zipfile.ZipFile(args.apk) as apk:
        libraries = sorted(name for name in apk.namelist() if name.startswith("lib/") and name.endswith(".so"))
        expected = {f"lib/{abi}/libsqlcipher.so" for abi in ("arm64-v8a", "x86_64")}
        absent = expected.difference(libraries)
        if absent:
            parser.error(f"Missing SQLCipher libraries: {', '.join(sorted(absent))}")
        for name in libraries:
            if name.split("/")[1] not in ("arm64-v8a", "x86_64"):
                print(f"{name}: ABI inventory only")
                continue
            with apk.open(name) as entry:
                alignments = list(load_alignments(entry.read()))
            if not alignments:
                parser.error(f"No ELF LOAD segments: {name}")
            print(f"{name}: LOAD alignments {alignments}")

    subprocess.run([args.zipalign, "-c", "-P", "16", "4", args.apk], check=True)
    print("APK ZIP alignment: passed")


if __name__ == "__main__":
    main()
