package dev.maceaura;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.macekill.api.HudService;
import dev.macekill.api.MaceApi;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;

/**
 * NightX/HudService implementation of {@link AuraUi}.
 *
 * <p>Everything the combat code wants to show ends up here: projected overhead markers (damage,
 * crit, shield break, miss), the charge target's box, the landing ring, the rhythm track, the
 * charge bar with release countdown and the shield-break toast. It draws through the two listeners
 * the client registers, so it never installs a render hook of its own.</p>
 *
 * <p>Status colours follow {@link AuraUi}: green = can hit, yellow = charging, red = danger or a
 * refused state, neutral = idle. Lines are single rotated quads ({@link HudService#line}) and all
 * projection goes through one matrix-backed {@link HudService.Projector} per frame with reusable
 * buffers; formatted labels are rebuilt only when the displayed digits change.</p>
 */
final class NightXUi implements AuraUi {

    private static final int MAX_NUMBERS = 12;
    private static final long NUMBER_LIFE_MS = 1000L;
    private static final int RING_SEGMENTS = 24;
    private static final int[][] BOX_EDGES = {{0, 1}, {1, 2}, {2, 3}, {3, 0}, {4, 5}, {5, 6},
            {6, 7}, {7, 4}, {0, 4}, {1, 5}, {2, 6}, {3, 7}};
    private static final int SHIELD_COLOR = 0xFF7CD8FF;
    private static final long SHIELD_COOLDOWN_MS = 5000L;
    private static final long CUE_FLASH_MS = 350L;

    /** One overhead floating marker: damage number, crit tag, shield break or miss. */
    private record Marker(Vec3 at, String text, long born, int rgb, float scale, double rise) {
    }

    private final AuraSettings settings;
    private final Deque<Marker> numbers = new ArrayDeque<>(MAX_NUMBERS);

    private Vec3 ringCenter;
    private double ringNear = 0.6;
    private double ringFar = 0.9;
    private boolean ringImminent;
    private LivingEntity boxTarget;

    private LivingEntity rhythmTarget;
    private long shieldMillis = -1L;

    /** Charge feedback: shown as a number plus a bar so the climb is visible even though the
     *  client's own position never moves (the climb only exists on the server). */
    private boolean chargeActive;
    private double chargeHeight;
    private double chargeMax;
    private boolean chargeDescending;
    private double releaseRemaining = Double.NaN;

    /** Attack cooldown lane for the rhythm track. */
    private int attackCooldownLeft;
    private int attackCooldownTotal = 1;

    /** Release countdown threshold flash (index 0 = 2.0, 1 = 1.0, 2 = 0.5 blocks). */
    private long cueFlashUntil;
    private int cueFlashIndex = -1;

    /** One-line combat status drawn at the bottom-left, coloured by the status state. */
    private String statusLine = "";
    private int statusColor = COLOR_NEUTRAL;

    // Reusable per-frame scratch: the HUD runs every frame, so projecting a corner or copying a
    // projected point must not allocate.
    private final float[] screen = new float[2];
    private final float[] boxX = new float[8];
    private final float[] boxY = new float[8];
    private final boolean[] boxOn = new boolean[8];
    private final double[] cornerX = new double[8];
    private final double[] cornerY = new double[8];
    private final double[] cornerZ = new double[8];
    private final float[] ringX = new float[RING_SEGMENTS + 1];
    private final float[] ringY = new float[RING_SEGMENTS + 1];
    private final boolean[] ringOn = new boolean[RING_SEGMENTS + 1];

    // Formatted labels, rebuilt only when the digits shown change.
    private String chargeLabel = "";
    private int chargeLabelTenths = Integer.MIN_VALUE;
    private int chargeLabelMax = Integer.MIN_VALUE;
    private boolean chargeLabelDescending;
    private boolean chargeLabelCountdown;
    private int chargeLabelRemainingTenths = Integer.MIN_VALUE;
    private String shieldLabel = "";
    private long shieldTenths = Long.MIN_VALUE;

    NightXUi(AuraSettings settings) {
        this.settings = settings;
    }

    void status(String text, int color) {
        this.statusLine = text == null ? "" : text;
        this.statusColor = color;
    }

    @Override
    public void hit(LivingEntity target, float amount, boolean crit) {
        if (!settings.damageNumbers || target == null || amount < 0.05F) {
            return;
        }
        spawn(overhead(target, 0.25), "-" + trim(amount) + (crit ? " 暴击" : ""),
                crit ? COLOR_CHARGING : 0xFFFFFF, crit ? 1.15F : 1.0F, 0.0);
    }

