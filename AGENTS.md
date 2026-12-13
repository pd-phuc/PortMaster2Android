# Notes for agents

PortMaster2Android turns [PortMaster](https://portmaster.games/) ports into native Android apps (APKs), one engine at a time,
with a packaging tool per engine. It is a fork of [PortMaster-New](https://github.com/PortsMaster/PortMaster-New): the port
library under `ports/` and `runtimes/` is PortMaster's, the tools and docs under `pm2a/` and `pm2a-docs/` are this project's.
Full narrative status and the day-by-day log: `PM2A.md` at the repo root. Full contributor guide (prose): `CONTRIBUTING.md`
beside this file.

## Where code goes

- `pm2a/common/` — shared Python: reading `port.json` and the launch script, mapping `gptokeyb` controls to Android input,
  signing and checking an APK.
- `pm2a/engines/<engine>/` — one folder per engine (`gamemaker`, `godot`, `love`, ...): `packer/` (reads a port folder and
  writes an Android project), `android/` (the Gradle app shell and its JNI loader), `tests/`.
- `pm2a/ports/<port>/` — a port's **profile**: `profile.toml` (engine, per-port settings) and `README.md` (the port's note:
  Status, Tested on, Versions, Open).
- `pm2a/scripts/` — the checks and hooks (`check-publish.sh`, `install-hooks.sh`), and later `pr_ready.py` and the device
  smoke run.
- `pm2a-docs/` — `agents/` (step-by-step guides), `engines/<engine>.md` (how an engine is turned into an APK), `reference/`
  (one page per subsystem, each entry: Symptom, Cause, Fix, Found on), `symptoms.md` (the symptom index).
- `ports/`, `runtimes/`, `tools/` and PortMaster's own files are **read-only here**. They change only when a maintainer syncs
  from PortMaster upstream. A fix a port needs for Android goes in its profile, never in its PortMaster folder.
- A fix that's true for every port of an engine belongs in that engine (`pm2a/engines/<engine>/`), or in `pm2a/common/` when
  it's true for every engine. A fix true only for one port goes in that port's profile, never as a per-port branch
  (`if port == ...`) in shared code.
- An engine change and a profile change never share a pull request: the engine change lands first, off by default or behind
  a switch, and the profile that takes it stacks on it (`Depends on: #<n>`).

## Before touching anything

1. Read `PM2A.md`'s code map and its latest status entries: know what's already verified and what's open.
2. Identify which of these you're doing, since they're different jobs:
   - Getting an engine to run at all → engine work; fix it in `pm2a/engines/<engine>/` where the bug is.
   - Getting one port to run, or fixing its settings → that port's **profile** (`pm2a/ports/<port>/`), not shared code.
   - Shared tooling (port parsing, input mapping, signing, checks) → `pm2a/common/` or `pm2a/scripts/`.
3. Never write game files, port binaries, extracted assets or built APKs into the repository, the chat, a commit, or an
   issue. Game data stays in a work folder outside the repository (`<work dir>/<port>/`), git-ignored; delete a port's
   folder once you're done with it (disk-budget practice, and it makes "did I stage game data" trivial to answer by
   inspection).
4. In a blobless partial clone of this repository, never run `git ls-tree -l` or `git log -p` over `ports/`: git fetches
   every missing blob one by one and hangs.

## Verification checklist (mandatory before marking anything done)

- [ ] **Booted on a real device**, not just "it compiles" or "the APK was built." Name the device, its chip and GPU, the
      Android version, the GPU driver (system or Turnip + version), the port and its version (`port.json`).
- [ ] **Reached gameplay**, not just the title screen, for anything that could change how a port runs. Say how far you
      played.
- [ ] **Frame rate / crash status checked**, not assumed, for anything that could regress performance or stability:
      state the number or the "no crash in N seconds" window actually observed, with what that's based on (watched live,
      or how long a log/recording covers).
- [ ] **Driver coverage stated.** If only the system driver was tried, or only Turnip, say so — don't imply both were
      checked when they weren't.
- [ ] **Input checked** for anything touching controls: the device's own buttons and, where the port uses it, touch.
- [ ] **A native crash is symbolicated**, not guessed at: `llvm-addr2line -f -C -e <unstripped .so> <pc offset>`, with the
      symbol file of the exact build that produced the log, before proposing a fix.

## Hard rules — never do these

- Never commit, paste into chat, or attach to an issue/PR: game data or assets (`data.win`, `.pck`, `.love`, `.dll`, ...),
  a port's prebuilt binaries or libraries (`.so`, `libyoyo.so` and the like), a built APK, a keystore or any signing secret.
- Never publish or distribute an APK that holds a commercial game's data. This project ships tools; players build their own
  APK from their own files. A free or open-source port is shipped only when its license allows it, named in its note.
- Never add anything that explains how to obtain a commercial game's files without owning it, or links to a site that
  provides them.
- Never send a contribution derived from this project to PortMaster upstream (PortsMaster/PortMaster-New, PortMaster-GUI).
  PortMaster rejects poorly built AI-generated submissions; keep that boundary.
- Never install, uninstall, or overwrite an app on someone else's device without saying the package name and size first and
  getting an explicit go-ahead; never touch their existing (non-test) install without being told to.
- Never touch this repository's git state beyond reading it (no commit/reset/stash/checkout/restore/rebase/merge/push)
  unless explicitly asked.

## Diffs and commits

- Small, single-concern, independently verifiable. A large speculative change is hard to review.
- Commit message states the symptom, the cause, the fix, and what was checked on-device — cite the evidence (log line, crash
  address + symbol, frame-rate number, screenshot filename), don't just assert it works.
- Commit and push only when explicitly asked.
- **No AI attribution:** never add a `Co-Authored-By`, `Signed-off-by`, `Assisted-by` or "Generated with" line naming an AI
  tool or vendor, and never commit as an AI identity. The commit author is the person who submits the change.
- **No private data:** no LAN or adb addresses, home or mount paths, work-folder paths, device serials or personal e-mails
  in any committed file or message; use placeholders (`<work dir>`, `<device ip>`).
- `sh pm2a/scripts/check-publish.sh` must print "clean" before any push.
- Run `sh pm2a/scripts/install-hooks.sh` once in every clone (worktrees share its hooks): the `commit-msg` and `pre-push`
  hooks then refuse an AI trailer and run `check-publish.sh` on every push, so the rules above are checked, not only read.
  `CLAUDE.md` at the root links to this file, for agents that read only that name. A Windows checkout with
  `core.symlinks=false` gets a one-line text file holding the target path instead of the link: open that path yourself.

## Where findings go

- A fact about one port (why its profile needs a setting, a measured frame rate, a known gap) → that port's own note
  (`pm2a/ports/<port>/README.md`).
- A general mechanism of one engine → `pm2a-docs/engines/<engine>.md`; a fact about a subsystem shared by engines (input,
  audio, storage, signing) → its page in `pm2a-docs/reference/`, with its line in `pm2a-docs/symptoms.md`.
- Not yet stable enough for its own doc section → `PM2A.md`'s status log.
- Don't repeat a finding in two places — link to it.
