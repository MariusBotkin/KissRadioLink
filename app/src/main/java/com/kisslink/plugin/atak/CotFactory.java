package com.kisslink.plugin.atak;

import com.atakmap.coremap.cot.event.CotDetail;
import com.atakmap.coremap.cot.event.CotEvent;
import com.atakmap.coremap.cot.event.CotPoint;
import com.atakmap.coremap.maps.time.CoordinatedTime;
import com.kisslink.plugin.proto.Packet;
import com.kisslink.plugin.proto.Point;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/** Fabrique les evenements CoT que comprend ATAK. */
final class CotFactory {
    static final String UID_PREFIX = "KISS-";
    static final String ALL_CHAT = "All Chat Rooms";
    private static final int MAX_XML = 64 * 1024;

    private CotFactory() {
    }

    static String uid(String station) {
        return UID_PREFIX + station;
    }

    private static CotEvent event(String uid, String type, String how, CotPoint point,
            int staleMinutes) {
        CotEvent e = new CotEvent();
        CoordinatedTime now = new CoordinatedTime();
        e.setUID(uid);
        e.setType(type);
        e.setHow(how);
        e.setVersion("2.0");
        e.setTime(now);
        e.setStart(now);
        e.setStale(now.addMinutes(staleMinutes));
        e.setPoint(point);
        e.setDetail(new CotDetail("detail"));
        return e;
    }

    private static CotDetail child(CotDetail parent, String name, String... attributes) {
        CotDetail d = new CotDetail(name);
        for (int i = 0; i < attributes.length; i += 2) {
            d.setAttribute(attributes[i], attributes[i + 1]);
        }
        parent.addChild(d);
        return d;
    }

    /** Radio Motorola suivie par son GPS, sans telephone derriere. */
    static CotEvent radio(int radioId, double lat, double lon, double alt) {
        Packet.Position p = new Packet.Position();
        p.lat = lat;
        p.lon = lon;
        p.alt = Double.isNaN(alt) ? CotPoint.UNKNOWN : alt;
        p.name = "Radio " + radioId;
        return position("DMR" + radioId, p);
    }

    static CotEvent position(String station, Packet.Position p) {
        CotEvent e = event(uid(station), "a-f-G-U-C", "m-g",
                new CotPoint(p.lat, p.lon, p.alt, CotPoint.UNKNOWN, CotPoint.UNKNOWN), 10);
        CotDetail d = e.getDetail();
        child(d, "contact", "callsign", p.name);
        child(d, "__group", "name", p.team == null || p.team.isEmpty() ? "Cyan" : p.team,
                "role", "Team Member");
        child(d, "track", "speed", String.format(Locale.US, "%.1f", p.speed),
                "course", String.format(Locale.US, "%.1f", p.course));
        if (p.battery >= 0) {
            child(d, "status", "battery", String.valueOf(p.battery));
        }
        child(d, "remarks").setInnerText("Radio " + station);
        return e;
    }

    /** Ce qu'une trame courte sait transporter ; au-dela, on envoie le CoT entier. */
    private static final Set<String> SIMPLE = new HashSet<>(Arrays.asList("contact", "status",
            "archive", "link", "precisionlocation", "remarks", "color", "usericon", "height",
            "height_unit", "__group", "track", "_flow-tags_", "ce_human_input", "extrudeMode",
            "labels_on", "uid", "takv", "creator", "tog", "strokeColor"));

    /** null si l'objet est trop riche ou trop long pour une seule trame. */
    static Packet compact(CotEvent e) {
        String type = e.getType();
        CotDetail d = e.getDetail();
        if (!(type.startsWith("a-") || type.startsWith("b-m-p-s-") || type.startsWith("b-m-p-w"))
                || d == null || e.getCotPoint() == null) {
            return null;
        }
        Point p = new Point();
        for (CotDetail c : d.getChildren()) {
            if (c == null) {
                continue;
            }
            String n = c.getElementName();
            if (!SIMPLE.contains(n)) {
                return null;
            }
            if ("contact".equals(n)) {
                p.name = or(c.getAttribute("callsign"));
            } else if ("remarks".equals(n)) {
                p.remarks = or(c.getInnerText()).trim();
            } else if ("usericon".equals(n)) {
                p.icon = or(c.getAttribute("iconsetpath"));
            } else if ("color".equals(n)) {
                String v = c.getAttribute("argb");
                try {
                    p.color = Integer.parseInt(v == null ? or(c.getAttribute("value")) : v);
                    p.hasColor = true;
                } catch (NumberFormatException ignored) {
                    // couleur par defaut du type
                }
            }
        }
        CotPoint at = e.getCotPoint();
        p.uid = e.getUID();
        p.type = type;
        p.how = or(e.getHow());
        p.lat = at.getLat();
        p.lon = at.getLon();
        p.alt = at.getHae() == CotPoint.UNKNOWN ? Double.NaN : at.getHae();
        // Un point recu par radio reste au moins un jour : on ne le reverra peut-etre pas
        p.staleMinutes = 24 * 60;
        return p.encode();
    }

