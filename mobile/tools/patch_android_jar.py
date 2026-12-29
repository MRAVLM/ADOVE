#!/usr/bin/env python3
"""ساخت نسخه کامپایل‌پذیر android.jar برای PdfRenderer.

در اندروید واقعی سازنده‌های LayoutResultCallback و WriteResultCallback عمومی هستند
(با @hide در SDK)، ولی در android.jar پوشه‌های SDK «package-private» علامت‌گذاری
شده‌اند. این اسکریپت فقط پرچم دسترسی سازنده ()V این دو کلاس را در یک کپی از
android.jar عمومی می‌کند تا javac بتواند زیرکلاس‌ها را کامپایل کند. فایل اصلی
SDK دست نمی‌خورد و APK با همان کلاس‌های واقعی اندروید اجرا می‌شود.
"""
from __future__ import annotations

import struct
import sys
import zipfile

TARGETS = (
    "android/print/PrintDocumentAdapter$LayoutResultCallback.class",
    "android/print/PrintDocumentAdapter$WriteResultCallback.class",
)

ACC_PUBLIC = 0x0001


class Reader:
    def __init__(self, data: bytes) -> None:
        self.data = data
        self.pos = 0

    def u1(self) -> int:
        v = self.data[self.pos]
        self.pos += 1
        return v

    def u2(self) -> int:
        v = struct.unpack_from(">H", self.data, self.pos)[0]
        self.pos += 2
        return v

    def u4(self) -> int:
        v = struct.unpack_from(">I", self.data, self.pos)[0]
        self.pos += 4
        return v

    def take(self, n: int) -> bytes:
        v = self.data[self.pos:self.pos + n]
        self.pos += n
        return v


def patch_class(data: bytes) -> bytes:
    buf = bytearray(data)
    r = Reader(data)
    assert r.u4() == 0xCAFEBABE
    r.u2()
    r.u2()
    cp_count = r.u2()
    utf8: dict[int, str] = {}
    i = 1
    while i < cp_count:
        tag = r.u1()
        if tag == 1:
            length = r.u2()
            utf8[i] = r.take(length).decode("utf-8", "replace")
        elif tag in (3, 4):
            r.take(4)
        elif tag in (5, 6):
            r.take(8)
            i += 1
        elif tag in (7, 8, 16, 19, 20):
            r.take(2)
        elif tag in (9, 10, 11, 12, 17, 18):
            r.take(4)
        elif tag == 15:
            r.take(3)
        else:
            raise ValueError(f"unexpected constant pool tag {tag}")
        i += 1
    r.take(6)  # access_flags, this_class, super_class
    interfaces = r.u2()
    r.take(2 * interfaces)

    def skip_attributes() -> None:
        count = r.u2()
        for _ in range(count):
            r.take(2)
            length = r.u4()
            r.take(length)

    fields = r.u2()
    for _ in range(fields):
        r.take(6)
        skip_attributes()

    methods = r.u2()
    for _ in range(methods):
        flags_pos = r.pos
        _flags = r.u2()
        name_idx = r.u2()
        desc_idx = r.u2()
        if utf8.get(name_idx) == "<init>" and utf8.get(desc_idx) == "()V":
            struct.pack_into(">H", buf, flags_pos, _flags | ACC_PUBLIC)
        skip_attributes()
    return bytes(buf)


def main(src: str, dst: str) -> int:
    patched = 0
    with zipfile.ZipFile(src) as zin, zipfile.ZipFile(dst, "w", zipfile.ZIP_DEFLATED) as zout:
        for item in zin.infolist():
            data = zin.read(item.filename)
            if item.filename in TARGETS:
                data = patch_class(data)
                patched += 1
            zout.writestr(item, data)
    print(f"patched {patched} classes -> {dst}")
    return 0 if patched == len(TARGETS) else 1


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1], sys.argv[2]))
