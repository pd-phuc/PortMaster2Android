# SPDX-License-Identifier: GPL-3.0-or-later
"""Read a Godot pack (.pck, a .zip pack, or a pack embedded in a game's executable) and write its files out.

An Android export of a Godot game keeps the project's files in the APK's assets/ (assets/<path> for res://<path>),
where the engine reads them through Android's AssetManager. A PortMaster port ships the desktop pack instead, so the
packer unpacks it into the app's assets.

Pack layout (core/io/file_access_pack.cpp), all little-endian:

- magic "GDPC", format version, engine major, minor, patch;
- format 0 and 1 (Godot 2 and 3): 16 reserved words, then the directory; offsets count from the file's start;
- format 2 (Godot 4.0 to 4.4): pack flags, file base (u64, from the pack's start only with PACK_REL_FILEBASE),
  16 reserved words, the directory;
- format 3 and 4 (Godot 4.5 and later): pack flags, file base and directory offset (both from the pack's start);
- each directory entry: path length, path (NUL-padded), offset, size, MD5, and from format 2 on a flags word.

A pack embedded in an executable ends with its size (u64) and the magic again. Encrypted packs and "sparse" or patch
(delta) packs are not supported: they are reported as PackError.
"""

import hashlib
import struct
import zipfile
from pathlib import Path

MAGIC = b"GDPC"
PACK_DIR_ENCRYPTED = 1 << 0
PACK_REL_FILEBASE = 1 << 1
PACK_SPARSE_BUNDLE = 1 << 2
PACK_FILE_ENCRYPTED = 1 << 0
PACK_FILE_REMOVAL = 1 << 1
PACK_FILE_DELTA = 1 << 2
MAX_PATH = 1 << 16


class PackError(Exception):
    pass


class Entry:
    def __init__(self, path, offset, size, md5):
        self.path = path        # relative, without res://
        self.offset = offset    # absolute, in the file
        self.size = size
        self.md5 = md5

    def __repr__(self):
        return f"Entry({self.path!r}, {self.offset}, {self.size})"


class Pack:
    def __init__(self, file, kind, fmt, version, entries, start=0):
        self.file = Path(file)
        self.kind = kind            # "pck" or "zip"
        self.format = fmt           # the pack format version (None for a zip)
        self.version = version      # (major, minor, patch) of the engine that wrote it, None for a zip
        self.entries = entries      # Entry list (pck) or zip member names (zip)
        self.start = start          # where the pack starts in the file

    def paths(self):
        return [e.path for e in self.entries] if self.kind == "pck" else list(self.entries)

    def extract(self, dest, verify=False):
        """Write every file to dest/<path>. With verify, check each file's MD5 where the pack has one."""
        dest = Path(dest)
        if self.kind == "zip":
            with zipfile.ZipFile(self.file) as z:
                for name in self.entries:
                    target = _safe_target(dest, name)
                    target.parent.mkdir(parents=True, exist_ok=True)
                    with z.open(name) as src, open(target, "wb") as out:
                        _copy(src, out, None)
            return
        with open(self.file, "rb") as f:
            for e in self.entries:
                target = _safe_target(dest, e.path)
                target.parent.mkdir(parents=True, exist_ok=True)
                f.seek(e.offset)
                md5 = hashlib.md5() if verify and any(e.md5) else None
                with open(target, "wb") as out:
                    if _copy(f, out, md5, e.size) != e.size:
                        raise PackError(f"{self.file}: {e.path} is cut short")
                if md5 and md5.digest() != e.md5:
                    raise PackError(f"{self.file}: {e.path} does not match its MD5")


def _copy(src, out, md5, size=None):
    done = 0
    while size is None or done < size:
        chunk = src.read(1 << 20 if size is None else min(1 << 20, size - done))
        if not chunk:
            break
        out.write(chunk)
        if md5:
            md5.update(chunk)
        done += len(chunk)
    return done


def _safe_target(dest, path):
    rel = Path(path)
    if rel.is_absolute() or ".." in rel.parts or not rel.parts:
        raise PackError(f"a file in the pack has an unsafe path: {path!r}")
    return dest / rel


def _clean_path(raw):
    path = raw.rstrip(b"\0").decode("utf-8")
    if path.startswith("res://"):
        path = path[len("res://"):]
    return path.lstrip("/")


def _u32(f):
    b = f.read(4)
    if len(b) != 4:
        raise PackError("the pack is cut short")
    return struct.unpack("<I", b)[0]


def _u64(f):
    b = f.read(8)
    if len(b) != 8:
        raise PackError("the pack is cut short")
    return struct.unpack("<Q", b)[0]