    static CotEvent point(Point p, String station) {
        CotEvent e = event(p.uid, p.type, p.how.isEmpty() ? "h-g-i-g-o" : p.how,
                new CotPoint(p.lat, p.lon, Double.isNaN(p.alt) ? CotPoint.UNKNOWN : p.alt,
                        CotPoint.UNKNOWN, CotPoint.UNKNOWN), p.staleMinutes);
        CotDetail d = e.getDetail();
        child(d, "contact", "callsign", p.name.isEmpty() ? "Point " + station : p.name);
        child(d, "remarks").setInnerText(p.remarks);
        child(d, "archive");
        if (p.hasColor) {
            child(d, "color", "argb", String.valueOf(p.color));
        }
        if (!p.icon.isEmpty()) {
            child(d, "usericon", "iconsetpath", p.icon);
        }
        return e;
    }

    private static String or(String s) {
        return s == null ? "" : s;
    }

    /** Station APRS ordinaire : inconnue, pas une unite amie. */
    static CotEvent aprs(String station, double lat, double lon) {
        CotEvent e = event("APRS-" + station, "a-u-G", "m-g",
                new CotPoint(lat, lon, CotPoint.UNKNOWN, CotPoint.UNKNOWN,
                        CotPoint.UNKNOWN), 30);
        child(e.getDetail(), "contact", "callsign", station);
        child(e.getDetail(), "remarks").setInnerText("Station APRS entendue par radio");
        return e;
    }

    /** room : ALL_CHAT, ou l'UID de ce telephone pour un message prive. */
    static CotEvent chat(String station, String name, String text, String room,
            String roomName) {
        String sender = uid(station);
        String id = UUID.randomUUID().toString();
        CotEvent e = event("GeoChat." + sender + "." + room + "." + id, "b-t-f",
                "h-g-i-g-o", new CotPoint(0, 0, CotPoint.UNKNOWN, CotPoint.UNKNOWN,
                        CotPoint.UNKNOWN), 24 * 60);
        CotDetail d = e.getDetail();
        CotDetail chat = child(d, "__chat", "parent", "RootContactGroup", "groupOwner", "false",
                "messageId", id, "chatroom", roomName, "id", room, "senderCallsign", name);
        child(chat, "chatgrp", "uid0", sender, "uid1", room, "id", room);
        child(d, "link", "uid", sender, "type", "a-f-G-U-C", "relation", "p-p");
        child(d, "remarks", "source", "BAO.F.ATAK." + sender, "to", room,
                "time", e.getTime().toString()).setInnerText(text);
        return e;
    }

    static byte[] compress(CotEvent e) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(out)) {
            gz.write(e.toString().getBytes(StandardCharsets.UTF_8));
        }
        return out.toByteArray();
    }

    static CotEvent decompress(byte[] data) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPInputStream gz = new GZIPInputStream(new ByteArrayInputStream(data))) {
            byte[] buf = new byte[1024];
            int n;
            while ((n = gz.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > MAX_XML) {
                    throw new IOException("CoT trop gros");
                }
            }
        }
        return CotEvent.parse(new String(out.toByteArray(), StandardCharsets.UTF_8));
    }

    /** Alerte d'urgence ATAK (911, troupe au contact...) et son annulation. */
    static boolean isAlert(String type) {
        return type != null && type.startsWith("b-a-o-");
    }

    /**
     * Seuls ces types passent dans les deux sens : unites et reperes, points, evacuation
     * sanitaire, dessins. Une radio inconnue ne doit pas pouvoir envoyer autre chose a ATAK.
     */
    static boolean isMapItem(String type) {
        return type != null && (type.startsWith("a-") || type.startsWith("b-m-p")
                || type.startsWith("b-r-f-h") || type.startsWith("u-d-"));
    }
}
