# SPDX-License-Identifier: GPL-3.0-or-later
"""Tests for the LÖVE packer, on a made-up port (tests/fixtures/fakelove). Run from the repository root:

    python3 -m unittest discover -s pm2a -t .
"""

import io
import json
import shutil
import tempfile
import unittest
import zipfile
from pathlib import Path

from pm2a.common import gptk2
from pm2a.engines.love.packer import pack

FIXTURE = Path(__file__).parent / "fixtures" / "fakelove"


def love_zip(files):
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w") as z:
        for name, text in files.items():
            z.writestr(name, text)
    return buf.getvalue()


class PackTest(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp())
        self.port = self.tmp / "fakelove"
        shutil.copytree(FIXTURE, self.port)
        self.game = self.port / "fakelove"

    def tearDown(self):
        shutil.rmtree(self.tmp)

    def assets(self, out):
        return out / "app/src/main/assets"

    def game_files(self, out):
        with zipfile.ZipFile(self.assets(out) / "game.love") as z:
            return {n: z.read(n).decode() for n in z.namelist()}

    def test_launch_script_run(self):
        out = self.tmp / "out"
        self.assertEqual(pack.main([str(self.port), str(out), "--display", "1280x720"]), 0)
        files = self.game_files(out)
        # The folder the script started LÖVE on, zipped, with the script's first-run change in it.
        self.assertIn("main.lua", files)
        self.assertEqual(files["screen.lua"].strip(), "return { w = 1280, h = 720 }")
        # The port folder given is never written to.
        self.assertFalse((self.game / "game/screen.lua").exists())
        controls = json.loads((self.assets(out) / "pm2a/controls.json").read_text())
        self.assertEqual(controls["BUTTON_A"], "Z")
        self.assertEqual(controls["BUTTON_SELECT"], "ESCAPE")
        self.assertEqual(controls["DPAD_UP"], "DPAD_UP")
        self.assertEqual(controls["LEFT_ANALOG_LEFT"], "A")
        self.assertNotIn("BUTTON_START", {k for k, v in controls.items() if v == "F1"})  # [controls:hotkey] left out
        info = json.loads((self.assets(out) / "pm2a/port.json").read_text())
        self.assertEqual(info["love_version"], "11.4")
        self.assertEqual(info["env"], {"FAKELOVE_LEVEL": "2"})  # the port's own variable, not XDG_DATA_HOME  # conf.lua's, the commented-out line ignored
        props = (out / "app/pm2a.properties").read_text()
        self.assertIn("applicationId=dev.pm2a.love.fakelove\n", props)
        self.assertIn("appLabel=Fake L\\u00d6VE\n", props)
        self.assertTrue((out / "app/src/main/java/dev/pm2a/love/PortActivity.java").is_file())
        self.assertTrue((out / "pm2a-input/build.gradle").is_file())

    def test_static_find(self):
        out = self.tmp / "out"
        self.assertEqual(pack.main([str(self.port), str(out), "--no-prepare"]), 0)
        self.assertIn("main.lua", self.game_files(out))
        self.assertTrue((self.assets(out) / "pm2a/controls.json").is_file())

    def test_love_file(self):
        shutil.rmtree(self.game / "game")
        (self.game / "fakelove.love").write_bytes(love_zip({"main.lua": "", "conf.lua": 't.version = "11.5"'}))
        script = self.port / "Fake Love.sh"
        script.write_text(script.read_text().replace('"$GAMEDIR/game" --level 2', '"$GAMEDIR/fakelove.love"')
                          .replace("if [ ! -f game/patched.txt ]", "if false"))
        out = self.tmp / "out"
        self.assertEqual(pack.main([str(self.port), str(out), "--love-android", str(self.tmp / "la")]), 0)
        self.assertEqual(set(self.game_files(out)), {"main.lua", "conf.lua"})
        self.assertIn("loveAndroidDir=", (out / "pm2a-love.properties").read_text())

    def test_old_love_refused(self):
        (self.game / "game/conf.lua").write_text('function love.conf(t) t.version = "0.10.2" end\n')
        self.assertEqual(pack.main([str(self.port), str(self.tmp / "out")]), 1)
        self.assertEqual(pack.main([str(self.port), str(self.tmp / "out2"), "--any-version"]), 0)

    def test_missing_game(self):
        shutil.rmtree(self.game / "game")
        self.assertEqual(pack.main([str(self.port), str(self.tmp / "out")]), 1)

    def test_not_a_love_game(self):
        (self.game / "game/main.lua").unlink()
        self.assertEqual(pack.main([str(self.port), str(self.tmp / "out")]), 1)

    def test_major(self):
        self.assertEqual(pack.major("11.5"), "11")
        self.assertEqual(pack.major("0.10.2"), "0.10")

    def test_application_id(self):
        self.assertEqual(pack.application_id("banana.duck"), "dev.pm2a.love.banana_duck")
        self.assertEqual(pack.application_id("100liljumps"), "dev.pm2a.love.p100liljumps")


class Gptk2Test(unittest.TestCase):
    def test_sets_and_sections(self):
        m = gptk2.parse("[controls]\nleft_analog = arrow_keys\na = space\n[controls:menu]\nb = esc\n")
        self.assertEqual(m.keys["LEFT_ANALOG_UP"], "DPAD_UP")
        self.assertEqual(m.keys["BUTTON_A"], "SPACE")
        self.assertNotIn("BUTTON_B", m.keys)
        self.assertEqual([n for n, _, _ in m.skipped], [5])

    def test_detects_format(self):
        self.assertTrue(gptk2.looks_like_gptokeyb2("[controls]\na = z\n"))
        self.assertFalse(gptk2.looks_like_gptokeyb2("a = z\n"))
