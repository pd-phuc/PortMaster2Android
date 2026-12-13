# SPDX-License-Identifier: GPL-3.0-or-later
"""Tests for the GameMaker packer, on a made-up port (tests/fixtures/fakegm). Run from the repository root:

    python3 -m unittest discover -s pm2a -t .
"""

import json
import shutil
import struct
import tempfile
import unittest
import zipfile
from pathlib import Path

from pm2a.common import gptk
from pm2a.engines.gamemaker.packer import pack

FIXTURE = Path(__file__).parent / "fixtures" / "fakegm"


def fake_elf(needed):
    """A minimal 64-bit little-endian ELF with a .dynamic section listing `needed` (enough for elf_needed)."""
    strtab = b"\0" + b"".join(n.encode() + b"\0" for n in needed)
    offsets, pos = [], 1
    for n in needed:
        offsets.append(pos)
        pos += len(n) + 1
    dynamic = b"".join(struct.pack("<qQ", 1, o) for o in offsets) + struct.pack("<qQ", 0, 0)
    strtab_off = 64
    dyn_off = strtab_off + len(strtab)
    sh_off = dyn_off + len(dynamic)
    header = bytearray(64)
    header[:6] = b"\x7fELF\x02\x01"
    struct.pack_into("<Q", header, 0x28, sh_off)
    struct.pack_into("<HH", header, 0x3A, 64, 3)
    null = bytes(64)
    sh_strtab = struct.pack("<IIQQQQIIQQ", 0, 3, 0, 0, strtab_off, len(strtab), 0, 0, 1, 0)
    sh_dynamic = struct.pack("<IIQQQQIIQQ", 0, 6, 0, 0, dyn_off, len(dynamic), 1, 0, 8, 16)
    return bytes(header) + strtab + dynamic + null + sh_strtab + sh_dynamic


class PackTest(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp())
        self.port = self.tmp / "fakegm"
        shutil.copytree(FIXTURE, self.port)
        self.game = self.port / "fakegm"

    def tearDown(self):
        shutil.rmtree(self.tmp)

    def write_archive(self, needed=("libc++_shared.so", "liblog.so"), droid=True):
        with zipfile.ZipFile(self.game / "fakegm.port", "w") as z:
            z.writestr("lib/arm64-v8a/libyoyo.so", fake_elf(list(needed)))
            if droid:
                z.writestr("assets/game.droid", b"not a game")
            z.writestr("assets/audiogroup1.dat", b"")
        (self.game / "lib/arm64-v8a").mkdir(parents=True)
        (self.game / "lib/arm64-v8a/libc++_shared.so").write_bytes(b"")
        (self.game / "lib/arm64-v8a/libm.so").write_bytes(b"")

    def test_elf_needed(self):
        self.assertEqual(pack.elf_needed(fake_elf(["liba.so", "libb.so"])), ["liba.so", "libb.so"])
        self.assertIsNone(pack.elf_needed(b"not an elf"))

    def test_project(self):
        self.write_archive()
        out = self.tmp / "out"
        self.assertEqual(pack.main([str(self.port), str(out)]), 0)
        libs = sorted(p.name for p in (out / "app/src/main/jniLibs/arm64-v8a").iterdir())
        self.assertEqual(libs, ["libc++_shared.so", "libyoyo.so"])  # libm.so is gmloader's, not packed
        assets = out / "app/src/main/assets"
        self.assertEqual((assets / "game.droid").read_bytes(), b"not a game")
        self.assertTrue((assets / "audiogroup1.dat").is_file())
        info = json.loads((assets / "pm2a/port.json").read_text())
        self.assertEqual(info["os_type"], 0)  # force_platform os_windows
        controls = json.loads((assets / "pm2a/controls.json").read_text())
        self.assertEqual(controls["BUTTON_A"], "Z")
        self.assertEqual(controls["BUTTON_X"], "")
        self.assertEqual(controls["LEFT_ANALOG_UP"], "W")
        props = (out / "app/pm2a.properties").read_text()
        self.assertIn("applicationId=dev.pm2a.gm.fakegm\n", props)
        self.assertIn("appLabel=Fake GM\n", props)
        self.assertIn("noCompress=dat,droid,json\n", props)
        self.assertTrue((out / "app/src/main/java/com/yoyogames/runner/RunnerJNILib.java").is_file())

    def test_data_win_becomes_game_droid(self):
        self.write_archive(droid=False)
        (self.game / "assets").mkdir()
        (self.game / "assets/data.win").write_bytes(b"data")
        out = self.tmp / "out"
        self.assertEqual(pack.main([str(self.port), str(out)]), 0)
        self.assertEqual((out / "app/src/main/assets/game.droid").read_bytes(), b"data")

    def test_missing_game(self):
        self.write_archive(droid=False)
        self.assertEqual(pack.main([str(self.port), str(self.tmp / "out")]), 1)

    def test_missing_library(self):
        self.write_archive(needed=("libsteam_api.so",))
        self.assertEqual(pack.main([str(self.port), str(self.tmp / "out")]), 1)

    def test_not_a_gmloader_port(self):
        (self.game / "gmloader.json").unlink()
        self.assertEqual(pack.main([str(self.port), str(self.tmp / "out")]), 1)

    def test_application_id(self):
        self.assertEqual(pack.application_id("maldita.castilla"), "dev.pm2a.gm.maldita_castilla")
        self.assertEqual(pack.application_id("8bitbuccaneer"), "dev.pm2a.gm.p8bitbuccaneer")


