package com.kisslink.plugin.proto;

/**
 * Cadence d'emission. KISS n'a pas de controle de flux : on estime la duree d'antenne a
 * 1200 bauds. Le KISS simple de RadioFoundry (DM-32) n'accepte que 3 trames d'affilee, puis
 * une toutes les 10 s, et jette le reste sans le dire : le mode "slow" s'y plie.
 */
public final class Pacer {
    private static final double BURST = 3;
    private static final double REFILL_MS = 10_500;

    private boolean slow;
    private double tokens = BURST;
    private long tokensAt;
    private long freeAt;

    public synchronized void setSlow(boolean on) {
        slow = on;
    }

    public synchronized boolean isSlow() {
        return slow;
    }

    /** Millisecondes a attendre avant de pouvoir envoyer. */
    public synchronized long delay(long now) {
        long d = Math.max(0, freeAt - now);
        if (slow) {
            refill(now);
            if (tokens < 1) {
                d = Math.max(d, (long) Math.ceil((1 - tokens) * REFILL_MS));
            }
        }
        return d;
    }

    public synchronized void sent(long airtimeMs, long now) {
        refill(now);
        tokens = Math.max(0, tokens - 1);
        freeAt = Math.max(freeAt, now + airtimeMs + 600);
    }

    /** Le canal vient de servir : on laisse passer la suite de l'autre station. */
    public synchronized void heard(long now, int jitterMs) {
        freeAt = Math.max(freeAt, now + 500 + jitterMs);
    }

    public static long airtimeMs(int ax25Length) {
        // 400 ms de preambule, FCS, fanions, 3 % de bits de bourrage
        return 400 + Math.round((ax25Length + 4) * 8 * 1.03 / 1.2);
    }

    private void refill(long now) {
        if (tokensAt == 0) {
            tokensAt = now;
        }
        tokens = Math.min(BURST, tokens + (now - tokensAt) / REFILL_MS);
        tokensAt = now;
    }
}
