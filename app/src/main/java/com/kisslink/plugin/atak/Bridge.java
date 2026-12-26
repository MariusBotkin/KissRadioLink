package com.kisslink.plugin.atak;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.BatteryManager;
import android.os.Looper;
import android.os.Handler;
import android.os.Bundle;
import android.util.Log;

import com.atakmap.android.contact.Contact;
import com.atakmap.android.contact.Contacts;
import com.atakmap.android.contact.IndividualContact;
import com.atakmap.android.contact.PluginConnector;
import com.atakmap.android.cot.CotMapComponent;
import com.atakmap.android.ipc.AtakBroadcast;
import com.atakmap.android.maps.MapView;
import com.atakmap.android.maps.Marker;
import com.atakmap.comms.CommsLogger;
import com.atakmap.comms.CommsMapComponent;
import com.atakmap.coremap.cot.event.CotEvent;
import com.atakmap.coremap.maps.coords.GeoPoint;
import com.kisslink.plugin.link.RadioLink;
import com.kisslink.plugin.link.RadioSetup;
import com.kisslink.plugin.link.Target;
import com.kisslink.plugin.proto.Aprs;
import com.kisslink.plugin.proto.Ax25;
import com.kisslink.plugin.proto.Fragments;
import com.kisslink.plugin.proto.Packet;
import com.kisslink.plugin.proto.Point;
import com.kisslink.plugin.proto.Vault;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Le passage entre ATAK et la radio, dans les deux sens. */
public final class Bridge implements RadioLink.Listener {
    private static final String TAG = "KissLink";
    /** ATAK previent les plugins par cette annonce quand on ecrit dans All Chat Rooms. */
    private static final String CHAT_ALL =
            "com.atakmap.android.chat.SEND_MESSAGE_ALL_CHAT_ROOMS";
    /** Et par celle-ci, choisie par nous, quand on ecrit a un contact radio. */
    private static final String CHAT_DIRECT = "com.kisslink.plugin.SEND_DIRECT";
    /** Un repere renvoye en boucle par ATAK (Auto Send) ne repart pas avant ce delai. */
    private static final long MARKER_REPEAT_MS = 120_000;
    private static final long ALERT_REPEAT_MS = 30_000;
    private static final int DIRECT_TRIES = 3;
    private static final long DIRECT_RETRY_MS = 25_000;

    /** Ce que le panneau affiche. Appele depuis n'importe quel fil. */
    public interface View {
        void refresh();

        void log(String line);
    }

    private static final class Pending {
        String station;
        List<Packet> parts;
        int tries;
        long next;
    }

    private final MapView map;
    public final Prefs prefs;
    private final RadioLink link;
    private volatile View view;

    /** null tant que la cle n'est pas prete : rien ne part et rien n'est lu. */
    private volatile Vault vault;
    private int vaultRequest;
    private volatile Target.Kind kind;

    private final Fragments.Reassembler reassembler = new Fragments.Reassembler();
    private final Fragments.Sender fragments = new Fragments.Sender();
    /** Nom affiche de chaque station entendue. */
    private final Map<String, String> names = new ConcurrentHashMap<>();
    private final Set<String> contacts = ConcurrentHashMap.newKeySet();
    private final Map<String, Long> recentChats = lru(200);
    private final Map<String, Long> recentItems = lru(200);
    /** Objets arrives par radio : ne jamais les renvoyer sur l'air. */
    private final Map<String, Long> fromRadio = lru(500);
    private final Map<Integer, Pending> directs = new LinkedHashMap<>();
    private final Map<String, Long> refusals = lru(50);
    private final Map<String, Long> recent = lru(80);
    private volatile long ssidChanged;
    /** Trames sorties de la radio, meme celles que le plugin ne garde pas. */
    private volatile int heardFrames;
    private int chatId = new Random().nextInt(0x7FFFFFFF);

    public volatile RadioLink.State state = RadioLink.State.OFF;
    public volatile String detail = "";
    public volatile int sent;
    public volatile int queued;
    public volatile int received;
    public volatile int refused;

