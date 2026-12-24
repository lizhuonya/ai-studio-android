#!/usr/bin/env python3
"""
AISDLT01 APK 增量补丁生成与校验工具（纯 Python 标准库实现）

二进制格式（大端序）：
  Header (80 bytes):
    - magic:       8 bytes  b"AISDLT01"
    - base_sha256: 32 bytes 旧 APK 的 SHA-256
    - new_sha256:  32 bytes 新 APK 的 SHA-256
    - new_size:    8 bytes  u64 新 APK 字节长度
  Ops stream:
    - 0x01 COPY: u64 base_offset + u64 length
    - 0x02 DATA: u64 length + <length bytes>
    - 0x00 END
"""

import argparse
import hashlib
import json
import os
import re
import shutil
import struct
import sys
import zipfile

MAGIC = b"AISDLT01"
OP_END = 0x00
OP_COPY = 0x01
OP_DATA = 0x02
BUF_SIZE = 1024 * 1024


def sha256_file(path: str) -> bytes:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        while True:
            chunk = f.read(BUF_SIZE)
            if not chunk:
                break
            h.update(chunk)
    return h.digest()


def read_zip_entry_spans(apk_path: str):
    """读取每个 ZIP 条目在文件中的真实压缩数据区 (data_start, data_size, crc, compress_type)。"""
    spans = {}
    with zipfile.ZipFile(apk_path, "r") as zf, open(apk_path, "rb") as raw:
        for info in zf.infolist():
            raw.seek(info.header_offset)
            lfh = raw.read(30)
            if len(lfh) < 30 or lfh[:4] != b"PK\x03\x04":
                continue
            fname_len, extra_len = struct.unpack("<HH", lfh[26:30])
            data_start = info.header_offset + 30 + fname_len + extra_len
            data_size = info.compress_size
            if data_size <= 0:
                continue
            spans[info.filename] = (data_start, data_size, info.CRC, info.compress_type)
    return spans


def bytes_equal(f1, off1: int, f2, off2: int, length: int) -> bool:
    f1.seek(off1)
    f2.seek(off2)
    remaining = length
    while remaining > 0:
        n = min(BUF_SIZE, remaining)
        b1 = f1.read(n)
        b2 = f2.read(n)
        if len(b1) != n or b1 != b2:
            return False
        remaining -= n
    return True


