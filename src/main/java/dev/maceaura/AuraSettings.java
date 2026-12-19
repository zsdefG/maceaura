package dev.maceaura;

import dev.macekill.api.NightXDescriptions;
import dev.macekill.api.Setting;
import dev.macekill.api.SettingGroup;

import java.util.List;
import java.util.Map;

/**
 * Every knob the mod has: plain fields the combat code reads directly, plus NightX rows.
 *
 * <p>The rows are thin getter/setter views over the fields, which is what lets the NightX screen
 * draw and persist them (it writes every registered setting to
 * {@code config/macekill/nightx.json} on close). Defaults are the ones MaceAura 1.9.6 shipped with.</p>
 */
final class AuraSettings {

    enum Mode { MAX_DPS, CHARGED, BY_HAND }

    enum Priority { LOWEST_HEALTH, CLOSEST, CROSSHAIR }

    /** Master switch, driven by the row in the tab or by the toggle key mapping. */
    boolean enabled = true;


    // general
    Mode mode = Mode.MAX_DPS;
    boolean melee = true;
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
    int chargeBurst = 2;
    boolean chargeAim = true;
    boolean chargeElytra = true;
    double chargeSpeed = 1.0;
    boolean chargeShowHeight = true;
    boolean chargeMessages = true;

    // effects (t10 defaults)
    boolean damageNumbers = true;
    boolean landingRing = true;
    boolean rhythmRing = true;
    boolean shieldToast = true;
    boolean stats = true;
    int accent = 0xFF7C5CFF;
    double hudScale = 1.0;
    int hudOffsetX = 0;
    int hudOffsetY = 0;
    boolean alignTiming = true;
    boolean releaseCountdown = true;
    boolean releaseSound = true;

    // scene awareness (conservative automatic parameter switching)
    boolean sceneAware = true;
    int scenePingThreshold = 150;
    int sceneHeadroom = 8;

    private final SettingGroup general = new SettingGroup("general", "常规");
    private final SettingGroup targetingGroup = new SettingGroup("targeting", "目标选择");
    private final SettingGroup chargeGroup = new SettingGroup("charge", "蓄力");
    private final SettingGroup effectsGroup = new SettingGroup("effects", "战斗反馈");
    private final SettingGroup sceneGroup = new SettingGroup("scene", "场景感知");
    private final List<SettingGroup> groups = List.of(general, targetingGroup, chargeGroup,
            effectsGroup, sceneGroup);

