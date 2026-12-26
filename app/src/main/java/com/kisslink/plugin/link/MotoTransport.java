package com.kisslink.plugin.link;

import android.annotation.TargetApi;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;

import com.kisslink.plugin.proto.Lrrp;
import com.kisslink.plugin.proto.Peers;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Motorola MOTOTRBO : la radio est une passerelle IP, en Bluetooth (PAN) ou en USB. Chaque
 * trame part en un datagramme UDP vers le telephone branche derriere chaque radio de la liste.
 * Les radios "/gps", sans telephone, sont suivies par LRRP. Choix du reseau et LRRP d'apres
 * TrboTAK (CloudRF, MIT).
 */
@TargetApi(23)
final class MotoTransport implements Transport {
    /** Une trame AX.25 par datagramme, comme le Data link DMR du firmware DM32-M6OER. */
    private static final int DATA_PORT = 4200;
    private static final int MAX_DATAGRAM = 1500;

    private final Context context;
    private final boolean usb;
    private final List<Peers.Peer> peers;
    private final int gpsSeconds;
    private final Listener listener;

    private volatile boolean closed;
    private Network network;
    private DatagramSocket data;
    private DatagramSocket lrrp;
    private final Map<Integer, Long> lastReply = new HashMap<>();
    private final Map<Integer, Integer> lastStatus = new HashMap<>();

    MotoTransport(Context context, Target target, List<Peers.Peer> peers, int gpsSeconds,
            Listener listener) {
        this.context = context;
        this.usb = "usb".equals(target.address);
        this.peers = peers;
        this.gpsSeconds = Math.max(30, gpsSeconds);
        this.listener = listener;
    }

    @Override
    public void open() throws IOException {
        network = find();
        if (network == null) {
            throw new IOException(usb ? MotoFinder.whyNoUsb(context)
                    : MotoFinder.whyNoBluetooth());
        }
        listener.onNote(this, "Réseau de la radio trouvé : " + describe() + ".");
        if (peers.isEmpty()) {
            listener.onNote(this, "⚠ Liste des radios Motorola vide : ajoute dans Réglages "
                    + "l'identifiant DMR des autres radios, sinon rien ne part.");
        }
        try {
            data = socket(DATA_PORT);
            listen(data, false);
            if (hasGps()) {
                lrrp = socket(Lrrp.PORT);
                listen(lrrp, true);
                watchGps();
            }
        } catch (IOException e) {
            close();
            throw new IOException("port réseau occupé par une autre appli Motorola", e);
        }
    }

    private boolean hasGps() {
        for (Peers.Peer p : peers) {
            if (p.kind == Peers.Kind.GPS) {
                return true;
            }
        }
        return false;
    }

    private DatagramSocket socket(int port) throws IOException {
        DatagramSocket s = new DatagramSocket(null);
        s.bind(new InetSocketAddress(port));
        // Sans ca, Android enverrait par le Wi-Fi ou la 4G
        network.bindSocket(s);
        return s;
    }