    @Override
    public void miss(LivingEntity target) {
        if (!settings.damageNumbers || target == null) {
            return;
        }
        spawn(overhead(target, 0.35), "空刀 MISS", COLOR_DANGER, 1.0F, 2.0);
    }

    private static Vec3 overhead(LivingEntity target, double extraY) {
        return target.position().add(0.0, target.getBbHeight() * 0.6 + extraY, 0.0);
    }

    private void spawn(Vec3 at, String text, int rgb, float scale, double rise) {
        while (numbers.size() >= MAX_NUMBERS) {
            numbers.removeFirst();
        }
        numbers.addLast(new Marker(at, text, System.currentTimeMillis(), rgb & 0xFFFFFF, scale, rise));
    }

    private static String trim(float amount) {
        if (Math.abs(amount - Math.round(amount)) < 0.05F) {
            return Integer.toString(Math.round(amount));
        }
        return String.format(Locale.ROOT, "%.1f", amount);
    }

    @Override
    public void landing(Vec3 center, double nearRadius, double farRadius, boolean imminent,
                        LivingEntity target) {
        ringCenter = center;
        ringNear = nearRadius;
        ringFar = farRadius;
        ringImminent = imminent;
        boxTarget = target;
    }

    @Override
    public void landingOff() {
        ringCenter = null;
        ringImminent = false;
        boxTarget = null;
    }

    @Override
    public void rhythm(LivingEntity target) {
        rhythmTarget = target;
    }

    @Override
    public void cooldown(int ticksLeft, int totalTicks) {
        attackCooldownLeft = Math.max(0, ticksLeft);
        attackCooldownTotal = Math.max(1, totalTicks);
    }

    @Override
    public void shieldBreak(LivingEntity target, long millis) {
        shieldMillis = millis;
        if (target != null && settings.damageNumbers) {
            spawn(overhead(target, 0.55), "破盾", SHIELD_COLOR, 1.05F, 6.0);
        }
    }

    @Override
    public void charge(boolean active, double height, double max, boolean descending,
                       double releaseRemaining) {
        chargeActive = active && settings.chargeShowHeight;
        chargeHeight = height;
        chargeMax = Math.max(1.0, max);
        chargeDescending = descending;
        this.releaseRemaining = releaseRemaining;
    }

    @Override
    public void releaseCue(int index, double remaining) {
        cueFlashUntil = System.currentTimeMillis() + CUE_FLASH_MS;
        cueFlashIndex = index;
    }

    @Override
    public void clear() {
        numbers.clear();
        landingOff();
        rhythmTarget = null;
        shieldMillis = -1L;
        attackCooldownLeft = 0;
        attackCooldownTotal = 1;
        releaseRemaining = Double.NaN;
        cueFlashUntil = 0L;
        cueFlashIndex = -1;
    }

    // ---------------------------------------------------------------- 2D

