package com.kisslink.plugin.link;

import android.content.Context;
import android.util.Log;

import com.kisslink.plugin.proto.Kiss;
import com.kisslink.plugin.proto.Pacer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Random;

import com.kisslink.plugin.proto.Peers;

/**
 * La liaison avec la radio : connexion, reconnexion, file d'emission. Un seul fil fait tout
 * le travail bloquant, donc jamais deux ecritures en meme temps.
 */
public final class RadioLink implements Transport.Listener {
    private static final String TAG = "KissLink";
    private static final int MAX_QUEUE = 60;
    private static final int[] RETRY_S = {
            3, 6, 12, 30
    };

    public enum State {
        OFF, CONNECTING, ON, WAITING
    }

    public interface Listener {
        void onState(State state, String detail);

        void onLog(String line);

        void onFrame(byte[] ax25);

        void onRadioPosition(int radioId, double lat, double lon, double alt);

        void onCounts(int sent, int queued);
    }

    private static final class Item {
        final String key;
        final List<byte[]> frames;

        Item(String key, List<byte[]> frames) {
            this.key = key;
            this.frames = frames;
        }
    }

    private interface Job {
        void run(Examiner d) throws IOException;
    }

    private final Context context;
    private final Listener listener;
    private final Object lock = new Object();
    private final Pacer pacer = new Pacer();
    private final Random random = new Random();

    private final ArrayDeque<Item> urgent = new ArrayDeque<>();
    private final ArrayDeque<Item> normal = new ArrayDeque<>();

    private boolean running = true;
    private Target target;
    /** Change a chaque demande de l'utilisateur : invalide ce qui etait en cours. */
    private int request;
    private Transport transport;
    private Kiss.Decoder decoder;
    private boolean dropped;
    private boolean askUsb;
    private boolean limitSerial = true;
    private int baud = 115200;
    private List<Peers.Peer> peers = Collections.emptyList();
    private int gpsSeconds = 60;
    private volatile String callsign = "";
    private volatile boolean sealed;
    private volatile String anytoneCode = "";
    private volatile Examiner doctor;
    /** Travail a faire avant la file : test ou reglage de la radio. */
    private Job job;
    private volatile State state = State.OFF;
    private int sent;

    public RadioLink(Context context, Listener listener) {
        this.context = context;
        this.listener = listener;
        Thread t = new Thread(this::loop, "KissLink");
        t.setDaemon(true);
        t.start();
    }

    public void configure(int newBaud, boolean limit, List<Peers.Peer> newPeers, int newGps) {
        synchronized (lock) {
            peers = newPeers;
            gpsSeconds = newGps;
            baud = newBaud;
            limitSerial = limit;
        }
    }

    public void setCallsign(String call) {
        callsign = call;
    }

    /** Vrai si la radio est au bout d'un simple cable serie. */
    public boolean canExamine() {
        return state == State.ON && doctor != null;
    }

    /** AnyTone 878 en Bluetooth : elle a son propre reglage. */
    public boolean isAnytone() {
        return doctor instanceof AnytoneDoctor;
    }

    /** Ce qu'il faut regler a la main, pour une radio que le plugin ne sait pas regler. */
    public String advice() {
        synchronized (lock) {
            return transport == null ? null : transport.advice();
        }
    }

    /** Envoie une trame et dit dans le journal si la radio l'a emise. */
    public void test(byte[] frame) {
        final String call = callsign;
        post(d -> d.test(frame, call));
    }

    /** Trames recues par le plugin depuis le debut de l'ecoute. */
    public interface Received {
        int frames();
    }

    public void listen(final Received plugin) {
        post(d -> d.listen(plugin::frames));
    }

    public void setUpRadio(final RadioSetup setup) {
        final String call = callsign;
        post(d -> d.setUp(call, setup));
    }

    /** Code de la 878, pour lire son etat. Pris en compte a la prochaine connexion. */
    public void setAnytoneCode(String code) {
        anytoneCode = code;
    }

    /** Le plugin chiffre : le diagnostic en tient compte. */
    public void setSealed(boolean on) {
        sealed = on;
        Examiner d = doctor;
        if (d != null) {
            d.setSealed(on);
        }
    }

    private void post(Job j) {
        synchronized (lock) {
            job = j;
            lock.notifyAll();
        }
    }

    public State state() {
        return state;
    }

    public void connect(Target t) {
        Transport old;
        synchronized (lock) {
            target = t;
            request++;
            askUsb = true;
            old = detach();
            lock.notifyAll();
        }
        if (old != null) {
            old.close();
        }
    }

    public void disconnect() {
        connect(null);
    }

    public void dispose() {
        synchronized (lock) {
            running = false;
        }
        disconnect();
    }

    private Transport detach() {
        Transport old = transport;
        transport = null;
        decoder = null;
        doctor = null;
        job = null;
        dropped = false;
        urgent.clear();
        normal.clear();
        return old;
    }

