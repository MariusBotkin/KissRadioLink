package com.kisslink.plugin.atak;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.text.InputFilter;
import android.text.InputType;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import com.atakmap.android.dropdown.DropDown;
import com.atakmap.android.dropdown.DropDownReceiver;
import com.atakmap.android.maps.MapView;
import com.kisslink.plugin.R;
import com.kisslink.plugin.link.Finder;
import com.kisslink.plugin.link.RadioLink;
import com.kisslink.plugin.link.RadioSetup;
import com.kisslink.plugin.link.Target;
import com.kisslink.plugin.proto.Ax25;
import com.kisslink.plugin.proto.Peers;
import com.kisslink.plugin.proto.Vault;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Le panneau du plugin. */
public final class Panel extends DropDownReceiver implements DropDown.OnStateListener,
        Bridge.View {
    public static final String SHOW = "com.kisslink.plugin.SHOW";
    private static final String TAG = "KissLink";
    private static final int MAX_LINES = 80;
    private static final Integer[] BAUDS = {
            9600, 19200, 38400, 57600, 115200
    };

    private final Bridge bridge;
    private final Context atak;
    private final Ui ui;
    private final ArrayDeque<String> lines = new ArrayDeque<>();

    private View root;
    private TextView identity;
    private View dot;
    private TextView status;
    private TextView radio;
    private TextView security;
    private TextView connect;
    private TextView sent;
    private TextView received;
    private TextView stations;
    private TextView waiting;
    private TextView refused;
    private TextView last;
    private TextView journal;
    private View actions;
    private boolean searching;

    /** plugin : le contexte du plugin, pour ses icones. */
    public Panel(MapView map, Context plugin, Bridge bridge) {
        super(map);
        this.bridge = bridge;
        this.atak = map.getContext();
        this.ui = new Ui(atak, plugin);
        bridge.setView(this);
    }

    @Override
    public void disposeImpl() {
        bridge.setView(null);
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        if (!SHOW.equals(intent.getAction()) || isVisible()) {
            return;
        }
        if (root == null) {
            root = build();
        }
        ViewGroup parent = (ViewGroup) root.getParent();
        if (parent != null) {
            parent.removeView(root);
        }
        update();
        showDropDown(root, HALF_WIDTH, FULL_HEIGHT, FULL_WIDTH, HALF_HEIGHT, false, this);
    }

    // --- construction ---

    private View build() {
        LinearLayout box = ui.column();
        box.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(24));
        box.addView(header());
        box.addView(stateCard(), ui.below(10));
        actions = actionTiles();
        box.addView(actions, ui.below(10));

        last = ui.text("", 15, Ui.TEXT);
        last.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12));
        last.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        box.addView(last, ui.below(10));

        box.addView(ui.section("Envoi par radio"));
        box.addView(sendingCard());

        LinearLayout head = ui.row();
        head.addView(ui.section("Journal"), new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        head.addView(ui.link("Copier", v -> copy()));
        head.addView(ui.link("Effacer", v -> {
            lines.clear();
            update();
        }));
        box.addView(head);
        LinearLayout card = ui.card();
        journal = ui.text("", 14, Ui.MUTED);
        journal.setLineSpacing(ui.dp(4), 1);
        journal.setTextIsSelectable(true);
        card.addView(journal);
        box.addView(card);

        ScrollView scroll = new ScrollView(atak);
        scroll.setBackgroundColor(Ui.BG);
        scroll.addView(box);
        return scroll;
    }

    private View header() {
        LinearLayout row = ui.row();
        row.addView(ui.bold("KISS Radio Link", 20, Ui.TEXT), new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        LinearLayout chip = ui.item(R.drawable.kl_person, "", null, v -> settings());
        // L'indicatif ouvre les reglages : c'est la premiere chose a remplir
        LinearLayout words = (LinearLayout) chip.getChildAt(1);
        words.setPadding(ui.dp(8), 0, 0, 0);
        words.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        identity = (TextView) words.getChildAt(0);
        chip.setMinimumHeight(ui.dp(48));
        row.addView(chip);
        return row;
    }

    private View stateCard() {
        LinearLayout card = ui.card();
        LinearLayout top = ui.row();
        dot = new View(atak);
        LinearLayout.LayoutParams d = new LinearLayout.LayoutParams(ui.dp(12), ui.dp(12));
        d.rightMargin = ui.dp(12);
        top.addView(dot, d);
        status = ui.bold("", 22, Ui.TEXT);
        top.addView(status);
        card.addView(top);
        radio = ui.text("", 15, Ui.MUTED);
        radio.setPadding(ui.dp(24), ui.dp(2), 0, 0);
        card.addView(radio);

        LinearLayout safe = ui.item(R.drawable.kl_lock, "", null, v -> security());
        safe.setMinimumHeight(ui.dp(48));
        security = (TextView) ((LinearLayout) safe.getChildAt(1)).getChildAt(0);
        security.setTextSize(15);
        card.addView(safe, ui.below(14));

        LinearLayout figures = ui.row();
        sent = figure(figures, "Envoyées");
        received = figure(figures, "Reçues");
        stations = figure(figures, "Stations");
        waiting = figure(figures, "En attente");
        card.addView(figures, ui.below(14));
        refused = ui.text("", 14, Ui.WARN);
        card.addView(refused, ui.below(8));

        connect = ui.button("", true, v -> {
            if (bridge.state == RadioLink.State.OFF) {
                choose();
            } else {
                bridge.disconnect();
                log("Déconnecté.");
            }
        });
        card.addView(connect, ui.below(14));
        return card;
    }

    private TextView figure(LinearLayout row, String label) {
        LinearLayout c = ui.column();
        TextView n = ui.bold("0", 20, Ui.TEXT);
        c.addView(n);
        TextView l = ui.text(label, 13, Ui.MUTED);
        Ui.oneLine(l);
        c.addView(l);
        row.addView(c, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        return n;
    }

    private View actionTiles() {
        LinearLayout grid = ui.column();
        LinearLayout a = new LinearLayout(atak);
        a.addView(ui.tile(R.drawable.kl_position, "Envoyer ma position",
                v -> bridge.sendPosition(true)), ui.share(0));
        a.addView(ui.tile(R.drawable.kl_tune, "Régler la radio", v -> radioSetup()),
                ui.share(10));
        LinearLayout b = new LinearLayout(atak);
        b.addView(ui.tile(R.drawable.kl_send, "Test radio", v -> bridge.sendTest()),
                ui.share(0));
        b.addView(ui.tile(R.drawable.kl_listen, "Test réception", v -> bridge.listenTest()),
                ui.share(10));
        grid.addView(a);
        grid.addView(b, ui.below(10));
        return grid;
    }

    private View sendingCard() {
        final Prefs p = bridge.prefs;
        LinearLayout card = ui.card();
        card.setPadding(ui.dp(16), ui.dp(4), ui.dp(16), ui.dp(4));
        card.addView(ui.toggle("Ma position", "À intervalle régulier",
                p.sendPosition(), p::setSendPosition));
        card.addView(ui.divider());
        card.addView(ui.toggle("Chat", "Les messages à All Chat Rooms", p.sendChat(),
                p::setSendChat));
        card.addView(ui.divider());
        card.addView(ui.toggle("Points et dessins", "Ceux que tu envoies depuis ATAK",
                p.sendMarkers(), p::setSendMarkers));
        card.addView(ui.divider());
        card.addView(ui.toggle("Alertes d'urgence", null, p.sendAlerts(), p::setSendAlerts));
        return card;
    }

    private void copy() {
        ClipboardManager clip = (ClipboardManager) atak
                .getSystemService(Context.CLIPBOARD_SERVICE);
        if (clip == null || lines.isEmpty()) {
            return;
        }
        clip.setPrimaryClip(ClipData.newPlainText("KISS Radio Link",
                TextUtils.join("\n", lines)));
        log("Journal copié.");
    }

    // --- choix de la radio ---

    private void choose() {
        if (searching) {
            return;
        }
        final Target last = bridge.prefs.lastTarget();
        if (last == null) {
            search();
            return;
        }
        LinearLayout box = ui.column();
        final AlertDialog[] open = new AlertDialog[1];
        box.addView(ui.item(icon(last), "Reprendre " + last.name, how(last), v -> {
            open[0].dismiss();
            bridge.connect(last);
        }), ui.below(12));
        box.addView(ui.item(R.drawable.kl_send, "Chercher une autre radio",
                "Bluetooth et câble USB, 8 secondes", v -> {
                    open[0].dismiss();
                    search();
                }), ui.below(8));
        open[0] = ui.dialog("Connecter une radio", box, null);
    }

    private static int icon(Target t) {
        switch (t.kind) {
            case USB:
            case DMR:
                return R.drawable.kl_cable;
            case TCP:
                return R.drawable.kl_network;
            case MOTO:
                return "usb".equals(t.address) ? R.drawable.kl_cable : R.drawable.kl_bluetooth;
            default:
                return R.drawable.kl_bluetooth;
        }
    }

    /** Comment on la joint, et avec quoi elle peut parler. */
    private static String how(Target t) {
        switch (t.kind) {
            case BLE:
                return "Bluetooth";
            case SPP:
                return "Bluetooth classique, déjà appairée";
            case USB:
                return "Câble. Parle à la 878 et aux radios KISS";
            case DMR:
                return "Câble. Parle aux autres DM-32 en DMR";
            case MOTO:
                return "usb".equals(t.address) ? "Câble USB" : "Bluetooth, avec Accès Internet activé";
            default:
                return "Réseau";
        }
    }

    private void search() {
        searching = true;
        update();
        log("Recherche des radios (8 s)…");
        try {
            Finder.search(atak, (targets, problem) -> {
                searching = false;
                update();
                if (problem != null) {
                    log("⚠ " + problem);
                }
                pick(targets);
            });
        } catch (RuntimeException e) {
            searching = false;
            update();
            Log.e(TAG, "recherche", e);
            log("⚠ Recherche impossible : " + e.getMessage());
        }
    }

    private void pick(List<Target> found) {
        List<Target> targets = new ArrayList<>(found);
        targets.add(new Target(Target.Kind.MOTO, "bt", "Motorola MOTOTRBO"));
        targets.add(new Target(Target.Kind.MOTO, "usb", "Motorola MOTOTRBO"));
        LinearLayout box = ui.column();
        final AlertDialog[] open = new AlertDialog[1];
        if (found.isEmpty()) {
            box.addView(ui.text("Allume la radio et son Bluetooth, ou branche le câble avec "
                    + "l'adaptateur OTG, puis recommence.", 15, Ui.MUTED), ui.below(8));
        }
        for (final Target t : targets) {
            box.addView(ui.item(icon(t), t.name, how(t), v -> {
                open[0].dismiss();
                bridge.connect(t);
            }), ui.below(8));
        }
        box.addView(ui.item(R.drawable.kl_network, "TNC réseau", "Par son adresse IP", v -> {
            open[0].dismiss();
            network();
        }), ui.below(8));
        open[0] = ui.dialog(found.isEmpty() ? "Aucune radio trouvée" : "Choisis ta radio", box,
                null);
    }

    private void network() {
        LinearLayout box = ui.column();
        final EditText field = ui.edit("", InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_URI);
        ui.field(box, "Adresse IP et port", field, "Exemple : 192.168.1.20:8001");
        final AlertDialog dialog = ui.dialog("TNC réseau", box, "Connecter");
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String a = field.getText().toString().trim();
            if (a.isEmpty()) {
                field.setError("Donne une adresse");
                return;
            }
            if (a.indexOf(':') < 0) {
                a += ":8001";
            }
            bridge.connect(new Target(Target.Kind.TCP, a, a));
            dialog.dismiss();
        });
    }

    // --- reglages ---

    private void settings() {
        final Prefs p = bridge.prefs;
        LinearLayout box = ui.column();
        final EditText call = ui.edit(p.callsign(), InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        call.setFilters(new InputFilter[] {
                new InputFilter.LengthFilter(6)
        });
        ui.field(box, "Indicatif", call, "Ton indicatif radioamateur, ou un identifiant en réseau "
                + "privé");

        Integer[] ssids = new Integer[16];
        for (int i = 0; i < 16; i++) {
            ssids[i] = i;
        }
        final Spinner ssid = ui.spinner(ssids, p.ssid());
        ui.field(box, "Numéro de station (SSID)", ssid, "Différent sur chaque téléphone");

        final EditText interval = ui.edit(String.valueOf(p.intervalSeconds()),
                InputType.TYPE_CLASS_NUMBER);
        ui.field(box, "Secondes entre deux positions", interval, null);

        box.addView(ui.section("AnyTone 878"));
        final EditText anytone = ui.edit(p.anytoneCode(), InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        ui.field(box, "Code de la radio", anytone, "Les 8 caractères donnés par le flasheur. Sert à "
                + "régler la radio et à savoir si elle a émis");

        box.addView(ui.section("Motorola"));
        final EditText peers = ui.edit(p.peersText(), InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        ui.field(box, "Radios à joindre, par identifiant DMR", peers, "1001 : téléphone en "
                + "Bluetooth\n1002/usb : téléphone en USB\n1003/gps : radio seule, suivie par GPS");

        box.addView(ui.section("Câble"));
        int at = 4;
        for (int i = 0; i < BAUDS.length; i++) {
            if (BAUDS[i] == p.baud()) {
                at = i;
            }
        }
        final Spinner baud = ui.spinner(BAUDS, at);
        ui.field(box, "Vitesse", baud, "115200 pour la DM-32");
        final boolean[] limit = {
                p.limitSerial()
        };
        box.addView(ui.toggle("Débit prudent", "À garder pour la DM-32 en FM", limit[0],
                on -> limit[0] = on), ui.below(12));

        final AlertDialog dialog = ui.dialog("Réglages", box, "Enregistrer");
        // Branche ici pour garder la fenetre ouverte si l'indicatif est faux
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String c = call.getText().toString().trim().toUpperCase(Locale.US);
            if (!c.matches("[A-Z0-9]{2,6}")) {
                call.setError("2 à 6 lettres ou chiffres, sans SSID. Exemple : F4ABC");
                return;
            }
            String peerList = peers.getText().toString().trim();
            try {
                Peers.parse(peerList);
            } catch (IllegalArgumentException e) {
                peers.setError("Je ne comprends pas « " + e.getMessage() + " »");
                return;
            }
            int seconds;
            try {
                seconds = Integer.parseInt(interval.getText().toString().trim());
            } catch (NumberFormatException e) {
                seconds = 0;
            }
            if (seconds < Prefs.MIN_INTERVAL_S || seconds > 86400) {
                interval.setError("Entre " + Prefs.MIN_INTERVAL_S + " et 86400");
                return;
            }
            p.setPeers(peerList);
            p.setAnytoneCode(anytone.getText().toString().trim());
            p.setIdentity(c, ssid.getSelectedItemPosition());
            p.setLink(seconds, BAUDS[baud.getSelectedItemPosition()], limit[0]);
            bridge.applySettings();
            log("Réglages enregistrés. Vitesse série, liste Motorola et code AnyTone : à la prochaine connexion.");
            if (!Ax25.isValidCallsign(c)) {
                log("« " + c + " » n'est pas un indicatif amateur : réseau privé seulement.");
            }
            update();
            dialog.dismiss();
        });
    }

    private void radioSetup() {
        if (bridge.state != RadioLink.State.ON) {
            log("⚠ Connecte d'abord une radio.");
            return;
        }
        if (!bridge.canSetUpRadio()) {
            bridge.explainRadio();
            return;
        }
        final boolean anytone = bridge.isAnytone();
        final Prefs p = bridge.prefs;
        final boolean dmr = bridge.isDmr();
        LinearLayout box = ui.column();
        box.addView(ui.text("Mets les mêmes valeurs sur toutes les radios. " + (anytone
                ? "Le plugin crée un canal « ATAK » dans la zone affichée sur la 878. « TNC Mode » "
                        + "doit être coupé pendant le réglage."
                : "Tes canaux enregistrés ne sont pas modifiés."), 15, Ui.MUTED), ui.below(8));
        final EditText mhz = ui.edit(p.radioFrequency(), InputType.TYPE_CLASS_PHONE);
        ui.field(box, "Fréquence en MHz", mhz, "Laisse vide pour garder le canal affiché");

        Integer[] codes = new Integer[16];
        for (int i = 0; i < 16; i++) {
            codes[i] = i;
        }
        final Spinner cc = ui.spinner(codes, p.radioColorCode());
        final Spinner slot = ui.spinner(new Integer[] {
                1, 2
        }, p.radioSlot() - 1);
        final EditText group = ui.edit(String.valueOf(p.radioTalkgroup()),
                InputType.TYPE_CLASS_NUMBER);
        if (dmr) {
            ui.field(box, "Code couleur", cc, null);
            ui.field(box, "Slot", slot, null);
            ui.field(box, "Groupe DMR", group, null);
        }
        final AlertDialog dialog = ui.dialog(anytone ? "Régler l'AnyTone 878"
                : dmr ? "Régler la DM-32 en DMR" : "Régler la DM-32 en FM", box, "Régler");
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            long hz;
            try {
                hz = RadioSetup.parseMhz(mhz.getText().toString());
            } catch (IllegalArgumentException e) {
                mhz.setError("Exemple : 433,650");
                return;
            }
            int tg;
            try {
                tg = Integer.parseInt(group.getText().toString().trim());
            } catch (NumberFormatException e) {
                tg = 0;
            }
            if (tg < 1 || tg > 16777215) {
                group.setError("Entre 1 et 16777215");
                return;
            }
            int color = cc.getSelectedItemPosition();
            int ts = slot.getSelectedItemPosition() + 1;
            p.setRadio(mhz.getText().toString().trim(), color, ts, tg);
            bridge.setUpRadio(new RadioSetup(hz, color, ts, tg));
            dialog.dismiss();
        });
    }

    // --- securite ---

    private void security() {
        final Prefs p = bridge.prefs;
        LinearLayout box = ui.column();
        String[][] modes = {
                {
                        "En clair", "Lisible par tous. Compatible BTECH Relay et UV-CORE"
                }, {
                        "Amateur signé", "Lisible par tous, mais les faux messages sont refusés"
                }, {
                        "Privé AES-256", "Chiffré. Interdit sur les bandes amateur"
                }
        };
        final int[] mode = {
                p.mode().ordinal()
        };
        final List<View> choices = new ArrayList<>();
        final LinearLayout keys = ui.column();
        final CheckBox allowed = new CheckBox(atak);
        for (int i = 0; i < modes.length; i++) {
            final int n = i;
            View c = ui.item(R.drawable.kl_lock, modes[i][0], modes[i][1], v -> {
                mode[0] = n;
                show(choices, n, keys, allowed);
            });
            choices.add(c);
            box.addView(c, ui.below(8));
        }

        final EditText network = ui.edit(p.network(), InputType.TYPE_CLASS_TEXT);
        ui.field(keys, "Nom du réseau", network, "Le même sur tous les téléphones");
        final String stored = p.secret();
        final EditText secret = ui.edit("", InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        ui.field(keys, "Clé secrète", secret, stored.isEmpty()
                ? "16 caractères au moins, la même sur tous les téléphones"
                : "Une clé est enregistrée. Laisse vide pour la garder");
        keys.addView(ui.button("Créer une clé au hasard", false,
                v -> secret.setText(Vault.randomSecret())), ui.below(10));
        box.addView(keys);

        allowed.setText("J'ai le droit de chiffrer sur la fréquence utilisée. "
                + "Ce n'est pas une bande amateur.");
        allowed.setTextSize(15);
        allowed.setTextColor(Ui.TEXT);
        allowed.setButtonTintList(android.content.res.ColorStateList.valueOf(Ui.ACCENT));
        allowed.setMinHeight(ui.dp(48));
        allowed.setChecked(p.mode() == Vault.Mode.SEALED);
        box.addView(allowed, ui.below(12));
        show(choices, mode[0], keys, allowed);

        final AlertDialog dialog = ui.dialog("Sécurité", box, "Enregistrer");
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            Vault.Mode m = Vault.Mode.values()[mode[0]];
            String s = secret.getText().toString().trim();
            String key = s.isEmpty() ? stored : s;
            if (m != Vault.Mode.OPEN && key.length() < Vault.MIN_SECRET) {
                secret.setError("16 caractères au moins. Le plus sûr : crée une clé au hasard.");
                return;
            }
            if (m == Vault.Mode.SEALED && !allowed.isChecked()) {
                allowed.setTextColor(Ui.BAD);
                return;
            }
            try {
                p.setSecurity(m, network.getText().toString().trim(), key);
            } catch (GeneralSecurityException | IOException e) {
                Log.e(TAG, "coffre", e);
                secret.setError("Le coffre du téléphone refuse la clé. Mode inchangé.");
                return;
            }
            bridge.loadVault();
            dialog.dismiss();
        });
    }

    /** Marque le mode choisi, et ne montre que ce qui le concerne. */
    private void show(List<View> choices, int chosen, View keys, View allowed) {
        for (int i = 0; i < choices.size(); i++) {
            View c = choices.get(i);
            int left = c.getPaddingLeft();
            int top = c.getPaddingTop();
            c.setBackground(i == chosen ? ui.shape(0xFF1F3A54, Ui.ACCENT, 12)
                    : ui.shape(Ui.RAISED, 0, 12));
            c.setPadding(left, top, left, top);
            c.setSelected(i == chosen);
        }
        keys.setVisibility(chosen == Vault.Mode.OPEN.ordinal() ? View.GONE : View.VISIBLE);
        allowed.setVisibility(chosen == Vault.Mode.SEALED.ordinal() ? View.VISIBLE : View.GONE);
    }

    // --- affichage ---

    @Override
    public void refresh() {
        getMapView().post(this::update);
    }

    @Override
    public void log(final String line) {
        final String stamped = new SimpleDateFormat("HH:mm:ss", Locale.FRANCE)
                .format(new Date()) + "  " + line;
        getMapView().post(() -> {
            lines.addFirst(stamped);
            while (lines.size() > MAX_LINES) {
                lines.removeLast();
            }
            update();
        });
    }

    private void update() {
        if (root == null) {
            return;
        }
        RadioLink.State s = bridge.state;
        String detail = bridge.detail;
        int color;
        if (searching) {
            state("Recherche…", "Bluetooth et câble USB, 8 secondes");
            color = Ui.WARN;
        } else if (s == RadioLink.State.ON) {
            state("Connecté", detail);
            color = Ui.GOOD;
        } else if (s == RadioLink.State.CONNECTING) {
            state("Connexion…", detail);
            color = Ui.WARN;
        } else if (s == RadioLink.State.WAITING) {
            state("Nouvel essai…", detail);
            color = Ui.WARN;
        } else {
            state("Pas de radio", "Allume ta radio, puis connecte-la");
            color = Ui.MUTED;
        }
        dot.setBackground(ui.shape(color, 0, 6));

        String call = bridge.prefs.callsign();
        identity.setText(call.isEmpty() ? "Indicatif ?" : call + "-" + bridge.prefs.ssid());
        identity.setTextColor(call.isEmpty() ? Ui.WARN : Ui.TEXT);
        String safe = bridge.securityLabel();
        security.setText("Sécurité : " + safe);
        sent.setText(String.valueOf(bridge.sent));
        received.setText(String.valueOf(bridge.received));
        stations.setText(String.valueOf(bridge.stationCount()));
        waiting.setText(String.valueOf(bridge.queued));
        refused.setText("Trames refusées : " + bridge.refused);
        refused.setVisibility(bridge.refused == 0 ? View.GONE : View.VISIBLE);

        boolean off = s == RadioLink.State.OFF;
        connect.setEnabled(!searching);
        connect.setText(searching ? "Recherche…" : off ? "Connecter une radio" : "Déconnecter");
        ui.paint(connect, off && !searching);
        // Touches estompees sans radio, mais elles repondent et disent quoi faire
        actions.setAlpha(s == RadioLink.State.ON ? 1f : 0.55f);

        String first = lines.peekFirst();
        last.setVisibility(first == null ? View.GONE : View.VISIBLE);
        if (first != null) {
            String message = first.substring(first.indexOf("  ") + 2);
            last.setText(message);
            last.setTextColor(tone(message, Ui.TEXT));
            last.setBackground(ui.shape(Ui.CARD, tone(message, Ui.LINE), 12));
        }
        SpannableStringBuilder all = new SpannableStringBuilder();
        for (String l : lines) {
            int from = all.length();
            all.append(l);
            int c = tone(l.substring(l.indexOf("  ") + 2), 0);
            if (c != 0) {
                all.setSpan(new ForegroundColorSpan(c), from, all.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            all.append('\n');
        }
        journal.setText(all.length() == 0 ? "Rien pour l'instant." : all);
    }

    private void state(String title, String detail) {
        status.setText(title);
        radio.setText(detail);
    }

    /** Vert pour un succes, orange pour un avertissement. Le texte porte deja le signe. */
    private static int tone(String line, int usual) {
        return line.startsWith("✓") ? Ui.GOOD : line.startsWith("⚠") ? Ui.WARN : usual;
    }

    @Override
    public void onDropDownSelectionRemoved() {
    }

    @Override
    public void onDropDownClose() {
    }

    @Override
    public void onDropDownSizeChanged(double width, double height) {
    }

    @Override
    public void onDropDownVisible(boolean visible) {
    }
}
