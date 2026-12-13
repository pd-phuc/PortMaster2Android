<!-- Keep a PR to one change. AGENTS.md and CONTRIBUTING.md say where findings go; link to them instead of repeating them here. -->

## What and why

<!-- The symptom or the need, the cause, and the change. Link the issue (Fixes #...) and the reference entry or port note it adds. -->

Fixes #<!-- the issue this closes, or delete the line -->
Depends on: #<!-- the open pull request this one needs first, or delete the line -->
<!-- A maintainer's exception (label maintainer-exception: an engine change and a profile change that cannot land apart) proves the output the same:
Identical output: what was compared, on which ports, and that it matched. CONTRIBUTING.md, "Roles". -->

## Checked

<!-- Delete what does not apply. Say what was not checked too. -->
- Unit tests: <!-- e.g. python3 -m pytest pm2a -->
- Device runs: <!-- port, its version (port.json), how far you played, new [RED] lines, crashes, frame times -->
- GPU drivers: <!-- the system driver and/or a Turnip driver, with versions -->
- Tested on: <!-- device, chip, RAM and Android version -->
- Measurements before and after, where the change is about speed, memory, power or heat

## Docs

- [ ] The finding is in its port note or its `pm2a-docs/` entry, with its line in `pm2a-docs/symptoms.md`
- [ ] No game files, port binaries or data extracted from a game in the change or the attachments
- [ ] Source only: no binaries, nothing under PortMaster's `ports/`, `runtimes/` or `tools/`; the branch starts from the current `dev` ([CONTRIBUTING.md](../CONTRIBUTING.md))
- [ ] `sh pm2a/scripts/check-publish.sh` prints "clean"