    /**
     * Met en file. Une nouvelle position remplace celle qui attend encore (meme key).
     * Renvoie false si la radio n'est pas connectee ou si la file est pleine.
     */
    public boolean send(String key, boolean isUrgent, List<byte[]> frames) {
        int queued;
        synchronized (lock) {
            if (state != State.ON || frames.isEmpty()) {
                return false;
            }
            if (key != null) {
                for (Iterator<Item> it = normal.iterator(); it.hasNext();) {
                    if (key.equals(it.next().key)) {
                        it.remove();
                    }
                }
            }
            if (count() + frames.size() > MAX_QUEUE) {
                return false;
            }
            (isUrgent ? urgent : normal).add(new Item(key, frames));
            queued = count();
            lock.notifyAll();
        }
        listener.onCounts(sent, queued);
        return true;
    }

    public boolean send(String key, boolean isUrgent, byte[] frame) {
        return send(key, isUrgent, Collections.singletonList(frame));
    }

    private int count() {
        int n = 0;
        for (Item i : urgent) {
            n += i.frames.size();
        }
        for (Item i : normal) {
            n += i.frames.size();
        }
        return n;
    }

    // --- fil de travail ---

    private void loop() {
        int failures = 0;
        int seen = -1;
        while (true) {
            Target t;
            int mine;
            synchronized (lock) {
                while (running && target == null) {
                    if (state != State.OFF) {
                        setState(State.OFF, "");
                    }
                    waitFor(0);
                }
                if (!running) {
                    return;
                }
                t = target;
                mine = request;
            }
            if (mine != seen) {
                seen = mine;
                failures = 0;
            }
            String why;
            long openedAt = 0;
            try {
                open(t, mine);
                openedAt = System.currentTimeMillis();
                why = pump(mine);
            } catch (IOException e) {
                why = e.getMessage();
            } catch (RuntimeException e) {
                // SecurityException si le Bluetooth n'est pas autorise, etc.
                Log.e(TAG, "liaison", e);
                why = e instanceof SecurityException ? "autorisation Bluetooth manquante"
                        : String.valueOf(e);
            }
            Transport old;
            synchronized (lock) {
                if (request != mine) {
                    continue;
                }
                old = detach();
            }
            if (old != null) {
                old.close();
            }
            if (openedAt != 0 && System.currentTimeMillis() - openedAt > 60_000) {
                failures = 0;
            }
            int wait = RETRY_S[Math.min(failures++, RETRY_S.length - 1)];
            listener.onLog("⚠ " + why);
            synchronized (lock) {
                if (request == mine) {
                    setState(State.WAITING, why);
                    long end = System.currentTimeMillis() + wait * 1000L;
                    long left;
                    while (running && request == mine
                            && (left = end - System.currentTimeMillis()) > 0) {
                        waitFor(left);
                    }
                }
            }
        }
    }

    private void open(Target t, int mine) throws IOException {
        Transport tr;
        synchronized (lock) {
            if (request != mine) {
                throw new IOException("annulé");
            }
            boolean ask = askUsb;
            askUsb = false;
            switch (t.kind) {
                case BLE:
                    tr = new BleTransport(context, t, this);
                    break;
                case SPP:
                    tr = new SppTransport(t, this);
                    break;
                case USB:
                    tr = new UsbTransport(context, t, baud, ask, this);
                    break;
                case DMR:
                    tr = new DmrTransport(context, t, baud, ask, this);
                    break;
                case MOTO:
                    tr = new MotoTransport(context, t, peers, gpsSeconds, this);
                    break;
                default:
                    tr = new TcpTransport(t.address, this);
            }
            transport = tr;
            decoder = new Kiss.Decoder(this::onKiss);
            setState(State.CONNECTING, t.name);
        }
        tr.open();
        boolean serial = tr.isPlainSerial();
        boolean dmr = tr.isDmr();
        Examiner d = serial || dmr ? new Doctor(tr, listener::onLog, dmr)
                : tr.isAnytone() ? new AnytoneDoctor(tr, listener::onLog, anytoneCode) : null;
        if (d != null) {
            d.setSealed(sealed);
        }
        synchronized (lock) {
            if (transport != tr) {
                throw new IOException("annulé");
            }
            pacer.setSlow(serial && limitSerial);
            doctor = d;
            setState(State.ON, t.name);
        }
        listener.onLog("Connecté : " + t.label());
        if (tr.advice() != null) {
            listener.onLog(tr.advice());
        }
        // Avant toute trame KISS : KISS coupe, elle ferait passer la radio en mode programmation
        if (d != null && d.checkUp(callsign) && serial) {
            // Firmware M6OER : demande l'etat de la radio, sans rien emettre sur l'air
            tr.write(Kiss.frame(Kiss.CMD_SET_HARDWARE, new byte[] {
                    'Q'
            }));
        }
    }