    void render2D(GuiGraphics graphics, float tickDelta) {
        Minecraft minecraft = Minecraft.getInstance();
        HudService.Projector projector = MaceApi.hud().projector();
        if (minecraft.player == null || minecraft.level == null || projector == null) {
            return;
        }
        long now = System.currentTimeMillis();

        if (!statusLine.isEmpty()) {
            graphics.drawString(minecraft.font, statusLine, 6, graphics.guiHeight() - 22, statusColor, true);
        }

        // Markers are appended in time order, so the expired ones sit at the front.
        while (!numbers.isEmpty() && now - numbers.peekFirst().born() > NUMBER_LIFE_MS) {
            numbers.removeFirst();
        }
        for (Marker marker : numbers) {
            if (!projector.project(marker.at().x, marker.at().y, marker.at().z, screen)) {
                continue;
            }
            long age = now - marker.born();
            float fade = Math.max(0F, Math.min(1F, 1F - age / (float) NUMBER_LIFE_MS));
            int argb = ((int) (fade * 255) << 24) | (marker.rgb() & 0xFFFFFF);
            double scale = Math.max(0.5, settings.hudScale) * marker.scale();
            double rise = marker.rise() + (age / (double) NUMBER_LIFE_MS) * 14.0 * scale;
            int width = minecraft.font.width(marker.text());
            PoseStack pose = graphics.pose();
            pose.pushPose();
            pose.translate(screen[0], screen[1] - 6 * scale - rise, 0.0F);
            pose.scale((float) scale, (float) scale, 1.0F);
            graphics.drawString(minecraft.font, marker.text(), -width / 2, 0, argb, true);
            pose.popPose();
        }

        if (chargeActive) {
            drawChargeBar(graphics, minecraft, now);
        }
        if (settings.landingRing && ringCenter != null) {
            int tone = ringImminent ? COLOR_READY : COLOR_CHARGING;
            drawRing(graphics, projector, ringCenter, ringFar,
                    ringImminent ? COLOR_READY : 0x99FFD166);
            drawRing(graphics, projector, ringCenter, ringNear,
                    ringImminent ? COLOR_READY : 0xCCFFD166);
            if (boxTarget != null && boxTarget.isAlive()) {
                drawBox(graphics, projector, boxTarget, tone);
            }
        } else if (settings.landingRing && boxTarget != null && boxTarget.isAlive()) {
            drawBox(graphics, projector, boxTarget, COLOR_CHARGING);
        }

        if (settings.rhythmRing) {
            drawRhythmTrack(graphics, minecraft, now);
        }

        if (settings.shieldToast && shieldMillis > 0L) {
            long age = now - shieldMillis;
            if (age >= 0L && age <= 1500L) {
                long tenths = (1500L - age + 50L) / 100L;
                if (tenths != shieldTenths) {
                    shieldTenths = tenths;
                    shieldLabel = String.format(Locale.ROOT, "破盾 → 重锤   剩余 %.1fs", tenths / 10.0);
                }
                hudText(graphics, minecraft, shieldLabel, 54, SHIELD_COLOR);
            }
        }
    }

    /** Bar plus label; colour follows the state palette and the label only re-formats on digit changes. */
    private void drawChargeBar(GuiGraphics graphics, Minecraft minecraft, long now) {
        double scale = Math.max(0.5, settings.hudScale);
        int barWidth = (int) (120 * scale);
        int barHeight = Math.max(2, (int) (4 * scale));
        int x = (graphics.guiWidth() - barWidth) / 2;
        int y = graphics.guiHeight() - (int) (78 * scale);
        boolean countdown = chargeDescending && settings.releaseCountdown
                && !Double.isNaN(releaseRemaining);
        int tone = chargeDescending && countdown && releaseRemaining <= 2.0
                ? COLOR_READY : COLOR_CHARGING;
        boolean flash = countdown && now < cueFlashUntil;
        int barRgb = flash ? 0xFFFFFF : tone;

        graphics.fill(x - 1, y - 1, x + barWidth + 1, y + barHeight + 1, 0x66000000);
        graphics.fill(x, y, x + barWidth, y + barHeight, 0x33FFFFFF);
        int filled = (int) (barWidth * Math.max(0.0, Math.min(1.0, chargeHeight / chargeMax)));
        graphics.fill(x, y, x + filled, y + barHeight, 0xFF000000 | (barRgb & 0xFFFFFF));

        int tenths = (int) Math.round(chargeHeight * 10.0);
        int maxRounded = (int) Math.round(chargeMax);
        int remTenths = Double.isNaN(releaseRemaining) ? Integer.MIN_VALUE
                : (int) Math.round(releaseRemaining * 10.0);
        if (tenths != chargeLabelTenths || maxRounded != chargeLabelMax
                || chargeDescending != chargeLabelDescending
                || countdown != chargeLabelCountdown || remTenths != chargeLabelRemainingTenths) {
            chargeLabelTenths = tenths;
            chargeLabelMax = maxRounded;
            chargeLabelDescending = chargeDescending;
            chargeLabelCountdown = countdown;
            chargeLabelRemainingTenths = remTenths;
            if (countdown) {
                chargeLabel = String.format(Locale.ROOT, "下落 %.1f 格 · 释放 %.1f 格",
                        chargeHeight, releaseRemaining);
            } else {
                chargeLabel = String.format(Locale.ROOT, "%s %.1f / %.0f 格",
                        chargeDescending ? "下落" : "蓄力", chargeHeight, chargeMax);
            }
        }
        int textWidth = minecraft.font.width(chargeLabel);
        int labelRgb = flash ? 0xFFFFFF : tone;
        graphics.pose().pushPose();
        graphics.pose().translate((graphics.guiWidth() - textWidth * (float) scale) / 2F,
                y - 10 * (float) scale, 0.0F);
        graphics.pose().scale((float) scale, (float) scale, 1.0F);
        graphics.drawString(minecraft.font, chargeLabel, 0, 0, 0xFF000000 | (labelRgb & 0xFFFFFF));
        if (flash) {
            String mark = cueFlashIndex < 0 ? "▲" : switch (cueFlashIndex) {
                case 0 -> "▲ 2.0";
                case 1 -> "▲ 1.0";
                default -> "▲ 0.5";
            };
            graphics.drawString(minecraft.font, mark, textWidth + 4, 0, 0xFFFFFFFF);
        }
        graphics.pose().popPose();
    }