    /** Le reseau de la radio : ni Wi-Fi, ni mobile, ni VPN. */
    @SuppressWarnings("deprecation")
    private Network find() {
        ConnectivityManager cm = (ConnectivityManager) context
                .getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) {
            return null;
        }
        Network fallback = null;
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities c = cm.getNetworkCapabilities(n);
            if (c == null || c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    || c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                    || c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                continue;
            }
            LinkProperties lp = cm.getLinkProperties(n);
            String name = lp == null || lp.getInterfaceName() == null ? ""
                    : lp.getInterfaceName().toLowerCase(Locale.US);
            boolean match = usb ? name.contains("rndis") || name.contains("usb")
                    || name.startsWith("eth")
                    : name.contains("bt-") || name.contains("bnep") || name.contains("pan");
            if (match) {
                return n;
            }
            fallback = n;
        }
        return fallback;
    }

    private String describe() {
        ConnectivityManager cm = (ConnectivityManager) context
                .getSystemService(Context.CONNECTIVITY_SERVICE);
        LinkProperties lp = cm == null ? null : cm.getLinkProperties(network);
        return lp == null ? "sans détail" : lp.getInterfaceName() + " " + lp.getLinkAddresses();
    }

    private void listen(final DatagramSocket s, final boolean isLrrp) {
        Thread t = new Thread(() -> {
            byte[] buf = new byte[MAX_DATAGRAM];
            while (!closed) {
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                try {
                    s.receive(p);
                } catch (IOException e) {
                    if (!closed) {
                        listener.onClosed(this, "réseau de la radio perdu");
                    }
                    return;
                }
                if (isLrrp) {
                    onLrrp(buf, p.getLength());
                } else {
                    listener.onPacket(this, Arrays.copyOf(buf, p.getLength()));
                }
            }
        }, "KissLink-moto");
        t.setDaemon(true);
        t.start();
    }

    @Override
    public void write(byte[] kissFrame) {
        // Pas de KISS ici : tout passe par send()
    }

    @Override
    public void send(byte[] ax25) throws IOException {
        for (Peers.Peer p : peers) {
            if (p.kind != Peers.Kind.GPS) {
                data.send(new DatagramPacket(ax25, ax25.length,
                        InetAddress.getByName(p.address()), DATA_PORT));
            }
        }
    }

    /** Une emission DMR par destinataire : environ 0,6 s plus les donnees. */
    @Override
    public long airtimeMs(int ax25Length) {
        int n = 0;
        for (Peers.Peer p : peers) {
            n += p.kind == Peers.Kind.GPS ? 0 : 1;
        }
        return n * (600L + ax25Length * 6L);
    }

    // --- positions LRRP ---

    private void watchGps() {
        Thread t = new Thread(() -> {
            Map<Integer, Long> asked = new HashMap<>();
            try {
                while (!closed) {
                    for (Peers.Peer p : peers) {
                        long now = System.currentTimeMillis();
                        Long seen;
                        synchronized (lastReply) {
                            seen = lastReply.get(p.id);
                        }
                        Long before = asked.get(p.id);
                        long since = now - Math.max(seen == null ? 0 : seen,
                                before == null ? 0 : before);
                        if (p.kind == Peers.Kind.GPS && since > 3000L * gpsSeconds) {
                            asked.put(p.id, now);
                            lrrpSend(p, Lrrp.start(p.id, gpsSeconds));
                            Thread.sleep(1500); // ne pas saturer la radio
                        }
                    }
                    Thread.sleep(5000);
                }
            } catch (IOException e) {
                if (!closed) {
                    listener.onClosed(this, "réseau de la radio perdu");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, "KissLink-lrrp");
        t.setDaemon(true);
        t.start();
    }

    private void lrrpSend(Peers.Peer p, byte[] m) throws IOException {
        DatagramSocket s = lrrp;
        if (s != null) {
            s.send(new DatagramPacket(m, m.length, InetAddress.getByName(p.address()),
                    Lrrp.PORT));
        }
    }

    private void onLrrp(byte[] d, int len) {
        Lrrp.Reply r = Lrrp.parse(d, len);
        if (r == null) {
            return;
        }
        boolean mine = false;
        for (Peers.Peer p : peers) {
            mine |= p.kind == Peers.Kind.GPS && p.id == r.radioId;
        }
        if (!mine) {
            return;
        }
        Integer before;
        synchronized (lastReply) {
            lastReply.put(r.radioId, System.currentTimeMillis());
            before = lastStatus.put(r.radioId, r.status);
        }
        if (r.hasPosition) {
            listener.onRadioPosition(this, r.radioId, r.lat, r.lon, r.alt);
        } else if (r.status > 0 && (before == null || before != r.status)) {
            listener.onNote(this, "Radio " + r.radioId + " : "
                    + (r.status == 0x10 ? "pas de GPS" : r.status == 0x200
                            ? "pas assez de satellites" : "demande refusée (" + r.status + ")"));
        }
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        final DatagramSocket l = lrrp;
        final DatagramSocket d = data;
        // Android interdit le reseau sur le fil principal, d'ou close() peut venir
        Thread t = new Thread(() -> {
            if (l != null) {
                for (Peers.Peer p : peers) {
                    if (p.kind == Peers.Kind.GPS) {
                        try {
                            lrrpSend(p, Lrrp.stop(p.id));
                        } catch (IOException ignored) {
                            break; // la radio est deja partie
                        }
                    }
                }
                l.close();
            }
            if (d != null) {
                d.close();
            }
        }, "KissLink-moto-close");
        t.start();
    }

    @Override
    public String advice() {
        return "Motorola : chaque radio a son propre identifiant DMR, sur le même canal numérique. "
                + "Si rien ne passe, vérifie dans le CPS que les données IP vont vers "
                + (usb ? "l'USB." : "le Bluetooth.");
    }

    @Override
    public boolean isPlainSerial() {
        return false;
    }
}
