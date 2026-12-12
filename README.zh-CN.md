# MaceAura（MaceKill 插件）

**MaceKill 插件，不是独立模组**。提供三种重锤用法（普通近战、传送打击、按住蓄力下落），以及浮动伤害数字、落点预测环、节奏环和破盾提示。

全部界面与设置都由 [MaceKill](https://github.com/zsdefG/macekill) 的 NightX 界面提供。

## 环境要求

- [MaceKill](https://github.com/zsdefG/macekill) **>= 2.0.13**
- Minecraft 1.21.1、Fabric Loader、Fabric API、Java 21

未安装 MaceKill 时本模组拒绝加载。

## 功能

- **模式**：`MAX_DPS`、`CHARGED`、`BY_HAND`
- **蓄力控制器**：穿鞘翅爬升、对目标下落、落地后自动换回胸甲
- **自动选高度**：按目标血量与重锤附魔计算（自动读取密度；锋利/亡灵杀手可手动填加成）
- **索敌对接**：装了 [MaceTarget](https://github.com/zsdefG/macetarget) 时，近战、传送打击、蓄力锁定与落地全部使用它的过滤与锁定；未装则回退内置索敌
- **HUD**：伤害数字、落点环、蓄力条、统计面板

## 使用

按 **F12**（或 `/macekill gui`）打开共享界面，切到 `MaceAura ·插件` 页。

## 旧版本

见 [zsdefG/macekill-legacy](https://github.com/zsdefG/macekill-legacy)。

## 许可证

MIT。