    /** Envoie la file jusqu'a la fin de la liaison ; renvoie la raison de l'arret. */
    private String pump(int mine) throws IOException {
        while (true) {
            byte[] frame;
            Transport tr;
            int queued;
            Job now = null;
            Examiner d0;
            synchronized (lock) {
                d0 = doctor;
                frame = null;
                tr = transport;
                queued = 0;
                while (true) {
                    if (request != mine || !running) {
                        return "arrêt";
                    }
                    if (dropped) {
                        return "liaison perdue";
                    }
                    if (job != null) {
                        now = job;
                        job = null;
                        break;
                    }
                    Item head = urgent.isEmpty() ? normal.peek() : urgent.peek();
                    if (head == null) {
                        waitFor(0);
                        continue;
                    }
                    long d = pacer.delay(System.currentTimeMillis());
                    if (d > 0) {
                        waitFor(d);
                        continue;
                    }
                    frame = head.frames.get(0);
                    ArrayDeque<Item> from = urgent.isEmpty() ? normal : urgent;
                    from.poll();
                    if (head.frames.size() > 1) {
                        from.addFirst(new Item(head.key,
                                head.frames.subList(1, head.frames.size())));
                    }
                    queued = count();
                    tr = transport;
                    break;
                }
            }
            if (now != null) {
                if (d0 != null) {
                    now.run(d0);
                    pacer.sent(tr.airtimeMs(60) + tr.gapMs() - 600, System.currentTimeMillis());
                }
                continue;
            }
            tr.send(frame);
            pacer.sent(tr.airtimeMs(frame.length) + tr.gapMs() - 600,
                    System.currentTimeMillis());
            sent++;
            listener.onCounts(sent, queued);
        }
    }

    private void waitFor(long ms) {
        try {
            lock.wait(ms);
        } catch (InterruptedException e) {
            Log.w(TAG, "interrompu");
        }
    }

    private void setState(State s, String detail) {
        state = s;
        listener.onState(s, detail);
    }

    // --- arrivees ---

    @Override
    public void onBytes(Transport from, byte[] data, int length) {
        Kiss.Decoder d;
        synchronized (lock) {
            if (from != transport) {
                return;
            }
            d = decoder;
        }
        d.feed(data, length);
        Examiner doc = doctor;
        if (doc != null) {
            doc.feed(data, length);
        }
    }

    private boolean current(Transport from) {
        synchronized (lock) {
            return from == transport;
        }
    }

    @Override
    public void onPacket(Transport from, byte[] ax25) {
        if (current(from)) {
            pacer.heard(System.currentTimeMillis(), random.nextInt(1200));
            listener.onFrame(ax25);
        }
    }

    @Override
    public void onRadioPosition(Transport from, int id, double lat, double lon, double alt) {
        if (current(from)) {
            listener.onRadioPosition(id, lat, lon, alt);
        }
    }

    @Override
    public void onNote(Transport from, String line) {
        if (current(from)) {
            listener.onLog(line);
        }
    }

    @Override
    public void onClosed(Transport from, String reason) {
        synchronized (lock) {
            if (from == transport) {
                dropped = true;
                lock.notifyAll();
            }
        }
    }

    private void onKiss(int command, byte[] body) {
        if (command == Kiss.CMD_DATA) {
            pacer.heard(System.currentTimeMillis(), random.nextInt(1200));
            listener.onFrame(body);
        } else if (command == Kiss.CMD_SET_HARDWARE && body.length >= 3 && body[0] == 'Q') {
            onRadioStatus(body);
        }
    }

    /** Reponses "Q" du firmware DM32-M6OER (docs/spec/aprs.md, partie 9). */
    private void onRadioStatus(byte[] b) {
        int event = b[2];
        if (event == 1) {
            listener.onLog("⚠ La radio a refusé la trame (indicatif ou fréquence).");
        } else if (event == 3) {
            listener.onLog("La radio n'a pas pu émettre, elle va réessayer.");
        } else if (event == 4 && b.length >= 5) {
            String[] reasons = {
                    "prête", "pas d'indicatif dans la radio", "pas de fréquence de données",
                    "fréquence hors bandes amateur", "pas de position", "pas de modem FM",
                    "occupée", "pas sur un canal DMR", "pas d'ID DMR"
            };
            String call = new String(b, 5, b.length - 5, StandardCharsets.US_ASCII);
            String why = b[3] >= 0 && b[3] < reasons.length ? reasons[b[3]] : "code " + b[3];
            listener.onLog("DM-32 : " + why
                    + (call.isEmpty() ? "" : ", indicatif " + call));
            if (b[4] >= 2) {
                pacer.setSlow(false);
                listener.onLog("Mode Data actif : débit normal.");
            } else {
                listener.onLog("KISS simple : 3 trames puis une toutes les 10 s. "
                        + "Passe « KISS on USB » sur Data pour aller plus vite.");
            }
            synchronized (lock) {
                lock.notifyAll();
            }
        }
    }
}