def make_patch(base_path: str, new_path: str, out_path: str) -> dict:
    base_sha = sha256_file(base_path)
    new_sha = sha256_file(new_path)
    new_size = os.path.getsize(new_path)

    base_spans = read_zip_entry_spans(base_path)
    new_spans = read_zip_entry_spans(new_path)

    # 逐字节确认可复用的 ZIP 数据区区间（杜绝仅靠 CRC/长度误判）
    copy_regions = []
    with open(base_path, "rb") as fb, open(new_path, "rb") as fn:
        for name, (n_off, n_len, n_crc, n_method) in new_spans.items():
            b = base_spans.get(name)
            if not b:
                continue
            b_off, b_len, b_crc, b_method = b
            if b_len == n_len and b_crc == n_crc and b_method == n_method:
                if bytes_equal(fb, b_off, fn, n_off, n_len):
                    copy_regions.append((n_off, n_len, b_off))

    copy_regions.sort(key=lambda x: x[0])

    raw_ops = []
    cursor = 0
    for n_off, n_len, b_off in copy_regions:
        if n_off < cursor:
            continue
        if n_off > cursor:
            raw_ops.append((OP_DATA, cursor, n_off - cursor))
        raw_ops.append((OP_COPY, b_off, n_len))
        cursor = n_off + n_len
    if cursor < new_size:
        raw_ops.append((OP_DATA, cursor, new_size - cursor))

    merged_ops = []
    for op, off, length in raw_ops:
        if length <= 0:
            continue
        if merged_ops and merged_ops[-1][0] == op:
            prev_op, prev_off, prev_len = merged_ops[-1]
            if prev_off + prev_len == off:
                merged_ops[-1] = (prev_op, prev_off, prev_len + length)
                continue
        merged_ops.append((op, off, length))

    os.makedirs(os.path.dirname(os.path.abspath(out_path)), exist_ok=True)
    tmp_out = out_path + ".tmp"
    with open(new_path, "rb") as fn, open(tmp_out, "wb") as fout:
        fout.write(MAGIC)
        fout.write(base_sha)
        fout.write(new_sha)
        fout.write(struct.pack(">Q", new_size))
        for op, off, length in merged_ops:
            if op == OP_COPY:
                fout.write(struct.pack(">BQQ", OP_COPY, off, length))
            else:
                fout.write(struct.pack(">BQ", OP_DATA, length))
                fn.seek(off)
                rem = length
                while rem > 0:
                    chunk = fn.read(min(BUF_SIZE, rem))
                    if not chunk:
                        raise RuntimeError("Unexpected EOF while reading new APK")
                    fout.write(chunk)
                    rem -= len(chunk)
        fout.write(struct.pack(">B", OP_END))

    # 强制回放自检，确保 100% 逐字节还原新 APK
    verify_out = out_path + ".verify.apk"
    try:
        apply_patch(base_path, tmp_out, verify_out)
        if sha256_file(verify_out) != new_sha:
            raise RuntimeError("Patch self-verify SHA-256 mismatch")
    finally:
        if os.path.exists(verify_out):
            os.remove(verify_out)

    os.replace(tmp_out, out_path)
    patch_size = os.path.getsize(out_path)
    patch_sha = sha256_file(out_path).hex()
    ratio = (patch_size / new_size) if new_size > 0 else 1.0
    return {
        "base_sha256": base_sha.hex(),
        "new_sha256": new_sha.hex(),
        "new_size": new_size,
        "patch_size": patch_size,
        "patch_sha256": patch_sha,
        "ratio": ratio,
    }


def apply_patch(base_path: str, patch_path: str, out_path: str) -> None:
    actual_base_sha = sha256_file(base_path)
    base_size = os.path.getsize(base_path)
    h_out = hashlib.sha256()
    written = 0

    with open(base_path, "rb") as fb, open(patch_path, "rb") as fp, open(out_path, "wb") as fo:
        header = fp.read(80)
        if len(header) != 80 or header[:8] != MAGIC:
            raise ValueError("Invalid AISDLT01 patch magic")
        base_sha = header[8:40]
        new_sha = header[40:72]
        (new_size,) = struct.unpack(">Q", header[72:80])

        if actual_base_sha != base_sha:
            raise ValueError("Base APK SHA-256 mismatch")

        while True:
            op_b = fp.read(1)
            if not op_b:
                raise ValueError("Unexpected EOF in patch stream")
            op = op_b[0]
            if op == OP_END:
                break
            elif op == OP_COPY:
                args = fp.read(16)
                if len(args) != 16:
                    raise ValueError("Truncated COPY op")
                off, length = struct.unpack(">QQ", args)
                if off > base_size or length > base_size - off:
                    raise ValueError("COPY out of base APK bounds")
                if length > new_size - written:
                    raise ValueError("Output exceeds target size")
                fb.seek(off)
                rem = length
                while rem > 0:
                    chunk = fb.read(min(BUF_SIZE, rem))
                    if not chunk:
                        raise ValueError("Unexpected EOF in base APK")
                    fo.write(chunk)
                    h_out.update(chunk)
                    written += len(chunk)
                    rem -= len(chunk)
            elif op == OP_DATA:
                args = fp.read(8)
                if len(args) != 8:
                    raise ValueError("Truncated DATA op")
                (length,) = struct.unpack(">Q", args)
                if length > new_size - written:
                    raise ValueError("Output exceeds target size")
                rem = length
                while rem > 0:
                    chunk = fp.read(min(BUF_SIZE, rem))
                    if not chunk:
                        raise ValueError("Truncated DATA payload")
                    fo.write(chunk)
                    h_out.update(chunk)
                    written += len(chunk)
                    rem -= len(chunk)
            else:
                raise ValueError(f"Unknown op: {op}")

        if written != new_size:
            raise ValueError(f"Target size mismatch: {written} != {new_size}")
        if h_out.digest() != new_sha:
            raise ValueError("Target SHA-256 mismatch")


