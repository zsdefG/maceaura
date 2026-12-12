package dev.maceaura;

import dev.macekill.api.Setting;
import dev.macekill.api.SettingGroup;

import java.util.List;

/**
 * Every knob the mod has: plain fields the combat code reads directly, plus NightX rows.
 *
 * <p>The rows are thin getter/setter views over the fields, which is what lets the NightX screen
 * draw and persist them (it writes every registered setting to
 * {@code config/macekill/nightx.json} on close). Defaults are the ones MaceAura 1.9.6 shipped with;
 * double-strike stays off.</p>
 */
final class AuraSettings {

    enum Mode { MAX_DPS, CHARGED, BY_HAND }

    enum Priority { LOWEST_HEALTH, CLOSEST, CROSSHAIR }

    /** Master switch, driven by the row in the tab or by the toggle key mapping. */
    boolean enabled = true;


    // general
    Mode mode = Mode.MAX_DPS;
    boolean melee = true;
    boolean tp = true;
    boolean rotate = true;
    boolean multiTarget = false;
    boolean silentRotation = true;
    boolean pauseOnUse = true;
    int hitInterval = 10;
    boolean autoRetry = true;
    boolean skipInvulnerable = true;

    // targeting
    double range = 3.8;
    double wallsRange = 3.8;
    double fov = 180.0;
    boolean requireSight = true;
    Priority priority = Priority.LOWEST_HEALTH;
    boolean ignoreTamed = true;
    boolean ignoreNamed = false;
    boolean ignoreInvisible = false;
    int switchDelay = 10;
    boolean sticky = true;

    // charge
    boolean chargeEnabled = true;
    boolean autoCharge = false;
    double autoChargeMax = 34.0;
    boolean smartCharge = true;
    double smashBase = 5.0;
    double smashBonusPerBlock = 4.0;
    double enchantDamageBonus = 0.0;
    int elytraSwapTicks = 4;
    double macekillSpoofHeight = 29.0;
    double chargeMax = 120.0;
    double chargeRelease = 1.5;
    int chargeStep = 9;
    int chargeBurst = 3;
    boolean chargeAim = true;
    boolean chargeElytra = true;
    double chargeSpeed = 1.0;
    boolean chargeShowHeight = true;
    boolean chargeMessages = true;

    // teleport
    double tpRange = 12.0;
    boolean tpSticky = false;
    int tpSwitchDelay = 10;
    boolean tpSmash = true;
    double tpSmashHeight = 9.0;
    double tpSmashRange = 6.0;
    boolean tpPathCheck = true;
    boolean tpSameLevel = false;
    boolean tpPreview = false;
    boolean tpReport = false;
    TpStrike.Mode tpMode = TpStrike.Mode.OVER_HEAD;

    // effects (t10 defaults)
    boolean damageNumbers = true;
    boolean landingRing = true;
    boolean rhythmRing = true;
    boolean shieldToast = true;
    boolean stats = true;
    boolean doubleStrike = false;
    double doubleStrikeRange = 6.0;
    int accent = 0xFF7C5CFF;
    double hudScale = 1.0;
    int hudOffsetX = 0;
    int hudOffsetY = 0;
    boolean alignTiming = true;

    private final SettingGroup general = new SettingGroup("general", "常规");
    private final SettingGroup targetingGroup = new SettingGroup("targeting", "目标选择");
    private final SettingGroup chargeGroup = new SettingGroup("charge", "蓄力");
    private final SettingGroup teleportGroup = new SettingGroup("teleport", "传送打击");
    private final SettingGroup effectsGroup = new SettingGroup("effects", "战斗反馈");
    private final List<SettingGroup> groups = List.of(general, chargeGroup, teleportGroup, effectsGroup);

