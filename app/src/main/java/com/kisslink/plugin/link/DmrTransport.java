package com.kisslink.plugin.link;

import android.content.Context;

import com.kisslink.plugin.rfdl.Ipv4;
import com.kisslink.plugin.rfdl.Ppp;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * DM-32 sous firmware RadioFoundry, en donnees DMR : PPP sur le cable de programmation, puis un
 * datagramme UDP par trame AX.25 vers le groupe du canal (225.x.y.z). PPP et IPv4 viennent de
 * rf-atak-plugin (johnmeissner, MIT). La radio emet sur la frequence du canal affiche.
 */
final class DmrTransport implements Transport, Transport.Listener {
    /** Une trame AX.25 par datagramme, comme MotoTransport. */
    private static final int DATA_PORT = 4200;
    /** La liaison de diagnostic, quand PPP tient le cable. */
    private static final int DIAG_PORT = 3334;
    private static final int UP_MS = 12_000;

    private final UsbTransport cable;
    private final Listener listener;
    private final Object lock = new Object();
    private final List<byte[]> inbox = new ArrayList<>();
    private final Ppp ppp;

    private volatile Doctor raw;
    private volatile boolean closed;
    private volatile int talkgroup;
    private boolean pppRuns;
    private boolean up;
    private String lost;
    private int ipId;

    DmrTransport(Context context, Target target, int baud, boolean mayAsk, Listener listener) {
        this.listener = listener;
        cable = new UsbTransport(context, target, baud, mayAsk, this);
        ppp = new Ppp(bytes -> {
            try {
                cable.write(bytes);
            } catch (IOException e) {
                lost = "câble USB débranché";
            }
        }, new Ppp.Listener() {
            @Override
            public void up(int localIp, int peerIp, int peerMru) {
                up = true;
                lock.notifyAll();
            }

            @Override
            public void down(String reason) {
                if (lost == null) {
                    lost = "la radio a coupé la liaison";
                }
            }

            @Override
            public void ip(byte[] packet) {
                inbox.add(packet);
            }
        }, new Random());
    }

    @Override
    public void open() throws IOException {
        cable.open();
        Doctor d = new Doctor(cable, line -> listener.onNote(this, line), true);
        raw = d;
        d.enterDmr();
        synchronized (lock) {
            raw = null;
            pppRuns = true;
            ppp.open(now());
        }
        Thread t = new Thread(this::tick, "KissLink-ppp");
        t.setDaemon(true);
        t.start();
        synchronized (lock) {
            long end = now() + UP_MS;
            long left;
            while (!up && lost == null && !closed && (left = end - now()) > 0) {
                try {
                    lock.wait(left);
                } catch (InterruptedException e) {
                    throw new IOException("arrêt");
                }
            }
            if (!up) {
                throw new IOException(lost != null ? lost : "la radio n'ouvre pas sa liaison de "
                        + "données DMR. Vérifie son identifiant DMR, puis éteins-la et rallume-la");
            }
        }
    }

    private static long now() {
        return System.nanoTime() / 1_000_000L;
    }

    private void tick() {
        while (!closed) {
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                return;
            }
            String why;
            synchronized (lock) {
                ppp.tick(now());
                why = up ? lost : null;
            }
            if (why != null && !closed) {
                listener.onClosed(this, why);
                return;
            }
        }
    }

    /** Groupe vers lequel partent les donnees : celui du canal, lu dans la radio. */
    @Override
    public void useTalkgroup(int id) {
        talkgroup = id;
    }

    @Override
    public void send(byte[] ax25) throws IOException {
        int group = talkgroup;
        if (group == 0) {
            listener.onNote(this, "⚠ Rien n'est émis : le canal de la radio n'a pas de groupe DMR. "
                    + "Touche « Régler la radio ».");
            return;
        }
        udp(Ipv4.groupIp(group), DATA_PORT, ax25);
    }

    /** Diagnostic : les memes octets que sur le cable, dans des datagrammes vers la radio. */
    @Override
    public void write(byte[] bytes) throws IOException {
        int radio;
        synchronized (lock) {
            radio = ppp.peerIp();
        }
        udp(radio, DIAG_PORT, bytes);
    }

    private void udp(int to, int port, byte[] payload) throws IOException {
        synchronized (lock) {
            ipId = (ipId + 1) & 0xFFFF;
            if (closed || !ppp.sendIp(Ipv4.udp(ppp.localIp(), to, port, port, payload, ipId))) {
                throw new IOException("liaison DMR fermée");
            }
        }
    }

    /** Preambules, en-tete, blocs de 12 octets a 60 ms, d'apres AirScheduler de rf-atak-plugin. */
    @Override
    public long airtimeMs(int ax25Length) {
        int blocks = (ax25Length + 12 + 11) / 12;
        int preambles = Math.max(2, Math.min(16, 63 - blocks));
        return (preambles + 1 + blocks) * 60L + 250;
    }

    // --- octets du cable ---

    @Override
    public void onBytes(Transport from, byte[] data, int length) {
        Doctor d = raw;
        if (d != null) {
            d.feed(data, length);
            return;
        }
        List<byte[]> packets;
        synchronized (lock) {
            if (!pppRuns) {
                return;
            }
            ppp.input(data, 0, length, now());
            packets = new ArrayList<>(inbox);
            inbox.clear();
        }
        // Hors du verrou : la suite peut vouloir emettre
        for (byte[] p : packets) {
            Ipv4.Udp u = Ipv4.parseUdp(p);
            if (u == null) {
                continue;
            }
            if (u.srcPort == DIAG_PORT) {
                listener.onBytes(this, u.payload, u.payload.length);
            } else if (u.dstPort == DATA_PORT) {
                listener.onPacket(this, u.payload);
            }
        }
    }

    @Override
    public void onClosed(Transport from, String reason) {
        synchronized (lock) {
            lost = reason;
            lock.notifyAll();
        }
        if (!closed) {
            listener.onClosed(this, reason);
        }
    }

    @Override
    public void onNote(Transport from, String line) {
        listener.onNote(this, line);
    }

    @Override
    public void onPacket(Transport from, byte[] ax25) {
        // jamais appele par le cable
    }

    @Override
    public void onRadioPosition(Transport from, int id, double lat, double lon, double alt) {
        // jamais appele par le cable
    }

    @Override
    public void close() {
        synchronized (lock) {
            if (closed) {
                return;
            }
            if (pppRuns) {
                ppp.close(now()); // rend le cable aux autres usages
            }
            closed = true;
            lock.notifyAll();
        }
        cable.close();
    }

    @Override
    public String advice() {
        return null;
    }

    @Override
    public boolean isPlainSerial() {
        return false;
    }

    @Override
    public boolean isDmr() {
        return true;
    }
}