def infer_version_from_apk_name(path: str) -> str:
    m = re.search(r"AIStudio-v([0-9A-Za-z._-]+)-arm64\.apk$", os.path.basename(path))
    return m.group(1) if m else os.path.basename(path)


def cmd_manifest(args) -> None:
    os.makedirs(args.out_dir, exist_ok=True)
    apk_name = os.path.basename(args.apk)
    dist_apk = os.path.join(args.out_dir, apk_name)
    if os.path.abspath(args.apk) != os.path.abspath(dist_apk):
        shutil.copy2(args.apk, dist_apk)

    new_sha = sha256_file(dist_apk).hex()
    new_size = os.path.getsize(dist_apk)
    deltas = []

    for old_apk in args.base or []:
        if not old_apk or not os.path.exists(old_apk):
            continue
        if os.path.abspath(old_apk) == os.path.abspath(dist_apk):
            continue
        from_ver = infer_version_from_apk_name(old_apk)
        patch_name = f"AIStudio-{from_ver}-to-{args.version}.aisdelta"
        patch_path = os.path.join(args.out_dir, patch_name)
        info = make_patch(old_apk, dist_apk, patch_path)
        pct = info["ratio"] * 100.0
        print(f"[delta] {from_ver} -> {args.version}: {info['patch_size'] / (1024 * 1024):.2f} MB ({pct:.1f}%)")
        if info["ratio"] >= 0.85:
            print(f"[drop] {patch_name} >= 85% of full APK, removing")
            os.remove(patch_path)
            continue
        deltas.append(
            {
                "from_version": from_ver,
                "from_sha256": info["base_sha256"],
                "patch_name": patch_name,
                "patch_sha256": info["patch_sha256"],
                "patch_size": info["patch_size"],
            }
        )

    manifest = {
        "version": args.version,
        "version_code": int(args.version_code),
        "apk_name": apk_name,
        "apk_sha256": new_sha,
        "apk_size": new_size,
        "deltas": deltas,
    }
    manifest_path = os.path.join(args.out_dir, "update_manifest.json")
    with open(manifest_path, "w", encoding="utf-8") as f:
        json.dump(manifest, f, ensure_ascii=False, indent=2)
    print(f"[ok] manifest written: {manifest_path} ({len(deltas)} deltas)")


def main():
    parser = argparse.ArgumentParser(description="AISDLT01 APK delta tool")
    sub = parser.add_subparsers(dest="cmd", required=True)

    p_diff = sub.add_parser("diff")
    p_diff.add_argument("old_apk")
    p_diff.add_argument("new_apk")
    p_diff.add_argument("out_patch")

    p_apply = sub.add_parser("apply")
    p_apply.add_argument("old_apk")
    p_apply.add_argument("patch")
    p_apply.add_argument("out_apk")

    p_man = sub.add_parser("manifest")
    p_man.add_argument("--version", required=True)
    p_man.add_argument("--version-code", required=True, type=int)
    p_man.add_argument("--apk", required=True)
    p_man.add_argument("--out-dir", required=True)
    p_man.add_argument("--base", action="append", default=[])

    args = parser.parse_args()
    if args.cmd == "diff":
        print(json.dumps(make_patch(args.old_apk, args.new_apk, args.out_patch), indent=2))
    elif args.cmd == "apply":
        apply_patch(args.old_apk, args.patch, args.out_apk)
        print("OK")
    elif args.cmd == "manifest":
        cmd_manifest(args)


if __name__ == "__main__":
    main()
