package com.kisslink.plugin.proto;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Decoupe un CoT compresse en trames, le recolle a l'arrivee, et redemande les morceaux
 * perdus au lieu de tout recommencer.
 */
public final class Fragments {
    /** Trames courtes : a 1200 bauds, une longue trame perdue coute cher. */
    static final int MAX_PAYLOAD = 170;
    private static final int HEADER = 4;
    /** Au-dela, l'envoi bloquerait le canal trop longtemps (environ 20 s d'antenne). */
    public static final int MAX_FRAGMENTS = 12;
    private static final long KEEP_MS = 180_000;
    private static final int MAX_PENDING = 32;
    private static final int MAX_REPAIRS = 2;

    private Fragments() {
    }

    private static <V> Map<String, V> lru(final int max) {
        return new LinkedHashMap<String, V>() {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, V> e) {
                return size() > max;
            }
        };
    }

    /** Cote emission : garde les derniers envois pour pouvoir en renvoyer des morceaux. */
    public static final class Sender {
        private static final class Sent {
            List<Packet> parts;
            long[] at;
        }

        private final Map<String, Sent> recent = lru(8);
        private int nextId = new Random().nextInt(0x10000);

        /** Liste vide si le contenu est trop gros pour la radio. */
        public synchronized List<Packet> split(byte[] data, long now) {
            List<Packet> out = new ArrayList<>();
            if (data.length <= MAX_PAYLOAD) {
                out.add(new Packet(Packet.COT, data));
                return out;
            }
            int chunk = MAX_PAYLOAD - HEADER;
            int total = (data.length + chunk - 1) / chunk;
            if (total > MAX_FRAGMENTS) {
                return out;
            }
            int id = nextId;
            nextId = (nextId + 1) & 0xFFFF;
            for (int i = 0; i < total; i++) {
                int from = i * chunk;
                int len = Math.min(chunk, data.length - from);
                out.add(new Packet(Packet.COT_FRAGMENT, ByteBuffer.allocate(HEADER + len)
                        .putShort((short) id).put((byte) i).put((byte) total)
                        .put(data, from, len).array()));
            }
            Sent s = new Sent();
            s.parts = out;
            s.at = new long[total];
            Arrays.fill(s.at, now);
            recent.put(String.valueOf(id), s);
            return new ArrayList<>(out);
        }

        /** Morceaux a renvoyer. Vide si la demande ne nous concerne pas ou est trop rapprochee. */
        public synchronized List<Packet> onRepair(String me, byte[] d, long now) {
            List<Packet> out = new ArrayList<>();
            if (d.length < 6 || !me.equals(new String(d, 5, d.length - 5,
                    StandardCharsets.US_ASCII))) {
                return out;
            }
            ByteBuffer b = ByteBuffer.wrap(d);
            Sent s = recent.get(String.valueOf(b.getShort() & 0xFFFF));
            int total = b.get();
            int missing = b.getShort() & 0xFFFF;
            if (s == null || s.parts.size() != total) {
                return out;
            }
            for (int i = 0; i < total; i++) {
                if ((missing & (1 << i)) != 0 && now - s.at[i] > 8_000) {
                    s.at[i] = now;
                    out.add(s.parts.get(i));
                }
            }
            return out;
        }
    }

    /** Cote reception. Range par station ET numero : deux stations peuvent avoir le meme. */
    public static final class Reassembler {
        private static final class Entry {
            String station;
            int id;
            byte[][] parts;
            int have;
            long first;
            long last;
            long gap;
            int repairs;
        }

        private final Map<String, Entry> pending = new HashMap<>();
        private final Map<String, Boolean> done = lru(64);
        private final Random random = new Random();

        public synchronized byte[] add(String station, byte[] p, long now) {
            expire(now);
            if (p.length <= HEADER) {
                return null;
            }
            int seq = p[2] & 0xFF;
            int total = p[3] & 0xFF;
            if (seq >= total) {
                return null;
            }
            int id = ((p[0] & 0xFF) << 8) | (p[1] & 0xFF);
            String key = station + "/" + id + "/" + total;
            if (done.containsKey(key)) {
                return null; // morceau renvoye pour une autre station
            }
            Entry e = pending.get(key);
            if (e == null) {
                if (pending.size() >= MAX_PENDING) {
                    return null;
                }
                e = new Entry();
                e.station = station;
                e.id = id;
                e.parts = new byte[total][];
                e.first = now;
                pending.put(key, e);
            } else {
                e.gap = Math.max(e.gap, now - e.last);
            }
            e.last = now;
            if (e.parts[seq] == null) {
                e.parts[seq] = Arrays.copyOfRange(p, HEADER, p.length);
                e.have++;
            }
            if (e.have < total) {
                return null;
            }
            pending.remove(key);
            done.put(key, Boolean.TRUE);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            for (byte[] part : e.parts) {
                out.write(part, 0, part.length);
            }
            return out.toByteArray();
        }

        /** Demandes de reparation a emettre maintenant. A appeler toutes les 2 secondes. */
        public synchronized List<Packet> repairs(long now) {
            expire(now);
            List<Packet> out = new ArrayList<>();
            for (Entry e : pending.values()) {
                // Attend que l'emetteur ait visiblement fini, plus un delai au hasard pour
                // que plusieurs recepteurs ne demandent pas en meme temps
                long quiet = Math.max(14_000, e.gap * 5 / 2) + random.nextInt(5_000);
                if (e.repairs >= MAX_REPAIRS || e.parts.length > 16 || now - e.last < quiet) {
                    continue;
                }
                e.repairs++;
                e.last = now;
                int missing = 0;
                for (int i = 0; i < e.parts.length; i++) {
                    if (e.parts[i] == null) {
                        missing |= 1 << i;
                    }
                }
                byte[] to = e.station.getBytes(StandardCharsets.US_ASCII);
                out.add(new Packet(Packet.REPAIR, ByteBuffer.allocate(5 + to.length)
                        .putShort((short) e.id).put((byte) e.parts.length)
                        .putShort((short) missing).put(to).array()));
            }
            return out;
        }

        private void expire(long now) {
            for (Iterator<Entry> it = pending.values().iterator(); it.hasNext();) {
                if (now - it.next().last > KEEP_MS) {
                    it.remove();
                }
            }
        }
    }
}