    AuraSettings() {
        general.add(Setting.bool("enabled", "启用 Aura", () -> enabled, v -> enabled = v))
                .add(Setting.key("toggle-key", "开关热键",
                        () -> MaceAuraClient.toggleBinding,
                        v -> {
                            MaceAuraClient.toggleBinding = v;
                            MaceAuraClient.TOGGLE_KEY.setKey(v);
                        }))
                .add(Setting.choice("mode", "模式", Mode.values(), () -> mode, v -> mode = v))
                .add(Setting.bool("melee", "近战挥击", () -> melee, v -> melee = v))
                .add(Setting.bool("tp", "传送打击", () -> tp, v -> tp = v))
                .add(Setting.bool("rotate", "自动转向", () -> rotate, v -> rotate = v))
                .add(Setting.bool("multi-target", "多目标切换", () -> multiTarget, v -> multiTarget = v))
                .add(Setting.bool("silent-rotation", "静默转向（视角不变）", () -> silentRotation, v -> silentRotation = v))
                .add(Setting.bool("pause-on-use", "使用物品时暂停", () -> pauseOnUse, v -> pauseOnUse = v))
                .add(Setting.integer("hit-interval", "挥击间隔", 4, 40, () -> hitInterval, v -> hitInterval = v))
                .add(Setting.bool("auto-retry", "空刀补刀", () -> autoRetry, v -> autoRetry = v))
                .add(Setting.bool("skip-invulnerable", "跳过无敌帧目标", () -> skipInvulnerable, v -> skipInvulnerable = v));

        targetingGroup.add(Setting.decimal("range", "近战距离", 1.0, 6.0, 0.1, () -> range, v -> range = v))
                .add(Setting.decimal("walls-range", "隔墙距离", 1.0, 6.0, 0.1, () -> wallsRange, v -> wallsRange = v))
                .add(Setting.decimal("fov", "视野角度", 30.0, 360.0, 5.0, () -> fov, v -> fov = v))
                .add(Setting.bool("require-sight", "需要视线", () -> requireSight, v -> requireSight = v))
                .add(Setting.choice("priority", "优先级", Priority.values(), () -> priority, v -> priority = v))
                .add(Setting.bool("ignore-tamed", "忽略已驯服", () -> ignoreTamed, v -> ignoreTamed = v))
                .add(Setting.bool("ignore-named", "忽略命名生物", () -> ignoreNamed, v -> ignoreNamed = v))
                .add(Setting.bool("ignore-invisible", "忽略隐身", () -> ignoreInvisible, v -> ignoreInvisible = v))
                .add(Setting.integer("switch-delay", "切换延迟", 0, 200, () -> switchDelay, v -> switchDelay = v))
                .add(Setting.bool("sticky", "粘性锁定", () -> sticky, v -> sticky = v));

        chargeGroup.add(Setting.bool("charge-enabled", "启用蓄力", () -> chargeEnabled, v -> chargeEnabled = v))
                .add(Setting.bool("auto-charge", "自动蓄力（无需按住攻击键）", () -> autoCharge, v -> autoCharge = v))
                .add(Setting.decimal("auto-charge-max", "自动蓄力高度", 4.0, 120.0, 1.0,
                        () -> autoChargeMax, v -> autoChargeMax = v))
                .add(Setting.bool("smart-charge", "MaxDPS 自动选高度", () -> smartCharge, v -> smartCharge = v))
                .add(Setting.decimal("smash-base", "重锤基础伤害", 1.0, 20.0, 0.5, () -> smashBase, v -> smashBase = v))
                .add(Setting.decimal("smash-per-block", "每格下落加成", 1.0, 10.0, 0.5,
                        () -> smashBonusPerBlock, v -> smashBonusPerBlock = v))
                .add(Setting.decimal("enchant-damage", "附魔额外伤害(锋利/亡灵杀手)", 0.0, 20.0, 0.5,
                        () -> enchantDamageBonus, v -> enchantDamageBonus = v))
                .add(Setting.integer("elytra-swap-ticks", "换鞘翅耗时(tick)", 0, 20, () -> elytraSwapTicks, v -> elytraSwapTicks = v))
                .add(Setting.decimal("macekill-spoof-height", "MaceKill 普通砸击高度", 0.0, 60.0, 1.0,
                        () -> macekillSpoofHeight, v -> macekillSpoofHeight = v))
                .add(Setting.decimal("charge-max", "蓄力上限", 12.0, 1000.0, 1.0, () -> chargeMax, v -> chargeMax = v))
                .add(Setting.decimal("release-height", "释放高度", 0.5, 4.0, 0.1, () -> chargeRelease, v -> chargeRelease = v))
                .add(Setting.integer("charge-step", "每 tick 格数", 1, 12, () -> chargeStep, v -> chargeStep = v))
                .add(Setting.integer("charge-burst", "每 tick 包数", 1, 4, () -> chargeBurst, v -> chargeBurst = v))
                .add(Setting.bool("charge-aim", "蓄力锁定准星", () -> chargeAim, v -> chargeAim = v))
                .add(Setting.bool("elytra-boost", "鞘翅加速", () -> chargeElytra, v -> chargeElytra = v))
                .add(Setting.decimal("charge-speed", "预算倍率", 0.5, 1.5, 0.05, () -> chargeSpeed, v -> chargeSpeed = v))
                .add(Setting.bool("show-height", "显示当前高度", () -> chargeShowHeight, v -> chargeShowHeight = v))
                .add(Setting.bool("messages", "蓄力提示", () -> chargeMessages, v -> chargeMessages = v));

        teleportGroup.add(Setting.decimal("tp-range", "传送距离", 4.0, 40.0, 0.5, () -> tpRange, v -> tpRange = v))
                .add(Setting.bool("tp-sticky", "传送粘性锁定", () -> tpSticky, v -> tpSticky = v))
                .add(Setting.integer("tp-switch-delay", "传送切换延迟", 0, 200, () -> tpSwitchDelay, v -> tpSwitchDelay = v))
                .add(Setting.bool("tp-smash", "传送重锤下落", () -> tpSmash, v -> tpSmash = v))
                .add(Setting.decimal("tp-smash-height", "下落高度", 4.0, 60.0, 1.0, () -> tpSmashHeight, v -> tpSmashHeight = v))
                .add(Setting.decimal("tp-smash-range", "下落范围", 1.0, 8.0, 0.5, () -> tpSmashRange, v -> tpSmashRange = v))
                .add(Setting.bool("tp-path-check", "路径检查", () -> tpPathCheck, v -> tpPathCheck = v))
                .add(Setting.bool("tp-same-level", "同层检查", () -> tpSameLevel, v -> tpSameLevel = v))
                .add(Setting.bool("tp-preview", "预览模式", () -> tpPreview, v -> tpPreview = v))
                .add(Setting.bool("tp-report", "报告拒绝原因", () -> tpReport, v -> tpReport = v))
                .add(Setting.choice("tp-mode", "越头方式", TpStrike.Mode.values(), () -> tpMode, v -> tpMode = v));

        effectsGroup.add(Setting.bool("damage-numbers", "浮动伤害数字", () -> damageNumbers, v -> damageNumbers = v))
                .add(Setting.bool("landing-ring", "落点预测环", () -> landingRing, v -> landingRing = v))
                .add(Setting.bool("rhythm-ring", "双拍节奏环", () -> rhythmRing, v -> rhythmRing = v))
                .add(Setting.bool("shield-toast", "破盾连携提示", () -> shieldToast, v -> shieldToast = v))
                .add(Setting.bool("stats", "统计", () -> stats, v -> stats = v))
                .add(Setting.bool("double-strike", "二段跳劈", () -> doubleStrike, v -> doubleStrike = v))
                .add(Setting.decimal("double-strike-range", "二段距离", 3.0, 6.0, 0.5, () -> doubleStrikeRange, v -> doubleStrikeRange = v))
                .add(Setting.color("accent", "强调色", () -> accent, v -> accent = v))
                .add(Setting.decimal("hud-scale", "缩放", 0.5, 2.0, 0.05, () -> hudScale, v -> hudScale = v))
                .add(Setting.integer("hud-offset-x", "水平偏移", -200, 200, () -> hudOffsetX, v -> hudOffsetX = v))
                .add(Setting.integer("hud-offset-y", "垂直偏移", -200, 200, () -> hudOffsetY, v -> hudOffsetY = v))
                .add(Setting.bool("align-timing", "节奏预判释放", () -> alignTiming, v -> alignTiming = v));
    }

    List<SettingGroup> groups() {
        return groups;
    }
}
