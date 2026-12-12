package dev.maceaura;

import dev.macekill.api.HudService;
import dev.macekill.api.MaceApi;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;

/**
 * NightX/HudService implementation of {@link AuraUi}.
 *
 * <p>Everything the combat code wants to show ends up here: projected damage numbers, the charge
 * target's box, the landing ring, the rhythm countdown and the shield-break table. It draws through
 * the two listeners the client registers, so it never installs a render hook of its own.</p>
 *
 * <p>t22 fixes: HUD rows honour {@code hud-scale} and both offsets, a critical number is drawn in
 * the accent colour instead of white, and the charge target's box is back (projected edge by edge,
 * the 3D renderer not being available here).</p>
 */
final class NightXUi implements AuraUi {

    private static final int MAX_NUMBERS = 8;
    private static final long NUMBER_LIFE_MS = 1000L;

    private record Number(Vec3 at, String text, long born, boolean crit) {
    }

    private final AuraSettings settings;
    private final Deque<Number> numbers = new ArrayDeque<>(MAX_NUMBERS);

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

    NightXUi(AuraSettings settings) {
        this.settings = settings;
    }

    @Override
    public void hit(LivingEntity target, float amount, boolean crit) {
        if (!settings.damageNumbers || target == null || amount < 0.05F) {
            return;
        }
        while (numbers.size() >= MAX_NUMBERS) {
            numbers.removeFirst();
        }
        numbers.addLast(new Number(target.position().add(0.0, target.getBbHeight() * 0.6, 0.0),
                "-" + trim(amount), System.currentTimeMillis(), crit));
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
    public void shieldBreak(long millis) {
        shieldMillis = millis;
    }

    @Override
    public void charge(boolean active, double height, double max, boolean descending) {
        chargeActive = active && settings.chargeShowHeight;
        chargeHeight = height;
        chargeMax = Math.max(1.0, max);
        chargeDescending = descending;
    }

    @Override
    public void clear() {
        numbers.clear();
        landingOff();
        rhythmTarget = null;
        shieldMillis = -1L;
    }

    // ---------------------------------------------------------------- 2D

    void render2D(GuiGraphics graphics, float tickDelta) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null || minecraft.level == null) {
            return;
        }
        int color = 0xFF000000 | settings.accent;
        long now = System.currentTimeMillis();

        numbers.removeIf(number -> now - number.born() > NUMBER_LIFE_MS);
        for (Number number : numbers) {
            HudService.ScreenPos screen = MaceApi.hud().worldToScreen(number.at());
            if (screen == null) {
                continue;
            }
            long age = now - number.born();
            float fade = Math.max(0F, Math.min(1F, 1F - age / (float) NUMBER_LIFE_MS));
            int rgb = number.crit() ? settings.accent : 0xFFFFFF;
            int argb = ((int) (fade * 255) << 24) | (rgb & 0xFFFFFF);
            // t24/#4: numbers honour hud-scale like every other row (pose scale, centre kept).
            double scale = Math.max(0.5, settings.hudScale);
            int width = minecraft.font.width(number.text());
            graphics.pose().pushPose();
            graphics.pose().translate(screen.x(), screen.y() - 6 * scale, 0.0F);
            graphics.pose().scale((float) scale, (float) scale, 1.0F);
            graphics.drawString(minecraft.font, number.text(), -width / 2, 0, argb);
            graphics.pose().popPose();
        }

        if (chargeActive) {
            double scale = Math.max(0.5, settings.hudScale);
            int barWidth = (int) (120 * scale);
            int barHeight = Math.max(2, (int) (4 * scale));
            int x = (graphics.guiWidth() - barWidth) / 2;
            int y = graphics.guiHeight() - (int) (78 * scale);
            int rgb = chargeDescending ? 0xFFFF9F43 : settings.accent;
            graphics.fill(x - 1, y - 1, x + barWidth + 1, y + barHeight + 1, 0x66000000);
            graphics.fill(x, y, x + barWidth, y + barHeight, 0x33FFFFFF);
            int filled = (int) (barWidth * Math.max(0.0, Math.min(1.0, chargeHeight / chargeMax)));
            graphics.fill(x, y, x + filled, y + barHeight, 0xFF000000 | rgb);
            String label = String.format(Locale.ROOT, "%s %.1f / %.0f 格",
                    chargeDescending ? "下落" : "蓄力", chargeHeight, chargeMax);
            int textWidth = minecraft.font.width(label);
            graphics.pose().pushPose();
            graphics.pose().translate((graphics.guiWidth() - textWidth * (float) scale) / 2F,
                    y - 10 * (float) scale, 0.0F);
            graphics.pose().scale((float) scale, (float) scale, 1.0F);
            graphics.drawString(minecraft.font, label, 0, 0, 0xFF000000 | rgb);
            graphics.pose().popPose();
        }
        if (settings.landingRing && ringCenter != null) {
            drawRing(graphics, ringCenter, ringFar, ringImminent ? color : 0x66ECF0F4);
            drawRing(graphics, ringCenter, ringNear, ringImminent ? color : 0xB4ECF0F4);
        }
        if (settings.landingRing && boxTarget != null && boxTarget.isAlive()) {
            drawBox(graphics, boxTarget, color);
        }

