# Contributing to PortMaster2Android

PortMaster2Android turns PortMaster ports into native Android apps, one engine at a time. It is a fork of
[PortMaster-New](https://github.com/PortsMaster/PortMaster-New): `ports/`, `runtimes/` and `tools/` are PortMaster's port
library and stay as PortMaster ships them; this project's own code lives in `pm2a/` and its docs in `pm2a-docs/`. Read
`PM2A.md` at the repository root first: it lists where the code lives and has a day-by-day status log of what's been built
and verified on a device.

The project is in its first phase: the owner brings up the large engines (GameMaker, Godot, LÖVE) before pull requests from
others are taken in. The rules below already apply to every change, the owner's included ([Roles](#roles)).

## Reporting a problem

Open an issue and give what a problem is traced with:

- **The port**: its name and version (`port.json`), and the engine.
- **The device**: model, chip, RAM, Android version, and the GPU driver (system or Turnip, with its version).
- **The log.** `adb logcat -d > log.txt` right after the problem; for a crash, add `adb logcat -d -b crash`.
- **What you saw**: a screenshot, a crash address, a frame-rate number, how far into the game.
- Look at what you attach before you attach it: no game files, no keys, nothing that names your home folder or your network.

## Where code goes

New code goes in this project's own places:

- `pm2a/common/` — shared Python: `port.json` and launch-script reading, `gptokeyb` to Android input, APK signing and checks.
- `pm2a/engines/<engine>/` — one engine's packer (`packer/`), its Gradle app shell and JNI loader (`android/`), its tests.
- `pm2a/ports/<port>/` — one port's profile (`profile.toml`) and note (`README.md`).
- `pm2a/scripts/` — checks, hooks and the device smoke run.
- `pm2a-docs/` — agent guides, engine pages, subsystem references and the symptom index.

PortMaster's own files (`ports/`, `runtimes/`, `tools/`, its scripts) are never edited here. They change only when a
maintainer syncs from PortMaster upstream. A port that needs something different on Android gets it in its profile.

## A new-port pull request

A new-port pull request adds one port's profile and nothing else.

Before you open it
- Base it on the `dev` branch, never on `main`. Rebase on it; do not merge it in.
- One port per pull request. Any engine change (a packer, app shell, loader, shared tool or check: every file that is not
  the port's own, docs or a test) goes in its own pull request first. If your profile needs it, write "Depends on: #<n>"
  and keep the profile a draft until that one lands.
- Touch only `pm2a/ports/<port>/`.

Never in the pull request
- Binaries of any kind: no `.so`, no APK, no `.jar` or `.aar`, no game data, no keystore.
- `pm2a/catalog/` or any file a script generates. We set the port's status after our own device runs and credit you as
  its contributor.
- A file over 10 MB.
- Game files, or anything extracted from a game.

The profile
- `profile.toml`: the engine, the port's version as `port.json` gives it, and only the settings this port needs. A setting
  without a comment naming the note section where it was measured is sent back.
- The note, `README.md`: Status, Tested on, Versions, Open. Status says only what you ran, Open lists what you did not, and
  they must not disagree.

Device evidence, in two tiers
- Tier A, to land as a profile: a named device (model, chip, RAM, Android version), the driver and its exact version, a log
  attached, and what you played.
- Tier B, to be marked `playable`: at least 10 minutes of play past the first scene, with its log; the median and slowest
  frame times; controls checked on the device's own buttons; no crash and no low-memory kill in the run.
- A run on a second GPU driver counts as a bonus at either tier.
- Say what you did not check.

## Fixing a bug

1. **Reproduce** on the device, with the system driver and a Turnip driver both if the symptom could be driver-dependent.
   Note the port, its version, the driver, and exactly what's wrong (a picture, a crash address, a frame-rate number) — not
   a vague description.
2. **Log.** `adb logcat -d`, and `adb logcat -d -b crash` for a crash. Search `pm2a-docs/symptoms.md` for the text in the
   log: it leads to the reference entry and the ports it was found on.
3. **Symbolicate a native crash** with `llvm-addr2line` against the unstripped library that actually crashed, from the exact
   build that produced the log:
   ```
   llvm-addr2line -f -C -e <path to the unstripped .so> <pc offset from the crash log>
   ```
4. **Find the cause before changing code.** Find the faulting instruction, the value that went wrong and who wrote it, the
   Android or engine behaviour being violated — then fix it there. A stub, a skipped call, a clamp, a retry, or a longer
   timeout is a workaround, not a fix, and gets flagged as one in the comment and the commit message if you use it anyway
   because the real cause is out of reach (the game's own code, or a platform or driver limit).
5. **Decide where the fix goes.** A fix that holds for every port of an engine belongs in that engine; one that holds for
   every engine belongs in `pm2a/common/`. A fix true of only one port goes in that port's profile. Never a per-port `if`
   branch inside shared code.
6. **Verify on a real device.** Not "it builds" — install the APK, play the port, and say what you checked and on what driver.

## Testing

CI runs the checks on every pull request; still run them yourself and say in the PR which ran.

1. **Unit tests** for `pm2a/common/` and each engine's packer, on small made-up ports in `tests/fixtures/` (a launch
   script, a `port.json`, empty data files). Never real game data.
2. **Packer output**: the packer run on a fixture gives the same Android project as the committed snapshot.
3. **App shell build**: each engine's app shell builds a debug APK with a stand-in for the engine runtime.
4. **Device runs**: the APK installed on a phone or handheld, the port played past its first scene. Name the port, its
   version, the device and the driver, and the numbers before and after when the change is about speed, memory, power or
   heat.

Say what was not checked too.

## Coding conventions

- **Keep diffs minimal.** Never reformat or restyle a file you didn't otherwise need to touch.
- **English everywhere** — code, comments, log messages, UI text, docs and commit messages — including `[RED] ` as the
  prefix for a log line that marks something unimplemented or wrong.
- **Per-port values stay in profiles**, never hardcoded with a port-name branch in shared code.
- **Match the surrounding code's density and style** rather than introducing a new one.

## Commit and PR rules

- **Never commit game files, port binaries, built APKs, keystores, or anything extracted from a game.** These stay in the
  work folder on the device or build machine, never in the repository, never attached to an issue or PR. Logs,
  screenshots, port names, versions and crash offsets are fine. `pm2a/scripts/install-hooks.sh` installs hooks that refuse
  the worst of these; they back up checking what you stage, they don't replace it.
- **Keep your work folder outside the repository and git-ignored**, and delete a port's folder once you're done with it.
- **One change per branch**, based on the `dev` branch and rebased on it, never merged in. `dev` carries the next release;
  `main` moves only at a release, so a pull request never targets `main`.
- **Commit messages** say what changed and why: the symptom, the cause, the fix, what was measured or checked on the device.
  The first line is a plain sentence of what the commit does ("Keep GameMaker audio alive after the app resumes"). No
  secrets, no local paths, no device serials, no personal identifiers in a committed file.
- **No binaries.** Everything is built from source.
- **Never edit PortMaster's files** (`ports/`, `runtimes/`, `tools/`); describe what you need in an issue.
- **Where findings go.** A fact about one port goes in its note (`pm2a/ports/<port>/README.md`). A general mechanism gets an
  entry in `pm2a-docs/engines/<engine>.md` or `pm2a-docs/reference/<subsystem>.md` (Symptom, Cause, Fix, Found on) and a
  line in `pm2a-docs/symptoms.md`.
- **The PR text.** Fill in the template: what and why, what was checked (tests, ports, device, drivers), and which docs
  changed.
- **Say what you did not check.** If you only tested on the system driver, or only reached the title screen, say so.
- **Before opening a pull request**, run `sh pm2a/scripts/check-publish.sh` from a checkout of the branch. It must print
  "clean".
- Independent changes go in separate pull requests even when they share a port or a file, each with its own docs entry and
  evidence.

### Publishing rules (strict, checked before every push)

`pm2a/scripts/check-publish.sh` must pass before anything is pushed to GitHub or any other shared remote;
`pm2a/scripts/install-hooks.sh` installs a `commit-msg` and a `pre-push` hook that enforce it.

- **No AI attribution, ever.** The person who submits a change is its author and committer. No AI tool or vendor appears as
  an author, a committer, a `Co-Authored-By` / `Signed-off-by` / `Assisted-by` trailer, or a "Generated with …" line
  (Claude, Anthropic, Codex, OpenAI, ChatGPT, Copilot, Gemini, Cursor, Devin, …). A commit that has one is rewritten before
  it is pushed.
- **No private data in a committed file.** No LAN addresses, no adb-over-network addresses, no home or mount paths, no
  assistant work folders, no personal e-mail addresses, no hostnames of your own machines. Use placeholders:
  `<work dir>`, `<device ip>`.
- **No binaries and no large files** in what the branch changes: no `.so`, `.apk`, `.aab`, `.jar`, `.aar`, `.keystore`,
  `.jks`, `.zip`, and nothing over 10 MB.
- **PortMaster's history is upstream's.** This project's own commits start after the fork point; every sync from
  PortMaster upstream is a merge commit by a maintainer that names the upstream commit it takes.

### License

This project's own code is under the GNU General Public License v3.0 or later ([pm2a/LICENSE](pm2a/LICENSE)); a
contribution is taken under it. Code taken from another project keeps its license and its copyright lines, and must be
compatible with GPLv3 (MIT, BSD, zlib, Apache 2.0, LGPL and GPLv3 are); say where it came from in the commit message.

## Using AI agents

You may use coding tools, AI ones included, to prepare a change — but you are its author, you answer for it, and nothing in
the repository or its history attributes it to a tool (see "Publishing rules" above). The checklist below applies to every
change however it was produced. See `AGENTS.md` for the compact, machine-facing version.

- **Verify on a real device before reporting something done.** A build succeeding, or code compiling, is not evidence a
  port boots or a fix works. Every claim in a status note or commit message should trace back to something actually run on
  a device and watched.
- **No game data or anything extracted from a game in a commit** — ever, regardless of how the commit was produced.
- **Keep diffs small and reviewable.** Prefer several small, verified commits to one large unverified one.
- **Cite the evidence.** A log excerpt, a crash address with its symbolication, a frame-rate measurement, a screenshot
  filename — something a reviewer can check independently, not just a claim that it works.
- **Respect upstream's policy.** Nothing from this repository is sent to PortMaster upstream.

## Large changes

- **Agree on the scope first.** Open an issue before writing a change that adds an engine, adds a second implementation of
  an existing path, or runs to more than about 1,000 lines. A large PR built on an older `dev` can rarely be reviewed or
  merged, however well it was tested.
- **One concern per PR.** An engine feature, a shared-tool change and one port's profile are separate PRs, each on the
  current `dev`.
- **Supported devices** are the ones the README names. Supporting another GPU family is the owner's decision, so ask in an
  issue first.

## Roles

Every rule above applies to everyone, the owner included. What differs between roles is only who may do which step:

| Role | Who | May also |
|---|---|---|
| Owner | [@pd-phuc](https://github.com/pd-phuc) | Everything a maintainer may. Decides the supported engines and devices, holds the release signing key, changes the protected files, names maintainers and engine leads. |
| Maintainer | named by the owner, in `.github/CODEOWNERS` | Reviews and merges pull requests into `dev`, adds labels, runs the device test rounds, sets a port's status in `pm2a/catalog/`, regenerates generated files, syncs from PortMaster upstream. |
| Engine lead | named by the owner, per engine, in `.github/CODEOWNERS` | Is asked to review every pull request that touches their engine. Does not merge. |
| Contributor | anyone | Opens pull requests from a fork, under the rules above. |

- **Protected files.** `.github/CODEOWNERS` lists them and who may change each. A pull request from any other account that
  touches one fails the Protected files check (`.github/workflows/protected-files.yml`) and is closed.
- **Direct commits.** In the first phase the owner may commit docs, typo fixes and regenerated files straight to `dev`;
  everything else goes through a pull request so CI runs on it. Once pull requests from others are taken in, `dev` and
  `main` are protected and every change goes through a pull request, the owner's included. The owner may bypass that only
  for an urgent fix, and opens a pull request for it right after.
- **The maintainer exception.** An engine change and a profile change that cannot land apart (moving a port's special case
  out of shared code into its profile) may share one pull request only with the label `maintainer-exception`, which only a
  maintainer can add, and an `Identical output:` line in the body saying what was compared, on which ports, and that it
  matched.
- **Releases** — version numbers, tags and signing — are the owner's.

## How changes get in

A maintainer reviews every PR, builds and tests it on the current `dev`, runs it on a device, and merges it into `dev`, so
the PR shows as merged and its author as a contributor. No AI tool is ever named as an author or co-author. The maintainer
may ask for a split, or rebase a PR that conflicts with `dev`. A merged change reaches players with the next release.

CI runs on every pull request: the tests, the publishing rules and the protected-files check, reporting what your change
makes fail. Still run the checks yourself and say in the PR description what ran, on what device and driver, and what was
not checked.
