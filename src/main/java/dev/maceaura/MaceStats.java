package dev.maceaura;

import java.util.Locale;

/**
 * Session counters behind {@code /mace stats}.
 *
 * <p>Pure bookkeeping, no rendering and no game state: the module increments it where it already
 * knows what happened (a swing, a confirmed hit, a swallowed swing, a position correction). Damage
 * is <em>estimated</em> from the health difference the client is actually sent, and the fall behind
 * it is recovered from the mace's own bonus table - the server never reports either number, so
 * anything else here would be a guess dressed up as a measurement.</p>
 */
final class MaceStats {

    private int swings;
    private int hits;
    private int misses;
    private int corrections;
    private double fallSum;
    private double damageSum;
    private long startedMillis = System.currentTimeMillis();
    private long lastResetMillis = startedMillis;

    void swing() {
        swings++;
    }

    /**
     * One landed hit.
     *
     * @param damage the health difference the server's update showed
     * @param fall   the fall distance that damage implies, from {@code ChargeController.estimatedFall}
     */
    void hit(double damage, double fall) {
        hits++;
        damageSum += Math.max(0.0, damage);
        fallSum += Math.max(0.0, fall);
    }

    void miss() {
        misses++;
    }

    void correction() {
        corrections++;
    }

    void reset() {
        swings = 0;
        hits = 0;
        misses = 0;
        corrections = 0;
        fallSum = 0.0;
        damageSum = 0.0;
        startedMillis = System.currentTimeMillis();
        lastResetMillis = startedMillis;
    }

    int swings() {
        return swings;
    }

    int hits() {
        return hits;
    }

    int misses() {
        return misses;
    }

    int corrections() {
        return corrections;
    }

    double averageFall() {
        return hits == 0 ? 0.0 : fallSum / hits;
    }

    double estimatedDps() {
        long elapsed = Math.max(1L, System.currentTimeMillis() - startedMillis);
        return damageSum / (elapsed / 1000.0);
    }

    long sessionSeconds() {
        return Math.max(0L, (System.currentTimeMillis() - startedMillis) / 1000L);
    }

    long sinceResetSeconds() {
        return Math.max(0L, (System.currentTimeMillis() - lastResetMillis) / 1000L);
    }

    String hitRate() {
        int attempted = Math.max(swings, hits + misses);
        if (attempted == 0) {
            return "-";
        }
        return String.format(Locale.ROOT, "%.1f%%", 100.0 * hits / attempted);
    }
}
