# SPDX-License-Identifier: GPL-3.0-or-later
"""Copy an engine's Android app shell into a work folder, with the input library every shell shares.

Each engine's shell (pm2a/engines/<engine>/android) includes the shared library pm2a/common/android/input as the Gradle
project ":pm2a-input". Its settings.gradle looks for it in a pm2a-input folder beside itself first, which is where this
puts a copy, so a packed project builds on its own, away from the repository.
"""

import shutil
from pathlib import Path

INPUT_DIR = Path(__file__).resolve().parent / "android" / "input"

# Build output and machine-local files that never go into a packed project.
BUILD_LEFTOVERS = ("build", ".gradle", ".cxx", "local.properties")


def copy_shell(shell_dir, out, ignore=()):
    """Copy `shell_dir` to the empty folder `out`, leaving out build output and the names in `ignore`, and the shared
    input library to `out`/pm2a-input (without its tests)."""
    out = Path(out)
    shutil.copytree(shell_dir, out, ignore=shutil.ignore_patterns(*BUILD_LEFTOVERS, *ignore), dirs_exist_ok=True)
    shutil.copytree(INPUT_DIR, out / "pm2a-input", ignore=shutil.ignore_patterns(*BUILD_LEFTOVERS, "test"))
    return out
