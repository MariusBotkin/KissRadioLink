package com.kisslink.plugin.proto;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Lecture des positions APRS ordinaires : texte, compressee et Mic-E. */
public final class Aprs {
    private static final Pattern PLAIN = Pattern.compile(
            "^(\\d{2})([\\d ]{2}\\.[\\d ]{2})([NSns])(.)(\\d{3})([\\d ]{2}\\.[\\d ]{2})([EWew])(.)");

    private Aprs() {
    }

    /** {latitude, longitude} ou null. */
    public static double[] position(String dest, String info) {
        if (info.length() < 9) {
            return null;
        }
        double[] r;
        switch (info.charAt(0)) {
            case '!':
            case '=':
                r = body(info.substring(1));
                break;
            case '/':
            case '@':
                r = body(info.substring(8));
                break;
            case '`':
            case '\'':
                r = micE(dest, info);
                break;
            default:
                return null;
        }
        if (r == null || Math.abs(r[0]) > 90 || Math.abs(r[1]) > 180) {
            return null;
        }
        return r;
    }

    private static double[] body(String s) {
        Matcher m = PLAIN.matcher(s);
        if (m.find()) {
            double lat = Integer.parseInt(m.group(1))
                    + Double.parseDouble(m.group(2).replace(' ', '0')) / 60;
            double lon = Integer.parseInt(m.group(5))
                    + Double.parseDouble(m.group(6).replace(' ', '0')) / 60;
            return new double[] {
                    "Ss".contains(m.group(3)) ? -lat : lat,
                    "Ww".contains(m.group(7)) ? -lon : lon
            };
        }
        // Compressee : table, 4 car. latitude, 4 car. longitude en base 91
        if (s.length() < 10 || Character.isDigit(s.charAt(0))) {
            return null;
        }
        double lat = base91(s, 1);
        double lon = base91(s, 5);
        if (lat < 0 || lon < 0) {
            return null;
        }
        return new double[] {
                90 - lat / 380926.0, -180 + lon / 190463.0
        };
    }

    private static double base91(String s, int off) {
        double v = 0;
        for (int i = off; i < off + 4; i++) {
            int c = s.charAt(i) - 33;
            if (c < 0 || c > 90) {
                return -1;
            }
            v = v * 91 + c;
        }
        return v;
    }

    private static double[] micE(String d, String info) {
        if (d.length() != 6) {
            return null;
        }
        int[] n = new int[6];
        for (int i = 0; i < 6; i++) {
            char c = d.charAt(i);
            if (c >= '0' && c <= '9') {
                n[i] = c - '0';
            } else if (c >= 'A' && c <= 'J') {
                n[i] = c - 'A';
            } else if (c >= 'P' && c <= 'Y') {
                n[i] = c - 'P';
            } else if (c == 'K' || c == 'L' || c == 'Z') {
                n[i] = 0;
            } else {
                return null;
            }
        }
        double lat = n[0] * 10 + n[1]
                + (n[2] * 10 + n[3] + (n[4] * 10 + n[5]) / 100.0) / 60;
        if (d.charAt(3) < 'P') {
            lat = -lat;
        }
        int deg = info.charAt(1) - 28 + (d.charAt(4) >= 'P' ? 100 : 0);
        if (deg >= 180 && deg <= 189) {
            deg -= 80;
        } else if (deg >= 190 && deg <= 199) {
            deg -= 190;
        }
        int min = info.charAt(2) - 28;
        if (min >= 60) {
            min -= 60;
        }
        int hun = info.charAt(3) - 28;
        if (deg < 0 || min < 0 || hun < 0 || hun > 99) {
            return null;
        }
        double lon = deg + (min + hun / 100.0) / 60;
        return new double[] {
                lat, d.charAt(5) >= 'P' ? -lon : lon
        };
    }
}
