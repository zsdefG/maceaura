# MaceAura

> 中文文档 / Chinese: [README.zh-CN.md](README.zh-CN.md)

**MaceKill add-on** (not a standalone mod). Adds three ways to land a mace smash - normal melee, a teleport strike, and a hold-to-charge drop - plus floating damage numbers, landing prediction, a rhythm ring and shield-break overlays.

All UI and settings come from the NightX screen provided by [MaceKill](https://github.com/zsdefG/macekill).

## Requirements

- [MaceKill](https://github.com/zsdefG/macekill) **>= 2.0.13**
- Minecraft 1.21.1, Fabric Loader, Fabric API, Java 21

Without MaceKill the mod refuses to load.

## Features

- **Modes**: `MAX_DPS`, `CHARGED`, `BY_HAND`
- **Charge controller**: climbs with the elytra, drops on a target, restores the chestplate
- **Auto height**: sized from the target's health and the mace's enchantments (Density read automatically, flat enchant bonus configurable)
- **Target provider**: when [MaceTarget](https://github.com/zsdefG/macetarget) is installed, its filters and lock drive melee, teleport strike and charge targeting; otherwise the built-in picker is used
- **HUD**: damage numbers, landing ring, charge bar, stats panel

## Usage

Open the shared GUI with **F12** (or `/macekill gui`), then switch to the `MaceAura ·插件` tab.

## Legacy builds

Older versions (including the pre-add-on 1.9.x / 1.14.x builds) are archived in [zsdefG/macekill-legacy](https://github.com/zsdefG/macekill-legacy).

## License

MIT.
