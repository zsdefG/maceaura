package dev.maceaura;

import dev.macekill.api.EventBus;
import dev.macekill.api.MaceApi;

/**
 * The one place Aura subscribes to MaceKill's {@code EventBus}.
 *
 * <p>Review finding t22/#1: tick, send, attack and correction were subscribed twice - once in the
 * client initialiser and once here - so every packet was seen by two listeners. This class is now
 * the only subscriber; the client just calls {@link #install()}.</p>
 *
 * <p>The correction event arrives on the netty thread. Per the EventBus v2 contract a subscriber
 * must not touch world state there, so the callback only sets a volatile flag; the flag is consumed
 * on the next client tick, which is where the charge is aborted and the counter bumped. A correction
 * that arrives while the charge is idle is discarded by {@code charge.onServerCorrection()}.</p>
 */
final class ChargeRunner {

    private final MaceAura core;

    /** Written on the netty thread, read and cleared on the client thread. */
    private volatile boolean correctionPending;

    ChargeRunner(MaceAura core) {
        this.core = core;
    }

    void install() {
        EventBus events = MaceApi.events();
        events.onTick(this::tick);
        events.onSendPacket(packet -> core.onSendPacket(packet));
        events.onAttackAttempt(target -> core.onAttackAttempt());
        events.onServerCorrection((x, y, z) -> correctionPending = true);
    }

    /** Client-thread tick: consume the netty-thread flag first, then run the combat loop. */
    private void tick() {
        if (correctionPending) {
            correctionPending = false;
            core.applyServerCorrection();
        }
        core.tick();
    }
}