def _find_start(f, length):
    """Where the pack's header starts: at 0, or (an executable with the pack at its end) given by the trailer."""
    f.seek(0)
    if f.read(4) == MAGIC:
        return 0
    if length >= 16:
        f.seek(length - 4)
        if f.read(4) == MAGIC:
            f.seek(length - 12)
            size = _u64(f)
            start = length - 12 - size
            if 0 <= start < length:
                f.seek(start)
                if f.read(4) == MAGIC:
                    return start
    return None


def _scan_starts(f, length):
    """Every "GDPC" in the file (a pack in an executable's "pck" section, found without parsing the executable)."""
    f.seek(0)
    pos, tail = 0, b""
    while pos < length:
        block = f.read(1 << 22)
        if not block:
            break
        data = tail + block
        base = pos - len(tail)
        i = data.find(MAGIC)
        while i != -1:
            yield base + i
            i = data.find(MAGIC, i + 1)
        tail = data[-3:]
        pos += len(block)


def _read_directory(f, start, length):
    f.seek(start + 4)
    fmt = _u32(f)
    version = (_u32(f), _u32(f), _u32(f))
    if fmt > 4 or version[0] not in (2, 3, 4):
        raise PackError(f"not a pack this reader knows (format {fmt}, Godot {version[0]})")
    file_base = 0
    if fmt >= 2:
        flags = _u32(f)
        if flags & PACK_DIR_ENCRYPTED:
            raise PackError("the pack is encrypted (built with an encryption key); it cannot be unpacked")
        if flags & PACK_SPARSE_BUNDLE:
            raise PackError("the pack is a sparse bundle; not supported")
        file_base = _u64(f)
        if fmt >= 3 or flags & PACK_REL_FILEBASE:
            file_base += start
        if fmt >= 3:
            f.seek(_u64(f) + start)
        else:
            f.read(16 * 4)
    else:
        f.read(16 * 4)
    count = _u32(f)
    if count > 10_000_000:
        raise PackError("the pack's directory is damaged")
    entries = []
    for _ in range(count):
        n = _u32(f)
        if n > MAX_PATH:
            raise PackError("the pack's directory is damaged")
        path = _clean_path(f.read(n))
        offset, size = _u64(f), _u64(f)
        md5 = f.read(16)
        flags = _u32(f) if fmt >= 2 else 0
        if flags & PACK_FILE_REMOVAL:
            continue
        if flags & PACK_FILE_ENCRYPTED:
            raise PackError(f"{path} is encrypted in the pack; it cannot be unpacked")
        if flags & PACK_FILE_DELTA:
            raise PackError(f"{path} is a delta (patch pack); not supported")
        entries.append(Entry(path, file_base + offset, size, md5))
    if fmt < 2 and start:
        # Godot 3 writes absolute offsets for a standalone pack; for one appended to an executable, tell which by
        # checking a file's MD5 at both places.
        entries = _rebase_if_needed(f, entries, start)
    for e in entries:
        if e.offset + e.size > length:
            raise PackError(f"{e.path} lies past the end of the file")
    return fmt, version, entries


def _rebase_if_needed(f, entries, start):
    probe = next((e for e in entries if e.size and any(e.md5) and e.size <= (64 << 20)), None)
    if probe is None:
        return entries

    def md5_at(offset):
        f.seek(offset)
        h = hashlib.md5()
        _copy(f, _Null(), h, probe.size)
        return h.digest()

    if md5_at(probe.offset) == probe.md5:
        return entries
    if md5_at(probe.offset + start) == probe.md5:
        return [Entry(e.path, e.offset + start, e.size, e.md5) for e in entries]
    raise PackError("the pack's files do not match their MD5 at either place")


class _Null:
    def write(self, b):
        pass


def read_pack(path):
    """Read the directory of the pack at `path`: a .pck, a zip pack, or an executable with a pack inside."""
    path = Path(path)
    length = path.stat().st_size
    with open(path, "rb") as f:
        start = _find_start(f, length)
        if start is not None:
            fmt, version, entries = _read_directory(f, start, length)
            return Pack(path, "pck", fmt, version, entries, start)
    if zipfile.is_zipfile(path):
        with zipfile.ZipFile(path) as z:
            names = [n for n in z.namelist() if not n.endswith("/")]
        for n in names:
            _safe_target(Path("."), n)
        return Pack(path, "zip", None, None, names)
    with open(path, "rb") as f:
        for start in _scan_starts(f, length):
            try:
                fmt, version, entries = _read_directory(f, start, length)
            except (PackError, UnicodeDecodeError):
                continue
            if entries:
                return Pack(path, "pck", fmt, version, entries, start)
    raise PackError(f"{path}: no Godot pack in it")
