package dev.maceaura;

import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Puts a mace into the server's main hand for exactly one hit, then puts everything back.
 *
 * <p>{@code Player#attack} takes the weapon from the main hand. MaceKill already handles a mace
 * sitting in any hotbar slot for the attacks it wraps, but a teleport strike and a charge hit reach
 * the server through {@code MultiPlayerGameMode#attack}, which starts with
 * {@code ensureHasSentCarriedItem()}: that call re-sends whatever slot the client has selected and
 * would undo a silent switch made behind its back. So the selected slot itself is moved for the
 * duration of the call - the client renders after the tick, so the hotbar never visibly flickers -
 * and moved back before anything else runs.</p>
 *
 * <p>The offhand case needs the F-key swap instead, because the attack packet carries no hand and
 * the server always reads the main hand. Two swaps in one tick never round-trip to the client, for
 * the same reason: the inventory is only broadcast from {@code ServerPlayer#tick}.</p>
 */
final class HandSwitch {

    /** Slot to restore, -1 when the hotbar was not touched. */
    private int restoreSlot = -1;

    /** Whether the hands are swapped and have to be swapped back. */
    private boolean swapped;

    boolean begin(LocalPlayer player, ClientPacketListener connection) {
        restoreSlot = -1;
        swapped = false;

        if (player.getMainHandItem().is(Items.MACE)) {
            return true;
        }
        for (int slot = 0; slot < 9; slot++) {
            ItemStack stack = player.getInventory().items.get(slot);
            if (stack.is(Items.MACE)) {
                restoreSlot = player.getInventory().selected;
                player.getInventory().selected = slot;
                connection.send(new ServerboundSetCarriedItemPacket(slot));
                return true;
            }
        }
        if (player.getOffhandItem().is(Items.MACE)) {
            connection.send(new ServerboundPlayerActionPacket(
                    ServerboundPlayerActionPacket.Action.SWAP_ITEM_WITH_OFFHAND,
                    BlockPos.ZERO, Direction.DOWN));
            swapped = true;
            return true;
        }
        return false;
    }

    void end(LocalPlayer player, ClientPacketListener connection) {
        if (restoreSlot >= 0) {
            player.getInventory().selected = restoreSlot;
            connection.send(new ServerboundSetCarriedItemPacket(restoreSlot));
            restoreSlot = -1;
        }
        if (swapped) {
            connection.send(new ServerboundPlayerActionPacket(
                    ServerboundPlayerActionPacket.Action.SWAP_ITEM_WITH_OFFHAND,
                    BlockPos.ZERO, Direction.DOWN));
            swapped = false;
        }
    }
}