        if (settings.rhythmRing && rhythmTarget != null && rhythmTarget.isAlive()) {
            int left = Math.max(0, rhythmTarget.invulnerableTime - 10);
            String line = left == 0 ? "节奏  可打" : String.format(Locale.ROOT, "节奏  %.2fs", left / 20.0);
            hudText(graphics, minecraft, line, 40, color);
        }

        if (settings.shieldToast && shieldMillis > 0L) {
            long age = now - shieldMillis;
            if (age >= 0L && age <= 1500L) {
                String line = String.format(Locale.ROOT, "破盾 → 重锤   剩余 %.1fs",
                        (1500L - age) / 1000.0);
                hudText(graphics, minecraft, line, 54, color);
            }
        }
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

    /** The charge target's box, projected edge by edge - the 3D corner marks of 1.9.6, in 2D. */
    private void drawBox(GuiGraphics graphics, LivingEntity target, int color) {
        var box = target.getBoundingBox().inflate(0.05);
        Vec3[] corners = {
                new Vec3(box.minX, box.minY, box.minZ), new Vec3(box.maxX, box.minY, box.minZ),
                new Vec3(box.maxX, box.minY, box.maxZ), new Vec3(box.minX, box.minY, box.maxZ),
                new Vec3(box.minX, box.maxY, box.minZ), new Vec3(box.maxX, box.maxY, box.minZ),
                new Vec3(box.maxX, box.maxY, box.maxZ), new Vec3(box.minX, box.maxY, box.maxZ)};
        int[][] edges = {{0, 1}, {1, 2}, {2, 3}, {3, 0}, {4, 5}, {5, 6}, {6, 7}, {7, 4},
                {0, 4}, {1, 5}, {2, 6}, {3, 7}};
        for (int[] edge : edges) {
            HudService.ScreenPos first = MaceApi.hud().worldToScreen(corners[edge[0]]);
            HudService.ScreenPos second = MaceApi.hud().worldToScreen(corners[edge[1]]);
            if (first == null || second == null) {
                continue;
            }
            segment(graphics, first.x(), first.y(), second.x(), second.y(), color);
        }
    }

    /** One 2D segment drawn as 1px steps. */
    private void segment(GuiGraphics graphics, float x1, float y1, float x2, float y2, int color) {
        int steps = Math.max(1, (int) Math.max(Math.abs(x2 - x1), Math.abs(y2 - y1)));
        for (int i = 0; i <= steps; i++) {
            float t = i / (float) steps;
            int x = (int) (x1 + (x2 - x1) * t);
            int y = (int) (y1 + (y2 - y1) * t);
            graphics.fill(x, y, x + 1, y + 1, color);
        }
    }

    /** Projects a ground circle and draws it as short 2D segments. */
    private void drawRing(GuiGraphics graphics, Vec3 center, double radius, int color) {
        int segments = 24;
        float px = 0F;
        float py = 0F;
        boolean have = false;
        for (int i = 0; i <= segments; i++) {
            double angle = (Math.PI * 2.0) * i / segments;
            Vec3 point = new Vec3(center.x + Math.cos(angle) * radius, center.y,
                    center.z + Math.sin(angle) * radius);
            HudService.ScreenPos screen = MaceApi.hud().worldToScreen(point);
            if (screen == null) {
                have = false;
                continue;
            }
            if (have) {
                segment(graphics, px, py, screen.x(), screen.y(), color);
            }
            px = screen.x();
            py = screen.y();
            have = true;
        }
    }

    // ---------------------------------------------------------------- 3D

    /** 3D pass is intentionally empty: everything is projected in 2D so it needs no buffer setup. */
    void render3D() {
    }

}
