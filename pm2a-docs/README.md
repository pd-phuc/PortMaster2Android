# PortMaster2Android docs

| Page | Covers |
|---|---|
| `agents/` | Step-by-step guides for an agent: surveying a port, packing it, running it on a device, debugging, reviewing a pull request (written as each engine is brought up) |
| `engines/<engine>.md` | How one engine's ports are turned into an APK: what the port ships, what the app shell replaces, what is still open |
| `reference/<subsystem>.md` | One page per subsystem shared by engines (input, audio, storage, signing), each entry: Symptom, Cause, Fix, Found on |
| [symptoms.md](symptoms.md) | One line per symptom met so far (a `[RED]` line, a crash site, a visible result) → the entry that explains it |

The rules are in [AGENTS.md](../AGENTS.md) and [CONTRIBUTING.md](../CONTRIBUTING.md); the status log is [PM2A.md](../PM2A.md).
