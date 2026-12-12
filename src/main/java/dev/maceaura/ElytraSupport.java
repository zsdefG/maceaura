package dev.maceaura;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ElytraItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.List;

/**
 * Puts an elytra on for the duration of one charge, and puts the chestplate back afterwards.
 *
 * <p>Why it is worth two container clicks: {@code handleMovePlayer} grants {@code 300 * q} per
 * packet while {@code player.isFallFlying()} instead of {@code 100 * q}, and the floating counter
 * that disconnects a hovering player is skipped for the same state. A climb that used to be capped
 * at nine blocks a tick and eighty ticks therefore runs at twenty-two blocks a tick for as long as
 * the glide lasts - the sandbox accepted eighty-five consecutive ticks and thirteen hundred
 * blocks.</p>
 *
 * <p>The swap uses {@code ClickType.SWAP} clicks on the player's own {@code InventoryMenu}, the
 * same operation as pressing the offhand key while hovering the chest slot, and the offhand is the
 * hub because it is the one slot that never affects the attack. Every click is its own inverse, so
 * replaying them in reverse restores the original arrangement, including a stack that was already
 * in the offhand. {@code MultiPlayerGameMode#handleInventoryMouseClick} applies the click locally
 * and sends the packet with the state id taken after the change, so both sides move together.</p>
 */
final class ElytraSupport {

    private static final ElytraSupport INSTANCE = new ElytraSupport();

    /** Menu slot of the chest armour slot; {@code InventoryMenu} fills 5-8 with head, chest, legs, feet. */
    private static final int MENU_CHEST = 6;

    /** First menu slot of the hotbar: menu 36 + i is inventory index i. */
    private static final int MENU_HOTBAR_FIRST = 36;

    /** First menu slot of the main inventory: menu 9 + i is inventory index 9 + i. */
    private static final int MENU_MAIN_FIRST = 9;

    /** Menu slot of the offhand. */
    private static final int MENU_OFFHAND = 45;

    /** The {@code SWAP} button that names the offhand slot instead of a hotbar slot. */
    private static final int SWAP_OFFHAND = 40;

    private record Move(int slot, int button) {
    }

    private final List<Move> moves = new ArrayList<>();

    private ElytraSupport() {
    }

    static ElytraSupport get() {
        return INSTANCE;
    }

    /** @return whether the chest slot already holds an elytra that can actually fly */
    boolean chestHasElytra(LocalPlayer player) {
        ItemStack chest = player.getItemBySlot(EquipmentSlot.CHEST);
        return chest.is(Items.ELYTRA) && ElytraItem.isFlyEnabled(chest);
    }

    /**
     * Puts a flyable elytra in the chest slot, moving the chestplate aside.
     *
     * @return {@code null} on success, otherwise the condition that stopped the swap, phrased for
     *         chat. Every branch is its own answer on purpose: from the outside they all look like
     *         "no elytra", which is the hardest thing for a user to diagnose.
     */
    String wear(LocalPlayer player) {
        if (chestHasElytra(player)) {
            return null;
        }
        if (!moves.isEmpty()) {
            return "上一轮换甲还没还原（" + moves.size() + " 步待撤回）";
        }
        Minecraft minecraft = Minecraft.getInstance();
        MultiPlayerGameMode gameMode = minecraft.gameMode;
        if (gameMode == null) {
            return "gameMode 为空";
        }
        if (player.containerMenu != player.inventoryMenu) {
            return "当前有界面打开";
        }

        int source = findElytraSlot(player);
        if (source < 0) {
            return "背包(0-35)与副手都没有可用鞘翅";
        }

        int menuSlot = source < 9 ? MENU_HOTBAR_FIRST + source
                : source < 36 ? MENU_MAIN_FIRST + source - 9
                : MENU_OFFHAND;
        if (menuSlot != MENU_OFFHAND) {
            gameMode.handleInventoryMouseClick(0, menuSlot, SWAP_OFFHAND, ClickType.SWAP, player);
            moves.add(new Move(menuSlot, SWAP_OFFHAND));
        }
        gameMode.handleInventoryMouseClick(0, MENU_CHEST, SWAP_OFFHAND, ClickType.SWAP, player);
        moves.add(new Move(MENU_CHEST, SWAP_OFFHAND));

        if (!chestHasElytra(player)) {
            String chestNow = player.getItemBySlot(EquipmentSlot.CHEST).getItem().toString();
            restore(player);
            return "点击后胸槽没有鞘翅（来源槽=" + source + "，现在胸槽=" + chestNow + "）";
        }
        return null;
    }

    /** Whether a wear is still waiting to be undone; used by the per-tick safety restore. */
    boolean hasPending() {
        return !moves.isEmpty();
    }

    /** Replays the recorded clicks in reverse; safe to call when nothing is pending. */
    void restore(LocalPlayer player) {
        if (moves.isEmpty()) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        MultiPlayerGameMode gameMode = minecraft.gameMode;
        if (gameMode == null || player.containerMenu != player.inventoryMenu) {
            return;
        }
        for (int i = moves.size() - 1; i >= 0; i--) {
            Move move = moves.get(i);
            gameMode.handleInventoryMouseClick(0, move.slot(), move.button(), ClickType.SWAP, player);
        }
        moves.clear();
    }

    /** @return the inventory index of a flyable elytra, {@code 40} for the offhand, or {@code -1} */
    private static int findElytraSlot(LocalPlayer player) {
        for (int slot = 0; slot < 9; slot++) {
            if (isFlyableElytra(player.getInventory().items.get(slot))) {
                return slot;
            }
        }
        if (isFlyableElytra(player.getInventory().offhand.get(0))) {
            return 40;
        }
        for (int slot = 9; slot < 36; slot++) {
            if (isFlyableElytra(player.getInventory().items.get(slot))) {
                return slot;
            }
        }
        return -1;
    }

    private static boolean isFlyableElytra(ItemStack stack) {
        return stack.is(Items.ELYTRA) && ElytraItem.isFlyEnabled(stack);
    }
}
