# MaceAura

> 中文文档 / Chinese: [README.zh-CN.md](README.zh-CN.md)

**MaceKill add-on** (not a standalone mod). Adds two ways to land a mace smash - a normal melee swing and a hold-to-charge drop - plus floating damage numbers, landing prediction, a rhythm ring and shield-break overlays.

All UI and settings come from the NightX screen provided by [MaceKill](https://github.com/zsdefG/macekill).

## Requirements

- [MaceKill](https://github.com/zsdefG/macekill) **>= 2.0.32**
- Minecraft 1.21.1, Fabric Loader, Fabric API, Java 21

Without MaceKill the mod refuses to load.

## Features

- **Modes**: `MAX_DPS`, `CHARGED`, `BY_HAND`
- **Charge controller**: climbs with the elytra, drops on a target, restores the chestplate
- **Auto height**: sized from the target's health and the mace's enchantments (Density read automatically, flat enchant bonus configurable)
- **Target provider**: when [MaceTarget](https://github.com/zsdefG/macetarget) is installed, its filters and lock drive melee and charge targeting; otherwise the built-in picker is used
- **HUD**: damage numbers, landing ring, charge bar, stats panel
- **Scene awareness** (on by default): identifies open field / indoors / water / elytra / vehicle / downhill / high latency every tick and tightens the charge ceiling, step, packets per tick and available attack paths (constraints only ever tighten, and stacked scenes take the strictest value)

## Usage

Open the shared GUI with **F12** (or `/macekill gui`), then switch to the `MaceAura ·插件` tab.

## Config profiles

- `/mace config save <file>` saves only MaceAura into `config/Mace_config/<file>.json`;
- `/mace config load <file>` restores MaceAura (or extracts it from an all-module bundle) with chat feedback, auto-backup and rollback; `/mace config list` lists summaries and file names tab-complete.

The MaceGUI config manager screen can also save/load it.

## Legacy builds

Older versions (including the pre-add-on 1.9.x / 1.14.x builds) are archived in [zsdefG/macekill-legacy](https://github.com/zsdefG/macekill-legacy).

## License

MIT.