    /** Plusieurs plugins peuvent ecouter en meme temps, contrairement au PreSendProcessor. */
    private final CommsLogger sendHook = new CommsLogger() {
        @Override
        public void logSend(CotEvent event, String destination) {
            // Un envoi adresse a un contact ou a un serveur precis n'a pas a partir sur l'air
            if ("broadcast".equals(destination)) {
                onBroadcast(event, false);
            }
        }

        /** Point envoye a un contact : il part sur l'air si ce contact est joint par radio. */
        @Override
        public void logSend(CotEvent event, String[] toUids) {
            if (toUids == null) {
                return;
            }
            for (String to : toUids) {
                if (to != null && to.startsWith(CotFactory.UID_PREFIX)) {
                    onBroadcast(event, true);
                    return;
                }
            }
        }

        @Override
        public void logReceive(CotEvent event, String rxid, String server) {
        }

        public void dispose() {
        }
    };

    private final BroadcastReceiver chatHook = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            Bundle m = intent.getBundleExtra("MESSAGE");
            if (m == null) {
                return;
            }
            if (CHAT_DIRECT.equals(intent.getAction())) {
                sendDirect(m.getString("conversationId"), m.getString("message"));
            } else if (prefs.sendChat()) {
                sendChat(m.getString("message"));
            }
        }
    };

    public Bridge(MapView map) {
        this.map = map;
        prefs = new Prefs(map.getContext());
        link = new RadioLink(map.getContext(), this);
        applySettings();
        loadVault();
        AtakBroadcast.DocumentedIntentFilter f = new AtakBroadcast.DocumentedIntentFilter();
        f.addAction(CHAT_ALL);
        f.addAction(CHAT_DIRECT);
        AtakBroadcast.getInstance().registerReceiver(chatHook, f);
        CommsMapComponent.getInstance().registerCommsLogger(sendHook);
    }

    private static <K> Map<K, Long> lru(final int max) {
        return Collections.synchronizedMap(new LinkedHashMap<K, Long>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<K, Long> e) {
                return size() > max;
            }
        });
    }

    public void dispose() {
        AtakBroadcast.getInstance().unregisterReceiver(chatHook);
        CommsMapComponent.getInstance().unregisterCommsLogger(sendHook);
        link.dispose();
        view = null;
        for (String uid : contacts) {
            Contacts.getInstance().removeContactByUuid(uid);
        }
    }

    public void setView(View v) {
        view = v;
    }

    public void applySettings() {
        link.setCallsign(prefs.callsign());
        link.setAnytoneCode(prefs.anytoneCode());
        link.configure(prefs.baud(), prefs.limitSerial(), prefs.peers(),
                prefs.intervalSeconds());
    }

    /** Prepare la cle hors du fil principal : le calcul dure environ une seconde. */
    public void loadVault() {
        final int mine;
        synchronized (this) {
            vault = null;
            mine = ++vaultRequest;
        }
        new Thread(() -> {
            Vault v = null;
            String problem = null;
            Vault.Mode mode = prefs.mode();
            try {
                if (mode == Vault.Mode.OPEN) {
                    v = new Vault(mode, null);
                } else {
                    String secret = prefs.secret();
                    if (secret.length() < Vault.MIN_SECRET) {
                        problem = "clé illisible, saisis-la de nouveau dans Sécurité. "
                                + "Rien n'est émis en attendant.";
                    } else {
                        v = new Vault(mode, Vault.derive(prefs.network(), secret));
                    }
                }
            } catch (GeneralSecurityException e) {
                problem = "chiffrement indisponible sur ce téléphone, rien n'est émis.";
            }
            synchronized (this) {
                if (mine != vaultRequest) {
                    return;
                }
                vault = v;
                link.setSealed(v != null && v.mode() == Vault.Mode.SEALED);
            }
            if (problem != null) {
                log("⚠ " + problem);
            } else if (mode != Vault.Mode.OPEN) {
                log("Clé prête. Code de contrôle : " + v.checkCode()
                        + ", identique sur tous les téléphones du réseau.");
            }
            refresh();
        }, "KissLink-key").start();
    }

    /** Pour le panneau. */
    public String securityLabel() {
        Vault v = vault;
        if (v == null) {
            return "clé en préparation";
        }
        switch (v.mode()) {
            case SEALED:
                return "chiffré AES-256, code " + v.checkCode();
            case SIGNED:
                return "en clair signé, code " + v.checkCode();
            default:
                return "en clair";
        }
    }

    public void connect(Target t) {
        kind = t.kind;
        prefs.setLastTarget(t);
        link.connect(t);
    }

    public void disconnect() {
        link.disconnect();
    }

    public int stationCount() {
        return names.size();
    }

    // --- ATAK vers radio ---

    private String me() {
        return prefs.ssid() == 0 ? prefs.callsign() : prefs.callsign() + "-" + prefs.ssid();
    }

    /** Pret pour l'emission ? Sinon le dit et renvoie false. */
    private boolean canSend() {
        Vault v = vault;
        if (state != RadioLink.State.ON) {
            return false;
        }
        if (v == null) {
            log("⚠ Rien n'est émis : la clé n'est pas prête.");
            return false;
        }
        String id = prefs.callsign();
        boolean amateur = v.mode() != Vault.Mode.SEALED && kind != Target.Kind.MOTO
                && kind != Target.Kind.DMR;
        if (amateur ? !Ax25.isValidCallsign(id) : !id.matches("[A-Z0-9]{2,6}")) {
            log(amateur ? "⚠ Rien n'est émis : renseigne ton indicatif radioamateur dans Réglages."
                    : "⚠ Rien n'est émis : renseigne ton identifiant dans Réglages.");
            return false;
        }
        return true;
    }

    private byte[] frame(Packet p) {
        Vault v = vault;
        if (v == null) {
            throw new IllegalStateException("cle absente");
        }
        byte[] info = v.wrap(me(), p, System.currentTimeMillis()).encode();
        remember(info);
        return Ax25.encode(prefs.callsign(), prefs.ssid(), info);
    }

    private boolean transmit(String key, boolean urgent, List<Packet> packets) {
        try {
            List<byte[]> frames = new ArrayList<>();
            for (Packet p : packets) {
                frames.add(frame(p));
            }
            return link.send(key, urgent, frames);
        } catch (IllegalStateException e) {
            Log.e(TAG, "emission", e);
            log("⚠ Rien n'est émis : chiffrement impossible.");
            return false;
        }
    }

    private boolean transmit(String key, boolean urgent, Packet p) {
        return transmit(key, urgent, Collections.singletonList(p));
    }

    public void sendPosition(boolean manual) {
        if (state != RadioLink.State.ON) {
            if (manual) {
                log("⚠ Radio non connectée.");
            }
            return;
        }
        if (!canSend()) {
            return;
        }
        Marker self = map.getSelfMarker();
        GeoPoint g = self == null ? null : self.getPoint();
        if (g == null || !g.isValid() || (g.getLatitude() == 0 && g.getLongitude() == 0)) {
            if (manual) {
                log("⚠ ATAK n'a pas encore ta position.");
            }
            return;
        }
        Packet.Position p = new Packet.Position();
        p.lat = g.getLatitude();
        p.lon = g.getLongitude();
        p.alt = g.getAltitude();
        p.speed = self.getTrackSpeed();
        p.course = self.getTrackHeading();
        p.name = map.getDeviceCallsign();
        p.team = prefs.team();
        BatteryManager bm = (BatteryManager) map.getContext()
                .getSystemService(Context.BATTERY_SERVICE);
        if (bm != null) {
            int level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
            p.battery = level >= 0 && level <= 100 ? level : -1;
        }
        if (transmit("position", false, Packet.position(prefs.callsign(), p)) && manual) {
            log("Position mise en file.");
        }
    }

    public void sendTest() {
        if (state != RadioLink.State.ON) {
            log("⚠ Radio non connectée.");
        } else if (canSend()) {
            if (link.canExamine()) {
                try {
                    link.test(frame(Packet.ping(prefs.callsign())));
                    log("Test en cours…");
                } catch (IllegalStateException e) {
                    log("⚠ Rien n'est émis : chiffrement impossible.");
                }
            } else if (transmit(null, true, Packet.ping(prefs.callsign()))) {
                log("Trame de test mise en file.");
            }
        }
    }

    public boolean isAnytone() {
        return link.isAnytone();
    }

    /** Radio que le plugin ne sait pas regler : dit quoi faire a la main. */
    public void explainRadio() {
        String how = link.advice();
        log("Cette radio se règle à la main. "
                + (how == null ? "Mets-la en mode KISS TNC, sur un canal FM simplex." : how));
    }

    /** Ecoute 30 s et dit ou une trame se perd : sur l'air, dans la radio ou dans le plugin. */
    public void listenTest() {
        if (state != RadioLink.State.ON) {
            log("⚠ Radio non connectée.");
            return;
        }
        log("Écoute pendant 30 secondes. Touche « Test radio » sur l'autre téléphone maintenant.");
        final int before = heardFrames;
        if (link.canExamine()) {
            link.listen(() -> heardFrames - before);
        } else {
            new Handler(Looper.getMainLooper()).postDelayed(() -> log(heardFrames > before
                    ? "✓ " + (heardFrames - before) + " trame(s) reçue(s)."
                    : "⚠ Aucune trame reçue de la radio."), 30_000);
        }
    }

    public boolean canSetUpRadio() {
        return link.canExamine();
    }

    public boolean isDmr() {
        return kind == Target.Kind.DMR;
    }

    public void setUpRadio(RadioSetup setup) {
        if (!link.canExamine()) {
            log("⚠ Connecte d'abord une radio.");
        } else if (!isDmr() && !Ax25.isValidCallsign(prefs.callsign())) {
            log("⚠ Renseigne d'abord ton indicatif radioamateur dans Réglages.");
        } else {
            log("Réglage de la radio…");
            link.setUpRadio(setup);
        }
    }

    private synchronized int nextChatId() {
        chatId = (chatId + 1) & 0x7FFFFFFF;
        return chatId;
    }

    private void sendChat(String text) {
        // Radio non connectee : le plugin est installe mais ne sert pas, on ne dit rien
        if (text == null || text.trim().isEmpty() || state != RadioLink.State.ON
                || !canSend()) {
            return;
        }
        List<Packet> packets = new ArrayList<>();
        for (String part : Packet.splitText(text.trim(), Packet.MAX_CHAT_BYTES)) {
            packets.add(Packet.chat(prefs.callsign(), nextChatId(), part));
        }
        log(transmit(null, true, packets) ? "Chat → radio : " + text.trim()
                : "⚠ Chat non envoyé : file pleine.");
    }

    private void sendDirect(String uid, String text) {
        if (uid == null || text == null || text.trim().isEmpty()) {
            return;
        }
        if (!uid.startsWith(CotFactory.UID_PREFIX)) {
            log("⚠ Les groupes ne passent pas par la radio : écris à une personne ou à tous.");
            return;
        }
        if (state != RadioLink.State.ON) {
            log("⚠ Message privé non envoyé : radio non connectée.");
            return;
        }
        if (!canSend()) {
            return;
        }
        String station = uid.substring(CotFactory.UID_PREFIX.length());
        if (station.length() > 9 || station.startsWith("DMR")) {
            log("⚠ Cette radio n'a pas de téléphone avec le plugin : message non envoyé.");
            return;
        }
        for (String part : Packet.splitText(text.trim(), Packet.MAX_CHAT_BYTES)) {
            Pending p = new Pending();
            int id = nextChatId();
            p.station = station;
            p.parts = Collections.singletonList(Packet.direct(id, station, part));
            synchronized (directs) {
                directs.put(id, p);
            }
        }
        tick();
    }

    /** Toutes les 2 secondes : renvois de messages prives et demandes de reparation. */
    public void tick() {
        Vault v = vault;
        if (state != RadioLink.State.ON || v == null) {
            return;
        }
        long now = System.currentTimeMillis();
        List<Packet> again = new ArrayList<>();
        List<String> lost = new ArrayList<>();
        synchronized (directs) {
            for (Iterator<Pending> it = directs.values().iterator(); it.hasNext();) {
                Pending p = it.next();
                if (now < p.next) {
                    continue;
                }
                if (p.tries >= DIRECT_TRIES) {
                    it.remove();
                    lost.add(p.station);
                } else {
                    p.tries++;
                    // Compte a partir de la fin probable de la file, pas de maintenant
                    p.next = now + DIRECT_RETRY_MS * p.tries + queued * 2_000L;
                    again.addAll(p.parts);
                }
            }
        }
        for (String s : lost) {
            log("⚠ Pas de réponse de " + name(s) + ", message peut-être non reçu.");
        }
        if (!again.isEmpty() && canSend()) {
            transmit(null, true, again);
        }
        if (v.mode() == Vault.Mode.OPEN && prefs.callsign().isEmpty()) {
            return; // telephone en simple ecoute
        }
        List<Packet> repairs = reassembler.repairs(now);
        if (!repairs.isEmpty() && canSend()) {
            log("Objet reçu incomplet : morceaux manquants redemandés.");
            transmit(null, true, repairs);
        }
    }

    /** Appele par ATAK a chaque diffusion a tout le monde. Ne doit jamais bloquer. */
    private void onBroadcast(CotEvent event, boolean asked) {
        if (event == null) {
            return;
        }
        String uid = event.getUID();
        String type = event.getType();
        boolean alert = CotFactory.isAlert(type);
        if (uid == null || !(alert || CotFactory.isMapItem(type))
                || uid.equals(MapView.getDeviceUid()) || uid.startsWith(CotFactory.UID_PREFIX)
                || uid.startsWith("APRS-") || (!asked && fromRadio.containsKey(uid))) {
            return;
        }
        if (state != RadioLink.State.ON) {
            refuse("Point non envoyé", "radio non connectée");
            return;
        }
        if (!(alert ? prefs.sendAlerts() : asked || prefs.sendMarkers())) {
            refuse(alert ? "Alerte non envoyée" : "Point non envoyé",
                    "l'envoi est coupé dans le panneau du plugin");
            return;
        }
        long now = System.currentTimeMillis();
        String key = uid + type;
        Long last = recentItems.get(key);
        long wait = asked ? 5_000 : alert ? ALERT_REPEAT_MS : MARKER_REPEAT_MS;
        if ((last != null && now - last < wait) || !canSend()) {
            return;
        }
        try {
            Packet one = alert ? null : CotFactory.compact(event);
            List<Packet> packets = one != null ? Collections.singletonList(one)
                    : fragments.split(CotFactory.compress(event), now);
            if (packets.isEmpty()) {
                recentItems.put(key, now);
                log("⚠ Objet trop lourd pour la radio, non envoyé.");
            } else if (transmit(uid, alert || asked, packets)) {
                recentItems.put(key, now);
                log((alert ? "ALERTE → radio (" : "Point → radio (") + packets.size()
                        + (packets.size() > 1 ? " trames)" : " trame)"));
            } else {
                log("⚠ Objet non envoyé : file pleine.");
            }
        } catch (IOException e) {
            Log.w(TAG, "objet", e);
        }
    }

    // --- radio vers ATAK ---

    @Override
    public void onFrame(byte[] raw) {
        Ax25 f = Ax25.decode(raw);
        Vault v = vault;
        if (f == null || v == null) {
            return;
        }
        String station = f.station();
        heardFrames++;
        if (station.equals(me())) {
            if (sentByUs(f.info)) {
                return; // notre propre trame repetee par un relais
            }
            // Un autre telephone a le meme numero : on en change, sinon il serait ignore
            changeSsid();
        }
        received++;
        try {
            if (Ax25.PLUGIN_DEST.equals(f.dest)) {
                Packet p = Packet.decode(f.info);
                if (p != null) {
                    Vault.Opened o = v.open(station, p, System.currentTimeMillis());
                    if (o.refused != null) {
                        refused++;
                        refuse(station, o.refused);
                    } else {
                        onPacket(station, o.packet,
                                v.mode() == Vault.Mode.SIGNED && !o.trusted);
                    }
                }
            } else if (v.mode() != Vault.Mode.SEALED) {
                double[] pos = Aprs.position(f.dest, f.infoText());
                if (pos != null) {
                    dispatch(CotFactory.aprs(station, pos[0], pos[1]));
                    log("APRS : " + station);
                }
            }
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "trame illisible de " + station, e); // donnees venues de l'air
        }
        refresh();
    }

    /** Nos dernieres trames, pour les reconnaitre quand un relais les repete. */
    private void remember(byte[] info) {
        synchronized (recent) {
            recent.put(Arrays.toString(info), 0L);
        }
    }

    private boolean sentByUs(byte[] info) {
        synchronized (recent) {
            return recent.containsKey(Arrays.toString(info));
        }
    }

    private void changeSsid() {
        long now = System.currentTimeMillis();
        if (now - ssidChanged < 60_000) {
            return;
        }
        ssidChanged = now;
        String old = me();
        int n = prefs.ssid();
        while (n == prefs.ssid()) {
            n = 1 + new Random().nextInt(15);
        }
        prefs.setIdentity(prefs.callsign(), n);
        log("⚠ Un autre téléphone utilise aussi " + old + ". Celui-ci devient " + me() + ".");
    }

    /** Une ligne par minute et par cause, pour ne pas noyer le journal. */
    private void refuse(String station, String why) {
        long now = System.currentTimeMillis();
        Long last = refusals.get(station + why);
        if (last == null || now - last > 60_000) {
            refusals.put(station + why, now);
            log("⚠ " + station + " : " + why + ".");
        }
    }

    private String name(String station) {
        String n = names.get(station);
        return n == null ? station : n;
    }

    private void heard(String station, String name) {
        names.put(station, name);
        registerContact(station, name);
    }

    private void onPacket(String station, Packet p, boolean unverified) throws IOException {
        String mark = unverified ? " (non vérifié)" : "";
        switch (p.type) {
            case Packet.GPS:
                Packet.Position pos = Packet.readPosition(p.payload);
                if (pos != null) {
                    pos.name += mark;
                    dispatch(CotFactory.position(station, pos));
                    heard(station, pos.name);
                    log("Position : " + pos.name + " (" + station + ")");
                }
                break;
            case Packet.CHAT:
                onChat(station, Packet.readChat(p.payload), mark);
                break;
            case Packet.DIRECT:
                onDirect(station, Packet.readDirect(p.payload), mark);
                break;
            case Packet.DIRECT_ACK:
                Packet.Direct ack = Packet.readDirect(p.payload);
                if (ack != null && ack.target.equals(me())) {
                    Pending done;
                    synchronized (directs) {
                        done = directs.get(ack.id);
                        if (done != null && done.station.equals(station)) {
                            directs.remove(ack.id);
                        } else {
                            done = null;
                        }
                    }
                    if (done != null) {
                        log("✓ Message remis à " + name(station));
                    }
                }
                break;
            case Packet.REPAIR:
                List<Packet> again = fragments.onRepair(me(), p.payload,
                        System.currentTimeMillis());
                if (!again.isEmpty() && canSend() && transmit(null, true, again)) {
                    log(again.size() + " morceau(x) renvoyé(s) à " + name(station));
                }
                break;
            case Packet.PING:
                if (!names.containsKey(station)) {
                    heard(station, station + mark);
                }
                log("Test reçu de " + station + mark);
                break;
            case Packet.COT:
                onCot(station, p.payload, mark);
                break;
            case Packet.POINT:
                Point point = Point.decode(p.payload);
                if (point != null) {
                    receive(station, CotFactory.point(point, station), mark);
                }
                break;
            case Packet.COT_FRAGMENT:
                byte[] whole = reassembler.add(station, p.payload,
                        System.currentTimeMillis());
                if (whole != null) {
                    onCot(station, whole, mark);
                }
                break;
            default:
                Log.d(TAG, "type inconnu " + p.type);
        }
    }

    private void onChat(String station, Packet.Chat c, String mark) {
        if (c == null || recentChats.put(station + "/" + c.id, 1L) != null) {
            return;
        }
        String text = c.text + mark;
        if (!c.isPublic()) {
            String id = prefs.callsign();
            if (id.isEmpty() || !c.room.equalsIgnoreCase(id)) {
                return; // message prive pour quelqu'un d'autre
            }
            text = "(pour toi) " + text;
        }
        if (!names.containsKey(station)) {
            heard(station, station + mark);
        }
        dispatch(CotFactory.chat(station, name(station), text, CotFactory.ALL_CHAT,
                CotFactory.ALL_CHAT));
        log("Chat de " + name(station) + " : " + text);
    }

    private void onDirect(String station, Packet.Direct d, String mark) {
        if (d == null || !d.target.equals(me())) {
            return;
        }
        // L'accuse repart a chaque fois : le precedent s'est peut-etre perdu
        if (canSend()) {
            transmit(null, true, Packet.directAck(d.id, station));
        }
        if (recentChats.put(station + "/d" + d.id, 1L) != null) {
            return;
        }
        if (!names.containsKey(station)) {
            heard(station, station + mark);
        }
        dispatch(CotFactory.chat(station, name(station), d.text + mark, MapView.getDeviceUid(),
                map.getDeviceCallsign()));
        log("Message privé de " + name(station));
    }

    private void onCot(String station, byte[] data, String mark) throws IOException {
        receive(station, CotFactory.decompress(data), mark);
    }

    private void receive(String station, CotEvent e, String mark) {
        boolean alert = e != null && CotFactory.isAlert(e.getType());
        if (e == null || !e.isValid() || !(alert || CotFactory.isMapItem(e.getType()))
                || e.getUID().equals(MapView.getDeviceUid())) {
            return;
        }
        fromRadio.put(e.getUID(), 1L);
        dispatch(e);
        log((alert ? "⚠ ALERTE reçue de " : "Point reçu de ") + name(station) + mark);
    }

    @Override
    public void onRadioPosition(int radioId, double lat, double lon, double alt) {
        received++;
        dispatch(CotFactory.radio(radioId, lat, lon, alt));
        names.put("DMR" + radioId, "Radio " + radioId);
        log("Position GPS de la radio " + radioId);
        refresh();
    }

    /** Rend la station joignable depuis la liste des contacts d'ATAK. */
    private void registerContact(final String station, final String name) {
        final String uid = CotFactory.uid(station);
        map.post(() -> {
            try {
                Contact c = Contacts.getInstance().getContactByUuid(uid);
                if (c == null) {
                    IndividualContact fresh = new IndividualContact(name, uid,
                            map.getRootGroup().deepFindUID(uid));
                    fresh.addConnector(new PluginConnector(CHAT_DIRECT));
                    Contacts.getInstance().addContact(fresh);
                    contacts.add(uid);
                } else if (c instanceof IndividualContact && ((IndividualContact) c)
                        .getConnector(PluginConnector.CONNECTOR_TYPE) == null) {
                    ((IndividualContact) c).addConnector(new PluginConnector(CHAT_DIRECT));
                    contacts.add(uid);
                }
            } catch (RuntimeException e) {
                Log.w(TAG, "contact " + uid, e);
            }
        });
    }

    private static void dispatch(CotEvent e) {
        CotMapComponent.getInternalDispatcher().dispatch(e);
    }

    // --- etat ---

    @Override
    public void onState(RadioLink.State s, String d) {
        state = s;
        detail = d == null ? "" : d;
        if (s != RadioLink.State.ON) {
            queued = 0;
        }
        refresh();
    }

    @Override
    public void onCounts(int newSent, int newQueued) {
        sent = newSent;
        queued = newQueued;
        refresh();
    }

    @Override
    public void onLog(String line) {
        log(line);
    }

    private void refresh() {
        View v = view;
        if (v != null) {
            v.refresh();
        }
    }

    public void log(String line) {
        Log.i(TAG, line);
        View v = view;
        if (v != null) {
            v.log(line);
        }
    }
}
