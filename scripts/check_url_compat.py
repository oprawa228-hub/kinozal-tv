#!/usr/bin/env python3
"""Check URL codec method references in all DEX files of a built APK."""

import argparse
import re
import struct
import sys
import zipfile
from functools import lru_cache

STRING = b"Ljava/lang/String;"
CHARSET = b"Ljava/nio/charset/Charset;"
CODECS = {b"Ljava/net/URLDecoder;": b"decode", b"Ljava/net/URLEncoder;": b"encode"}


def codec_refs(data):
    if not re.fullmatch(rb"dex\n0(?:3[5-9]|40)\x00", data[:8]):
        raise ValueError("unsupported DEX format")
    if struct.unpack_from("<I", data, 0x28)[0] != 0x12345678:
        raise ValueError("invalid DEX byte order")

    def table(offset, size):
        count, start = struct.unpack_from("<II", data, offset)
        if start + count * size > len(data):
            raise ValueError("truncated DEX table")
        return range(start, start + count * size, size)

    strings = table(0x38, 4)
    types = table(0x40, 4)
    protos = table(0x48, 12)
    methods = table(0x58, 8)

    def string(index):
        pos = struct.unpack_from("<I", data, strings[index])[0]
        # Skip the ULEB128 length. All names and descriptors we compare are ASCII.
        while data[pos] & 0x80:
            pos += 1
        pos += 1
        return data[pos:data.index(b"\0", pos)]

    @lru_cache(maxsize=None)
    def descriptor(index):
        return string(struct.unpack_from("<I", data, types[index])[0])

    for entry in methods:
        owner_idx, proto_idx, name_idx = struct.unpack_from("<HHI", data, entry)
        owner = descriptor(owner_idx)
        if owner not in CODECS or string(name_idx) != CODECS[owner]:
            continue
        _, result, params = struct.unpack_from("<III", data, protos[proto_idx])
        if not params or descriptor(result) != STRING:
            continue
        if struct.unpack_from("<I", data, params)[0] != 2:
            continue
        first, second = struct.unpack_from("<HH", data, params + 4)
        if descriptor(first) == STRING:
            yield owner, descriptor(second)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", help="path to the release APK")
    args = parser.parse_args()
    safe = set()
    failed = False
    try:
        with zipfile.ZipFile(args.apk) as apk:
            files = [f for f in apk.infolist() if re.fullmatch(r"classes\d*\.dex", f.filename)]
            if not files:
                raise ValueError("no classes*.dex entries")
            for file in files:
                for owner, second in codec_refs(apk.read(file)):
                    name = owner[1:-1].decode().replace("/", ".") + "." + CODECS[owner].decode()
                    if second == CHARSET:
                        print("FAIL {} {}(String, Charset) requires API 33".format(file.filename, name))
                        failed = True
                    elif second == STRING:
                        print("OK   {} {}(String, String)".format(file.filename, name))
                        safe.add(owner)
    except (OSError, ValueError, IndexError, struct.error, zipfile.BadZipFile) as exc:
        print("ERROR reading APK or DEX - {}".format(exc), file=sys.stderr)
        return 2

    for owner in CODECS:
        if owner not in safe:
            print("FAIL missing {}(String, String)".format(CODECS[owner].decode()))
            failed = True
    if failed:
        return 1
    print("PASS URL codecs compatible with API 26-32 across {} DEX file(s)".format(len(files)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