@unittest.skipUnless(shutil.which("zip") and shutil.which("bash"), "needs bash and zip")
class PrepareTest(unittest.TestCase):
    """The patch step run by the port's own launch script, in the stand-in PortMaster (prepare.py)."""

    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp())
        self.port = self.tmp / "fakepatch"
        shutil.copytree(Path(__file__).parent / "fixtures" / "fakepatch", self.port)
        game = self.port / "fakepatch"
        with zipfile.ZipFile(game / "fakepatch.port", "w") as z:
            z.writestr("lib/arm64-v8a/libyoyo.so", fake_elf(["liblog.so"]))
        (game / "assets").mkdir()
        (game / "assets/data.win").write_bytes(b"data")

    def tearDown(self):
        shutil.rmtree(self.tmp)

    def test_patch_step_runs(self):
        out = self.tmp / "out"
        self.assertEqual(pack.main([str(self.port), str(out), "--prepare", "--display", "1280x720"]), 0)
        assets = out / "app/src/main/assets"
        self.assertEqual((assets / "game.droid").read_bytes(), b"data")
        self.assertEqual((assets / "screen.txt").read_text().strip(), "1280 x 720")
        # The port folder given is never written to.
        self.assertTrue((self.port / "fakepatch/assets/data.win").is_file())
        # gmloader_test.json, the one the script started gmloader with, is the one packed.
        info = json.loads((assets / "pm2a/port.json").read_text())
        self.assertEqual(info["gmloader"]["apk_path"], "fakepatch.port")

    def test_patch_step_fails(self):
        script = self.port / "fakepatch/tools/patchscript"
        script.write_text(script.read_text().replace('"$FAIL_PATCH" = 1', "1 = 1"))
        self.assertEqual(pack.main([str(self.port), str(self.tmp / "out"), "--prepare"]), 1)


class GptkTest(unittest.TestCase):
    def test_parse(self):
        m = gptk.parse((FIXTURE / "fakegm/fakegm.gptk").read_text())
        self.assertEqual(m.keys["BUTTON_SELECT"], "ESCAPE")
        self.assertEqual(m.keys["BUTTON_START"], "ENTER")
        self.assertEqual(m.keys["DPAD_UP"], "DPAD_UP")
        self.assertNotIn("BUTTON_L1", m.keys)  # mouse_left has no key
        skipped = [text for _, text, _ in m.skipped]
        self.assertIn("mouse_scale = 512", skipped)
        self.assertIn("l1 = mouse_left", skipped)
        self.assertNotIn('right_analog_up = \\"', skipped)  # unmapped anyway: nothing lost

    def test_repeat_and_comments(self):
        m = gptk.parse("up = w repeat  # hold to walk\n# a = z\n")
        self.assertEqual(m.keys, {"DPAD_UP": "W"})


if __name__ == "__main__":
    unittest.main()
