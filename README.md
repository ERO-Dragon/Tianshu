# Lab (实验台)

Lab is a small bench for developers, not a mod for players. It places three stand-in companions in the world so you can watch one thing: when several of them could answer, who actually gets the turn — the creature you are looking at, the item in your hand, or the name you just said.

**Game version covered here**: Minecraft 1.21.1. One development jar contains the Fabric and NeoForge entrypoints.
**Loaders**: NeoForge / Fabric
**Multiplayer installation**: install Lab and Ferry on the test server and every test client. Lab registers the acceptance orb entity and requires its peer on both loaders. The client also uses Intake for arbitration.

---

## Running

From the repository root:

```bash
./gradlew :tianshu-lab:runClient
```

That launches the adapter with every dev module (Intake, Echo, Weaving, Dubhe, Presence, Lab). Options:

- `-Padapter=1.20.5-neoforge` — another adapter;
- `-Pmods=intake,presence,lab` — a smaller set (Lab needs `intake`, and `intake` requires `presence`);
- `-Poffline=true` — use the local Gradle cache.

The default is `1.21.1-neoforge` with all modules. Open Settings → Arbitration Lab → **Capability self-check**
(or the tool console) to verify the capability layer without the agent.

## What it gives you

- **Three ways to ask for a turn, side by side** — one claims by crosshair, one by held item, one by wake word, each with its own priority so the winner is obvious.
- **A visible lease** — how long a winner keeps the turn can be switched, including never, so you can watch ownership expire or persist.
- **Editable wake words** — the default set can be replaced from the bench page.
- **Nothing of its own to say** — a stand-in answers with its name and ownership, nothing else.

## License and credits

This mod is open source under the GNU Lesser General Public License v3.0 (© 2026 Ero-Dragon).

See [Intake](../Tianshu-intake/README.md) for the arbitration itself, and the [IA participant guide](../Tianshu-intake/tianshu-intake/doc/ia/IA_外部模组仲裁接入说明.md) for writing a participant of your own.