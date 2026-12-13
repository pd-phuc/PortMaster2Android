# SPDX-License-Identifier: GPL-3.0-or-later
"""Tests for the Godot packer, on made-up packs and a made-up port (tests/fixtures/fakegodot). Run from the repository
root:

    python3 -m unittest discover -s pm2a -t .
"""

import hashlib
import json
import shutil
import struct
import tempfile
import unittest
import zipfile
from pathlib import Path

from pm2a.engines.godot.packer import pack, pck, versions

FIXTURE = Path(__file__).parent / "fixtures" / "fakegodot"
FILES = {"project.binary": b"ECFG fake settings", "scenes/main.scn": b"RSRC" + bytes(300), "icon.png": b"\x89PNG"}


def make_pck(files, fmt=1, version=(3, 5, 2), prefix="res://", rel_base=True, flags=None):
    """A pack in Godot's layout (see pck.py), as Godot's exporter writes it."""
    names = [(prefix + p).encode() for p in files]
    padded = [n + b"\0" * (-len(n) % 4) for n in names]
    datas = list(files.values())

    def directory(offsets):
        d = struct.pack("<I", len(files))
        for name, data, off, fl in zip(padded, datas, offsets, flags or [0] * len(files)):
            d += struct.pack("<I", len(name)) + name + struct.pack("<QQ", off, len(data))
            d += hashlib.md5(data).digest()
            if fmt >= 2:
                d += struct.pack("<I", fl)
        return d

    head = b"GDPC" + struct.pack("<IIII", fmt, *version)
    blobs, rel = b"", []
    for data in datas:
        rel.append(len(blobs))
        blobs += data
    if fmt < 2:
        size = len(head) + 64 + len(directory([0] * len(files)))
        return head + bytes(64) + directory([size + r for r in rel]) + blobs
    if fmt == 2:
        size = len(head) + 4 + 8 + 64 + len(directory([0] * len(files)))
        return head + struct.pack("<IQ", 2 if rel_base else 0, size) + bytes(64) + directory(rel) + blobs
    # format 3: header, the files, then the directory
    hsize = len(head) + 4 + 8 + 8 + 64
    return head + struct.pack("<IQQ", 2, hsize, hsize + len(blobs)) + bytes(64) + blobs + directory(rel)


class PckTest(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp())

    def tearDown(self):
        shutil.rmtree(self.tmp)

    def roundtrip(self, data, name="game.pck"):
        path = self.tmp / name
        path.write_bytes(data)
        p = pck.read_pack(path)
        out = self.tmp / "out"
        p.extract(out, verify=True)
        for rel, content in FILES.items():
            self.assertEqual((out / rel).read_bytes(), content, rel)
        return p

    def test_godot3(self):
        p = self.roundtrip(make_pck(FILES))
        self.assertEqual((p.format, p.version), (1, (3, 5, 2)))
        self.assertEqual(sorted(p.paths()), sorted(FILES))

    def test_godot4_format2(self):
        p = self.roundtrip(make_pck(FILES, fmt=2, version=(4, 3, 0), prefix=""))
        self.assertEqual(p.version, (4, 3, 0))

    def test_godot4_format3(self):
        self.roundtrip(make_pck(FILES, fmt=3, version=(4, 5, 0), prefix=""))

    def test_embedded_in_executable(self):
        body = make_pck(FILES, fmt=2, version=(4, 2, 2), prefix="")
        exe = b"\x7fELF" + bytes(1000) + body + struct.pack("<Q", len(body)) + b"GDPC"
        p = self.roundtrip(exe, "game.x86_64")
        self.assertEqual(p.start, 1004)

    def test_godot3_embedded_absolute_offsets(self):
        # Godot 3 counts offsets from the file's start when the pack is appended to an executable.
        lead = b"MZ" + bytes(510)
        body = make_pck(FILES)
        # Recompute the pack with offsets moved by the executable in front of it.
        hdr = len(b"GDPC") + 16 + 64
        names = [(b"res://" + p.encode()) for p in FILES]
        padded = [n + b"\0" * (-len(n) % 4) for n in names]
        dir_len = 4 + sum(4 + len(n) + 16 + 16 for n in padded)
        start = len(lead)
        offs, pos = [], start + hdr + dir_len
        for data in FILES.values():
            offs.append(pos)
            pos += len(data)
        d = struct.pack("<I", len(FILES))
        for n, data, off in zip(padded, FILES.values(), offs):
            d += struct.pack("<I", len(n)) + n + struct.pack("<QQ", off, len(data)) + hashlib.md5(data).digest()
        body = b"GDPC" + struct.pack("<IIII", 1, 3, 5, 2) + bytes(64) + d + b"".join(FILES.values())
        exe = lead + body + struct.pack("<Q", len(body)) + b"GDPC"
        self.roundtrip(exe, "game.exe")

    def test_zip_pack(self):
        path = self.tmp / "game.zip"
        with zipfile.ZipFile(path, "w") as z:
            for rel, content in FILES.items():
                z.writestr(rel, content)
        p = pck.read_pack(path)
        self.assertEqual(p.kind, "zip")
        p.extract(self.tmp / "out")
        self.assertEqual((self.tmp / "out/scenes/main.scn").read_bytes(), FILES["scenes/main.scn"])

    def test_encrypted_file(self):
        path = self.tmp / "game.pck"
        path.write_bytes(make_pck(FILES, fmt=2, version=(4, 3, 0), flags=[0, 1, 0]))
        with self.assertRaises(pck.PackError):
            pck.read_pack(path)

    def test_unsafe_path(self):
        path = self.tmp / "game.pck"
        path.write_bytes(make_pck({"../evil": b"x"}))
        with self.assertRaises(pck.PackError):
            pck.read_pack(path).extract(self.tmp / "out")

    def test_not_a_pack(self):
        path = self.tmp / "game.pck"
        path.write_bytes(b"nothing here" * 10)
        with self.assertRaises(pck.PackError):
            pck.read_pack(path)


