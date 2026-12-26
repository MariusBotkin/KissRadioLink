import com.kisslink.plugin.proto.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Test du noyau, sans Android : javac puis java ProtoTest. */
public class ProtoTest {
    static int n;
    static void ok(boolean c, String what) { n++; if (!c) throw new AssertionError(what); }
    static void near(double a, double b, String w) { ok(Math.abs(a - b) < 0.0005, w + " " + a + " / " + b); }

    public static void main(String[] a) throws Exception {
        Random r = new Random(1);
        // KISS : aller-retour, decoupe au hasard, avec du bruit devant
        for (int t = 0; t < 2000; t++) {
            byte[] body = new byte[1 + r.nextInt(330)];
            r.nextBytes(body);
            if (t % 3 == 0) Arrays.fill(body, (byte) (t % 2 == 0 ? 0xC0 : 0xDB));
            List<byte[]> got = new ArrayList<>();
            Kiss.Decoder d = new Kiss.Decoder((c, b) -> { if (c == 0) got.add(b); });
            byte[] f = Kiss.frame(0, body);
            d.feed(new byte[] {1, 2, 3}, 3);
            for (int i = 0; i < f.length;) {
                int k = Math.min(f.length - i, 1 + r.nextInt(64));
                d.feed(Arrays.copyOfRange(f, i, i + k), k);
                i += k;
            }
            ok(got.size() == 1 && Arrays.equals(got.get(0), body), "kiss " + t);
        }
        // AX.25
        Ax25 x = Ax25.decode(Ax25.encode("F4ABC", 7, new byte[] {4, 0, 1, 9}));
        ok(x.station().equals("F4ABC-7") && x.dest.equals("OPENRL") && x.info.length == 4, "ax25");
        for (int t = 0; t < 20000; t++) { byte[] j = new byte[r.nextInt(120)]; r.nextBytes(j); Ax25.decode(j); Packet p = Packet.decode(j); if (p != null) { Packet.readChat(p.payload); Packet.readPosition(p.payload);} }
        ok(Ax25.isValidCallsign("F4ABC") && Ax25.isValidCallsign("TM5X") && !Ax25.isValidCallsign("OPENRL")
                && !Ax25.isValidCallsign("") && !Ax25.isValidCallsign("N0CALL") && !Ax25.isValidCallsign("F4ABC-7"), "indicatifs");
        // Position
        Packet.Position p = new Packet.Position();
        p.lat = 43.8367; p.lon = -4.3601; p.alt = Double.NaN; p.speed = Double.NaN; p.course = 271.5; p.battery = 83; p.name = "Équipe Alpha"; p.team = "Dark Green";
        Packet.Position q = Packet.readPosition(Packet.decode(Packet.position("F4ABC", p).encode()).payload);
        near(q.lat, p.lat, "lat"); near(q.lon, p.lon, "lon"); near(q.course, 271.5, "cap");
        ok(q.name.equals(p.name) && q.team.equals(p.team) && q.battery == 83 && q.alt == 0, "position");
        // Chat : accents et emoji intacts
        String msg = "é😀à".repeat(120);
        StringBuilder sb = new StringBuilder();
        for (String s : Packet.splitText(msg, 160)) {
            ok(s.getBytes(StandardCharsets.UTF_8).length <= 160, "taille chat");
            Packet.Chat c = Packet.readChat(Packet.decode(Packet.chat("F4ABC", 5, s).encode()).payload);
            ok(c.isPublic() && c.id == 5, "salon"); sb.append(c.text);
        }
        ok(sb.toString().equals(msg), "chat");
        // Fragments : desordre, doublons, deux stations en meme temps
        for (int t = 0; t < 500; t++) {
            byte[] d = new byte[1 + r.nextInt(1900)]; r.nextBytes(d);
            List<Packet> fr = new Fragments.Sender().split(d, 0);
            ok(!fr.isEmpty(), "split");
            if (fr.size() == 1) { ok(Arrays.equals(fr.get(0).payload, d), "seul"); continue; }
            List<Packet> mix = new ArrayList<>(fr); Collections.shuffle(mix, r);
            Fragments.Reassembler re = new Fragments.Reassembler(); byte[] A = null, B = null;
            for (int i = 0; i < fr.size(); i++) { byte[] u = re.add("A", mix.get(i).payload, 1000); if (u != null) A = u; u = re.add("B", fr.get(i).payload, 1000); if (u != null) B = u; }
            ok(Arrays.equals(A, d) && Arrays.equals(B, d), "recolle");
        }
        ok(new Fragments.Sender().split(new byte[5000], 0).isEmpty(), "trop gros");
        // Reparation : on perd des morceaux au hasard, seuls les manquants repartent
        int repaired = 0;
        for (int t = 0; t < 500; t++) {
            byte[] d = new byte[400 + r.nextInt(1500)]; r.nextBytes(d);
            Fragments.Sender se = new Fragments.Sender(); Fragments.Reassembler re = new Fragments.Reassembler();
            long now = 1000; byte[] got = null; int lost = 0;
            List<Packet> fr = se.split(d, now);
            int keep = r.nextInt(fr.size());
            for (int i = 0; i < fr.size(); i++) { now += 2500; if (i != keep && r.nextInt(3) == 0) { lost++; continue; } byte[] u = re.add("F4ABC-1", fr.get(i).payload, now); if (u != null) got = u; }
            ok(re.repairs(now + 2000).isEmpty(), "trop tot");
            now += 60_000;
            List<Packet> ask = re.repairs(now);
            ok(ask.size() == (lost > 0 ? 1 : 0), "une demande");
            for (Packet q0 : ask) {
                ok(se.onRepair("F4ABC-2", q0.payload, now).isEmpty(), "pas pour moi");
                List<Packet> re2 = se.onRepair("F4ABC-1", q0.payload, now);
                ok(re2.size() == lost, "juste les manquants");
                ok(se.onRepair("F4ABC-1", q0.payload, now + 100).isEmpty(), "pas deux fois");
                for (Packet k : re2) { byte[] u = re.add("F4ABC-1", k.payload, now); if (u != null) got = u; }
                repaired++;
                ok(re.add("F4ABC-1", fr.get(0).payload, now) == null && re.repairs(now + 90_000).isEmpty(), "termine");
            }
            ok(Arrays.equals(got, d), "repare");
        }
        ok(repaired > 300, "reparations testees");
        // Coffre
        byte[] k1 = Vault.derive("Hexagone", "une phrase assez longue"), k2 = Vault.derive("hexagone ", " une phrase assez longue"), k3 = Vault.derive("Autre", "une phrase assez longue");
        ok(Arrays.equals(k1, k2) && !Arrays.equals(k1, k3), "derivation");
        ok(Vault.randomSecret().matches("([A-Z2-9]{5}-){5}[A-Z2-9]") && !Vault.randomSecret().equals(Vault.randomSecret()), "cle au hasard");
        long T = 1_798_200_000_000L;
        for (Vault.Mode m : new Vault.Mode[] {Vault.Mode.SIGNED, Vault.Mode.SEALED}) {
            Vault tx = new Vault(m, k1), rx = new Vault(m, k1), bad = new Vault(m, k3), open = new Vault(Vault.Mode.OPEN, null);
            ok(tx.checkCode().equals(rx.checkCode()) && !tx.checkCode().equals(bad.checkCode()), "code de controle");
            Packet secret = Packet.chat("F4ABC", 1, "rendez-vous au pont");
            Set<String> wires = new HashSet<>();
            for (int i = 0; i < 300; i++) {
                Packet w = Packet.decode(tx.wrap("F4ABC-1", secret, T).encode());
                ok(w.encode().length == secret.encode().length + Vault.OVERHEAD, "taille");
                ok(wires.add(Arrays.toString(w.payload)), "jamais deux fois la meme trame");
                boolean visible = new String(w.payload, StandardCharsets.ISO_8859_1).contains("pont");
                ok(visible == (m == Vault.Mode.SIGNED), "lisibilite");
                Packet forged = new Packet(w.type, w.payload.clone());
                forged.payload[r.nextInt(forged.payload.length)] ^= 1 << r.nextInt(8);
                ok(rx.open("F4ABC-1", forged, T).packet == null, "falsifiee");
                ok(rx.open("F4XYZ-1", w, T).packet == null, "autre station");
                ok(bad.open("F4ABC-1", w, T).packet == null, "mauvaise cle");
                Vault.Opened o = rx.open("F4ABC-1", w, T + 5000);
                ok(o.trusted && Arrays.equals(o.packet.payload, secret.payload), "lecture");
                ok(rx.open("F4ABC-1", w, T + 6000).packet == null, "rejouee");
                ok(new Vault(m, k1).open("F4ABC-1", w, T + Vault.FRESH_MS + 1000).packet == null, "ancienne");
                Vault.Opened pub = open.open("F4ABC-1", w, T);
                ok((pub.packet != null) == (m == Vault.Mode.SIGNED) && !pub.trusted, "vu sans cle");
            }
            Vault.Opened clear = rx.open("F4ABC-1", secret, T);
            ok(m == Vault.Mode.SEALED ? clear.packet == null : clear.packet != null && !clear.trusted, "trame en clair");
            for (int t = 0; t < 5000; t++) { byte[] j = new byte[r.nextInt(80)]; r.nextBytes(j); ok(rx.open("A", new Packet(r.nextBoolean() ? 0x20 : 0x21, j), T).packet == null, "bruit"); }
            int max = 0;
            for (Packet q0 : new Fragments.Sender().split(new byte[1900], 0)) max = Math.max(max, Ax25.encode("F4ABC", 1, tx.wrap("F4ABC-1", q0, T).encode()).length);
            ok(max <= 220, "trame " + max);
        }
        ok(new Vault(Vault.Mode.SIGNED, k1).open("F4ABC-1", new Vault(Vault.Mode.SEALED, k1).wrap("F4ABC-1", Packet.ping("F4ABC"), T), T).packet == null, "modes separes");
        // Messages prives
        Packet.Direct dm = Packet.readDirect(Packet.decode(Packet.direct(-7, "F4ABC-12", "ça va ?").encode()).payload);
        ok(dm.id == -7 && dm.target.equals("F4ABC-12") && dm.text.equals("ça va ?"), "prive");
        ok(Packet.readDirect(Packet.directAck(9, "F4ABC").payload).target.equals("F4ABC"), "accuse");
        for (int t = 0; t < 20000; t++) { byte[] j = new byte[r.nextInt(60)]; r.nextBytes(j); Packet.readDirect(j); Lrrp.parse(j, j.length); new Fragments.Sender().onRepair("A", j, 0); }
        // Point de carte en une trame
        Point pt = new Point(); pt.uid = "3f2504e0-4f89-41d3-9a0c-0305e82c3301"; pt.type = "a-h-G"; pt.how = "h-g-i-g-o"; pt.name = "Équipe 1"; pt.remarks = "vu à 14h"; pt.icon = "COT_MAPPING_2525B/a-h/a-h-G"; pt.lat = -43.8371234; pt.lon = 4.3601234; pt.alt = 80; pt.hasColor = true; pt.color = 0xFFFF0000; pt.staleMinutes = 1440;
        Packet pk = Packet.decode(pt.encode().encode()); Point pr = Point.decode(pk.payload);
        ok(pk.type == Packet.POINT && new Fragments.Sender().split(pk.payload, 0).size() == 1, "une trame");
        ok(pr.uid.equals(pt.uid) && pr.type.equals("a-h-G") && pr.name.equals("Équipe 1") && pr.remarks.equals("vu à 14h") && pr.icon.equals(pt.icon) && pr.color == pt.color && pr.alt == 80 && pr.staleMinutes == 1440 && Math.abs(pr.lat - pt.lat) < 1e-6 && Math.abs(pr.lon - pt.lon) < 1e-6, "point");
        pt.uid = "ANDROID-abc.9"; pt.alt = Double.NaN; pt.hasColor = false; pr = Point.decode(pt.encode().payload); ok(pr.uid.equals("ANDROID-abc.9") && Double.isNaN(pr.alt) && !pr.hasColor, "point 2");
        pt.remarks = String.join("", Collections.nCopies(200, "x")); ok(pt.encode() == null, "point trop long");
        for (int t = 0; t < 20000; t++) { byte[] j = new byte[r.nextInt(90)]; r.nextBytes(j); Point.decode(j); }
        // Motorola
        List<Peers.Peer> pe = Peers.parse(" 30491/gps, 1001 1002/usb;");
        ok(pe.size() == 3 && pe.get(0).address().equals("12.0.119.27") && pe.get(1).address().equals("14.0.3.233") && pe.get(2).address().equals("13.0.3.234"), "adresses");
        for (String no : new String[] {"abc", "12/x", "0", "99999999"}) { try { Peers.parse(no); ok(false, no); } catch (IllegalArgumentException e) { n++; } }
        // APRS : exemples du document APRS101
        double[] w = Aprs.position("APRS", "!4903.50N/07201.75W-Test"); near(w[0], 49.0583, "txt"); near(w[1], -72.0292, "txt");
        w = Aprs.position("APRS", "@092345z4903.50N/07201.75W>"); near(w[0], 49.0583, "heure");
        w = Aprs.position("APRS", "=/5L!!<*e7>7P["); near(w[0], 49.5, "comp"); near(w[1], -72.75, "comp");
        w = Aprs.position("S32U6T", "`(_f\"Oj/"+"x"); near(w[0], 33.4273, "mic-e"); near(w[1], -12.129, "mic-e");
        ok(Aprs.position("APRS", ">statut ici") == null, "statut");
        // Cadence
        Pacer c = new Pacer(); c.setSlow(true); long now = 1_000_000; int s = 0;
        for (long end = now + 60_000; now < end;) { long d = c.delay(now); if (d == 0) { c.sent(Pacer.airtimeMs(200), now); s++; } else now += d; }
        ok(s >= 7 && s <= 9, "cadence prudente " + s);
        c = new Pacer(); now = 1_000_000; s = 0;
        for (long end = now + 60_000; now < end;) { long d = c.delay(now); if (d == 0) { c.sent(Pacer.airtimeMs(200), now); s++; } else now += d; }
        ok(s >= 20 && s <= 28, "cadence normale " + s);
        System.out.println("OK, " + n + " verifications");
    }
}