    /** HUD row honouring hud-scale and both pixel offsets. */
    private void hudText(GuiGraphics graphics, Minecraft minecraft, String line, int baseY, int color) {
        double scale = Math.max(0.5, settings.hudScale);
        graphics.pose().pushPose();
        graphics.pose().scale((float) scale, (float) scale, 1.0F);
        graphics.drawString(minecraft.font, line,
                (int) ((6 + settings.hudOffsetX) / scale), (int) ((baseY + settings.hudOffsetY) / scale),
                color);
        graphics.pose().popPose();
    }

    /**
     * Compact rhythm track above the hotbar: four lanes on one timeline - attack cooldown, target
     * invulnerability window, charge progress (or descent-to-release), and shield-break cooldown.
     * Replaces the old single text row ("节奏 x.xxs") with a glanceable bar per lane.
     */
    private void drawRhythmTrack(GuiGraphics graphics, Minecraft minecraft, long now) {
        boolean shieldOn = shieldMillis > 0L && now - shieldMillis < SHIELD_COOLDOWN_MS;
        boolean hasTarget = rhythmTarget != null && rhythmTarget.isAlive();
        if (!hasTarget && !chargeActive && attackCooldownLeft <= 0 && !shieldOn) {
            return;
        }
        double scale = Math.max(0.5, settings.hudScale);
        final int W = 190;
        final int ROW = 9;
        final int H = ROW * 4;
        int pixelW = (int) Math.round(W * scale);
        int pixelH = (int) Math.round(H * scale);
        int x = (graphics.guiWidth() - pixelW) / 2 + settings.hudOffsetX;
        int y = graphics.guiHeight() - 24 - pixelH + settings.hudOffsetY;
        x = Math.max(4, Math.min(graphics.guiWidth() - pixelW - 4, x));
        y = Math.max(4, Math.min(graphics.guiHeight() - pixelH - 4, y));

        PoseStack pose = graphics.pose();
        pose.pushPose();
        pose.translate(x, y, 0.0F);
        pose.scale((float) scale, (float) scale, 1.0F);
        graphics.fill(0, 0, W, H, 0x66000000);

        float attackFraction = attackCooldownTotal <= 0 ? 1.0F
                : 1.0F - Math.max(0.0F, Math.min(1.0F,
                        attackCooldownLeft / (float) attackCooldownTotal));
        int attackColor = attackCooldownLeft <= 0 ? COLOR_READY : COLOR_CHARGING;
        drawTrackRow(graphics, minecraft, 0, ROW, W, "攻", attackFraction, attackColor);

        float iframeFraction = 0.0F;
        int iframeColor = COLOR_NEUTRAL;
        if (hasTarget) {
            int inv = Math.max(0, rhythmTarget.invulnerableTime - 10);
            iframeFraction = inv <= 0 ? 1.0F : Math.min(1.0F, inv / 10.0F);
            iframeColor = inv <= 0 ? COLOR_READY : COLOR_DANGER;
        }
        drawTrackRow(graphics, minecraft, 1, ROW, W, "帧", iframeFraction, iframeColor);

        float chargeFraction = 0.0F;
        int chargeColor = COLOR_NEUTRAL;
        if (chargeActive) {
            if (chargeDescending && settings.releaseCountdown && !Double.isNaN(releaseRemaining)) {
                chargeFraction = 1.0F - Math.max(0.0F, Math.min(1.0F,
                        (float) (releaseRemaining / 2.0)));
                chargeColor = releaseRemaining <= 2.0 ? COLOR_READY : COLOR_CHARGING;
            } else {
                chargeFraction = (float) Math.max(0.0, Math.min(1.0, chargeHeight / chargeMax));
                chargeColor = chargeDescending ? COLOR_READY : COLOR_CHARGING;
            }
        }
        drawTrackRow(graphics, minecraft, 2, ROW, W, "蓄", chargeFraction, chargeColor);

        float shieldFraction = 0.0F;
        int shieldColor = COLOR_NEUTRAL;
        if (shieldMillis > 0L) {
            long remaining = Math.max(0L, SHIELD_COOLDOWN_MS - (now - shieldMillis));
            shieldFraction = remaining / (float) SHIELD_COOLDOWN_MS;
            shieldColor = remaining > 0L ? SHIELD_COLOR : COLOR_NEUTRAL;
        }
        drawTrackRow(graphics, minecraft, 3, ROW, W, "盾", shieldFraction, shieldColor);
        pose.popPose();
    }