    AuraSettings() {
        general.add(Setting.bool("enabled", "启用 Aura", () -> enabled, v -> enabled = v))
                .add(Setting.key("toggle-key", "开关热键",
                        () -> MaceAuraClient.toggleBinding,
                        v -> {
                            MaceAuraClient.toggleBinding = v;
                            MaceAuraClient.TOGGLE_KEY.setKey(v);
                        }))
                .add(Setting.choice("mode", "模式", Mode.values(), () -> mode, v -> applyMode(v)))
                .add(Setting.bool("melee", "近战挥击", () -> melee, v -> melee = v))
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

        chargeGroup.add(Setting.bool("charge-enabled", "启用升空下落（蓄力）", () -> chargeEnabled, v -> chargeEnabled = v))
                .add(Setting.bool("auto-charge", "自动升空下落（无需按住攻击键）", () -> autoCharge, v -> autoCharge = v))
                .add(Setting.decimal("auto-charge-max", "自动升空高度", 4.0, 120.0, 1.0,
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
                .add(Setting.decimal("charge-max", "升空高度上限", 12.0, 1000.0, 1.0, () -> chargeMax, v -> chargeMax = v))
                .add(Setting.decimal("release-height", "释放高度", 0.5, 4.0, 0.1, () -> chargeRelease, v -> chargeRelease = v))
                .add(Setting.integer("charge-step", "每 tick 格数", 1, 12, () -> chargeStep, v -> chargeStep = v))
                .add(Setting.integer("charge-burst", "每 tick 包数（1-2）", 1, 2, () -> chargeBurst, v -> chargeBurst = v))
                .add(Setting.bool("charge-aim", "升空锁定准星", () -> chargeAim, v -> chargeAim = v))
                .add(Setting.bool("elytra-boost", "鞘翅加速", () -> chargeElytra, v -> chargeElytra = v))
                .add(Setting.decimal("charge-speed", "预算倍率", 0.5, 1.5, 0.05, () -> chargeSpeed, v -> chargeSpeed = v))
                .add(Setting.bool("show-height", "显示当前高度", () -> chargeShowHeight, v -> chargeShowHeight = v))
                .add(Setting.bool("messages", "升空提示", () -> chargeMessages, v -> chargeMessages = v));

        effectsGroup.add(Setting.bool("damage-numbers", "头顶战斗标记", () -> damageNumbers, v -> damageNumbers = v))
                .add(Setting.bool("landing-ring", "落点预测环", () -> landingRing, v -> landingRing = v))
                .add(Setting.bool("rhythm-ring", "节奏轨道", () -> rhythmRing, v -> rhythmRing = v))
                .add(Setting.bool("shield-toast", "破盾连携提示", () -> shieldToast, v -> shieldToast = v))
                .add(Setting.bool("release-countdown", "释放倒计时", () -> releaseCountdown, v -> releaseCountdown = v))
                .add(Setting.bool("release-sound", "释放音频提示", () -> releaseSound, v -> releaseSound = v))
                .add(Setting.bool("stats", "统计", () -> stats, v -> stats = v))
                .add(Setting.color("accent", "强调色", () -> accent, v -> accent = v))
                .add(Setting.decimal("hud-scale", "缩放", 0.5, 2.0, 0.05, () -> hudScale, v -> hudScale = v))
                .add(Setting.integer("hud-offset-x", "水平偏移", -200, 200, () -> hudOffsetX, v -> hudOffsetX = v))
                .add(Setting.integer("hud-offset-y", "垂直偏移", -200, 200, () -> hudOffsetY, v -> hudOffsetY = v))
                .add(Setting.bool("align-timing", "节奏预判释放", () -> alignTiming, v -> alignTiming = v));

        sceneGroup.add(Setting.bool("scene-aware", "场景感知（自动切换保守参数）", () -> sceneAware, v -> sceneAware = v))
                .add(Setting.integer("scene-ping-threshold", "高延迟阈值 (ms)", 80, 500,
                        () -> scenePingThreshold, v -> scenePingThreshold = v))
                .add(Setting.integer("scene-headroom", "室内净空阈值 (格)", 4, 16,
                        () -> sceneHeadroom, v -> sceneHeadroom = v));

        NightXDescriptions.apply(groups, Map.ofEntries(
                Map.entry("enabled", "Aura 插件总开关；MaceKill 宿主关闭时不会生效"),
                Map.entry("toggle-key", "切换 Aura 开关的按键，可在界面里按键改绑"),
                Map.entry("mode", "战斗模式：MAX_DPS 自动连击 / CHARGED 升空下落 / BY_HAND 仅在手动攻击时介入"),
                Map.entry("range", "近战索敌距离（眼睛到碰撞箱）"),
                Map.entry("walls-range", "隔墙仍可被索敌的最大距离"),
                Map.entry("charge-enabled", "启用升空下落：按住攻击键（含挖方块）约 0.25 秒即自动爬升、锁定 12 格内最近目标并自动下落攻击"),
                Map.entry("auto-charge", "无需按住攻击键自动发起升空下落（BY_HAND 手动模式下强制不生效，只认真实按键）"),
                Map.entry("auto-charge-max", "自动升空下落允许的最高高度"),
                Map.entry("smart-charge", "MAX_DPS 下按目标血量/护甲计算刚好击杀的升空高度"),
                Map.entry("charge-max", "手动蓄力的高度上限（以设置为准，不再硬编码 300 格）"),
                Map.entry("release-height", "下落阶段离目标多高时松手释放"),
                Map.entry("charge-step", "爬升阶段每 tick 上升的格数（实际按安全包络自动限幅：无鞘翅最高 9、有鞘翅 12）"),
                Map.entry("charge-burst", "爬升阶段每 tick 发出的移动包数量，仅 1-2；≥3 会让两个客户端 tick 叠进同一服务端 tick 超过 5 包上限而被拉回"),
                Map.entry("charge-aim", "升空过程中按准星选择锁定目标"),
                Map.entry("elytra-boost", "爬升时临时穿鞘翅借用 300 倍移动预算加速"),
                Map.entry("charge-speed", "移动预算使用倍率（0.5~1.5）"),
                Map.entry("damage-numbers", "在目标头顶显示伤害、暴击、破盾、空刀（miss）标记"),
                Map.entry("landing-ring", "升空时预测落点并绘制圆环（绿=可命中 / 黄=蓄力中）"),
                Map.entry("rhythm-ring", "底部小型节奏轨道：攻击冷却、目标无敌帧、蓄力进度、破盾冷却统一时间线"),
                Map.entry("shield-toast", "MaceKill 破盾成功后提示可接连携重锤"),
                Map.entry("release-countdown", "下落阶段显示距离释放高度的倒计时；接近释放高度时细化步长以便逐档提示"),
                Map.entry("release-sound", "距离释放高度 2.0 / 1.0 / 0.5 格时各播放一次提示音"),
                Map.entry("hud-scale", "Aura HUD 整体缩放"),
                Map.entry("hud-offset-x", "Aura HUD 水平偏移"),
                Map.entry("hud-offset-y", "Aura HUD 垂直偏移"),
                Map.entry("scene-aware", "场景感知：识别室内/开阔/水域/鞘翅/载具/下坡/高延迟，自动收紧蓄力高度、步长、包数和可用攻击路径；关闭后始终使用基准参数"),
                Map.entry("scene-ping-threshold", "平滑延迟超过该值时按高延迟保守参数运行（步长≤6、每tick 1 包、上限×0.6）"),
                Map.entry("scene-headroom", "露天但头顶净空低于该值时按室内处理（上限×0.5、步长≤6）")));
    }

    /**
     * Keeps mode and the melee enable flag coherent. Picking MAX_DPS or CHARGED re-enables melee
     * so a previous state cannot leave the only targeting path off; BY_HAND leaves the charge flow
     * switches alone because the player is attacking manually.
     */
    private void applyMode(Mode next) {
        if (next == null) {
            return;
        }
        this.mode = next;
        if (next == Mode.BY_HAND) {
            // BY_HAND only stops Aura's automatic melee swings. The hold-to-charge flow has its
            // own charge-enabled / auto-charge switches and must stay usable here: holding the
            // attack key still climbs, locks the target and drops. Touching those switches here
            // is what made charging silently dead after picking BY_HAND.
            return;
        }
        if (!melee) {
            melee = true;
        }
        if (next == Mode.CHARGED) {
            chargeEnabled = true;
            autoCharge = true;
        }
    }

    List<SettingGroup> groups() {
        return groups;
    }
}
