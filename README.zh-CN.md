# MaceAura（MaceKill 插件）

**MaceKill 插件，不是独立模组**。提供两种重锤用法（普通近战、按住蓄力下落），以及浮动伤害数字、落点预测环、节奏环和破盾提示。

全部界面与设置都由 [MaceKill](https://github.com/zsdefG/macekill) 的 NightX 界面提供。

## 环境要求

- [MaceKill](https://github.com/zsdefG/macekill) **>= 2.0.32**
- Minecraft 1.21.1、Fabric Loader、Fabric API、Java 21

未安装 MaceKill 时本模组拒绝加载。

## 功能

- **模式**：`MAX_DPS`、`CHARGED`、`BY_HAND`
- **蓄力控制器**：穿鞘翅爬升、对目标下落、落地后自动换回胸甲
- **自动选高度**：按目标血量与重锤附魔计算（自动读取密度；锋利/亡灵杀手可手动填加成）
- **索敌对接**：装了 [MaceTarget](https://github.com/zsdefG/macetarget) 时，近战、蓄力锁定与落地全部使用它的过滤与锁定；未装则回退内置索敌
- **HUD**：伤害数字、落点环、蓄力条、统计面板
- **场景感知**（默认开）：每 tick 识别室内 / 开阔 / 水域 / 鞘翅 / 载具 / 下坡 / 高延迟，按场景自动收紧蓄力上限、步长、每 tick 包数与可用攻击路径（只降不升，叠加取最严格）

## 战斗状态行

左下角 HUD 常驻显示当前模式、锁定目标与血量、预计伤害（基于护甲/附魔/盾牌/吸收/再生模型）以及升空进度或服务端冷却。

## 配置档案

- `/mace config save <文件名>`：只保存 MaceAura 模块设置到 `config/Mace_config/<文件名>.json`；
- `/mace config load <文件名>`：加载 MaceAura 设置（也接受全体配置并只提取 Aura 部分，加载前自动备份当前状态到 `_backup/`，失败回滚），聊天栏会输出结果；`/mace config list` 列出配置文件摘要，文件名支持 Tab 补全；
- 也可在 F12 → `MaceGUI` 页的配置管理界面保存/加载（支持单模块与全体两种文件）。

## 使用

按 **F12**（或 `/macekill gui`）打开共享界面，切到 `MaceAura ·插件` 页。

## 旧版本

见 [zsdefG/macekill-legacy](https://github.com/zsdefG/macekill-legacy)。

## 许可证

MIT。