class VersionsTest(unittest.TestCase):
    def test_runtimes(self):
        g = versions.from_runtime("frt_3.5.2")
        self.assertEqual((g.name, g.family, g.problem()), ("3.5.2", "g33", None))
        self.assertEqual(g.aar_name, "godot-lib.3.5.2.stable.release.aar")
        g = versions.from_runtime("godot_4.3.squashfs")
        self.assertEqual((g.name, g.family), ("4.3", "g42"))
        self.assertEqual(g.aar_url, "https://github.com/godotengine/godot/releases/download/4.3-stable/"
                                    "godot-lib.4.3.stable.template_release.aar")
        self.assertEqual(versions.from_runtime("frt_3.2.3").family, "g32")
        self.assertEqual(versions.from_runtime("frt_4.1.3").family, "g33")
        self.assertIsNotNone(versions.from_runtime("frt_3.0.6_v1").problem())
        self.assertIsNotNone(versions.from_runtime("frt_2.1.6").problem())
        self.assertIsNotNone(versions.from_runtime("godot_4.4.1.mono").problem())

    def test_script(self):
        self.assertEqual(versions.runtime_in_script('x\nruntime="frt_3.3.4"\n'), "frt_3.3.4")
        self.assertIsNone(versions.runtime_in_script("gmloader"))


class PackPortTest(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp())
        self.port = self.tmp / "fakegodot"
        shutil.copytree(FIXTURE, self.port)
        (self.port / "fakegodot/gamedata").mkdir()
        self.aar = self.tmp / "godot-lib.aar"
        self.aar.write_bytes(b"not an aar")

    def tearDown(self):
        shutil.rmtree(self.tmp)

    def run_pack(self, *extra):
        out = self.tmp / "out"
        return pack.main([str(self.port), str(out), "--aar", str(self.aar), *extra]), out

    def test_prepare_renames_and_packs(self):
        (self.port / "fakegodot/gamedata/FakeGame_linux.pck").write_bytes(make_pck(FILES))
        rc, out = self.run_pack("--prepare")
        self.assertEqual(rc, 0)
        assets = out / "app/src/main/assets"
        self.assertEqual((assets / "scenes/main.scn").read_bytes(), FILES["scenes/main.scn"])
        cl = (assets / "_cl_").read_bytes()
        self.assertEqual(struct.unpack("<I", cl[:4])[0], 3)
        info = json.loads((assets / "pm2a/port.json").read_text())
        self.assertEqual(info["godot"], "3.5.2")
        self.assertEqual(info["args"], ["--use_immersive", "--video-driver", "GLES2"])
        controls = json.loads((assets / "pm2a/controls.json").read_text())
        self.assertEqual(controls["BUTTON_A"], "X")
        self.assertEqual(controls["BUTTON_SELECT"], "ESCAPE")
        props = (out / "app/pm2a.properties").read_text()
        self.assertIn("godotFamily=g33", props)
        self.assertIn("applicationId=dev.pm2a.godot.fakegodot", props)
        self.assertTrue((out / "app/libs/godot-lib.aar").is_file())
        self.assertTrue((out / "pm2a-input/build.gradle").is_file())
        self.assertFalse((out / "pm2a-input/src/test").exists())
        # The port folder given is never written to.
        self.assertTrue((self.port / "fakegodot/gamedata/FakeGame_linux.pck").is_file())

    def test_static_finds_pack(self):
        (self.port / "fakegodot/gamedata/fakegame.pck").write_bytes(make_pck(FILES))
        rc, out = self.run_pack()
        self.assertEqual(rc, 0)
        self.assertTrue((out / "app/src/main/assets/project.binary").is_file())

    def test_no_pack(self):
        rc, _ = self.run_pack()
        self.assertEqual(rc, 1)

    def test_godot_override_and_notes(self):
        files = dict(FILES)
        files["addons/x/x.gdnlib"] = b"[general]"
        (self.port / "fakegodot/gamedata/fakegame.pck").write_bytes(make_pck(files))
        game = self.port / "fakegodot"
        port = pack.read_port(self.port)
        plan = pack.plan_port(port, game, godot="3.5.3")
        self.assertEqual(plan.godot.name, "3.5.3")
        self.assertTrue(any("native extensions" in n for n in plan.notes))
        self.assertTrue(any("fakegodot.gptk:10" in n for n in plan.notes))  # mouse_slow has no Android key

    def test_engine_args(self):
        g4 = versions.from_runtime("godot_4.3")
        self.assertEqual(pack.engine_args(["--rendering-driver", "opengl3_es", "--audio-driver", "ALSA",
                                           "--main-pack", "x.pck", "--resolution", "640x480", "-f"], g4),
                         ["--use_immersive", "--rendering-driver", "opengl3", "--rendering-method", "gl_compatibility"])

    def test_application_id(self):
        self.assertEqual(pack.application_id("3d-game"), "dev.pm2a.godot.p3d_game")


if __name__ == "__main__":
    unittest.main()