    private static void drawTrackRow(GuiGraphics graphics, Minecraft minecraft, int row, int rowH,
                                     int panelWidth, String label, float fraction, int color) {
        int top = row * rowH;
        graphics.drawString(minecraft.font, label, 2, top + 1,
                0xFF000000 | (color & 0xFFFFFF), false);
        int x0 = 13;
        int x1 = panelWidth - 3;
        int y0 = top + 3;
        int y1 = top + 5;
        graphics.fill(x0, y0, x1, y1, 0x33FFFFFF);
        int filled = x0 + (int) Math.round((x1 - x0) * Math.max(0.0F, Math.min(1.0F, fraction)));
        if (filled > x0) {
            graphics.fill(x0, y0, filled, y1, 0xFF000000 | (color & 0xFFFFFF));
        }
    }

    /**
     * The charge target's box, projected edge by edge - the 3D corner marks of 1.9.6, in 2D. Each
     * edge is one rotated quad instead of a pixel loop, so the box costs twelve fills a frame at
     * any zoom level.
     */
    private void drawBox(GuiGraphics graphics, HudService.Projector projector, LivingEntity target,
                         int color) {
        AABB box = target.getBoundingBox().inflate(0.05);
        double x0 = box.minX, x1 = box.maxX;
        double y0 = box.minY, y1 = box.maxY;
        double z0 = box.minZ, z1 = box.maxZ;
        // Corner order: 0..3 bottom (minX/minZ, maxX/minZ, maxX/maxZ, minX/maxZ), 4..7 top.
        cornerX[0] = x0; cornerY[0] = y0; cornerZ[0] = z0;
        cornerX[1] = x1; cornerY[1] = y0; cornerZ[1] = z0;
        cornerX[2] = x1; cornerY[2] = y0; cornerZ[2] = z1;
        cornerX[3] = x0; cornerY[3] = y0; cornerZ[3] = z1;
        cornerX[4] = x0; cornerY[4] = y1; cornerZ[4] = z0;
        cornerX[5] = x1; cornerY[5] = y1; cornerZ[5] = z0;
        cornerX[6] = x1; cornerY[6] = y1; cornerZ[6] = z1;
        cornerX[7] = x0; cornerY[7] = y1; cornerZ[7] = z1;
        for (int i = 0; i < 8; i++) {
            boxOn[i] = projector.project(cornerX[i], cornerY[i], cornerZ[i], screen);
            if (boxOn[i]) {
                boxX[i] = screen[0];
                boxY[i] = screen[1];
            }
        }
        for (int[] edge : BOX_EDGES) {
            if (boxOn[edge[0]] && boxOn[edge[1]]) {
                HudService.line(graphics, boxX[edge[0]], boxY[edge[0]],
                        boxX[edge[1]], boxY[edge[1]], color);
            }
        }
    }

    /** Projects a ground circle and draws it as short rotated quads. */
    private void drawRing(GuiGraphics graphics, HudService.Projector projector, Vec3 center,
                          double radius, int color) {
        for (int i = 0; i <= RING_SEGMENTS; i++) {
            double angle = (Math.PI * 2.0) * i / RING_SEGMENTS;
            double x = center.x + Math.cos(angle) * radius;
            double z = center.z + Math.sin(angle) * radius;
            ringOn[i] = projector.project(x, center.y, z, screen);
            if (ringOn[i]) {
                ringX[i] = screen[0];
                ringY[i] = screen[1];
            }
        }
        for (int i = 0; i < RING_SEGMENTS; i++) {
            if (ringOn[i] && ringOn[i + 1]) {
                HudService.line(graphics, ringX[i], ringY[i], ringX[i + 1], ringY[i + 1], color);
            }
        }
    }

    // ---------------------------------------------------------------- 3D

    /** 3D pass is intentionally empty: everything is projected in 2D so it needs no buffer setup. */
    void render3D() {
    }

}
