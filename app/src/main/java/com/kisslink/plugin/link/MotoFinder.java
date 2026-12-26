package com.kisslink.plugin.link;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.Context;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.os.ParcelUuid;

import java.util.Locale;

/** Reconnait une Motorola MOTOTRBO, ou dit ce qui manque pour la joindre. */
@SuppressLint("MissingPermission")
final class MotoFinder {
    /** Service Bluetooth « point d'acces reseau » (PAN, NAP). */
    private static final String NAP = "00001116-0000-1000-8000-00805f9b34fb";
    /** Motorola Solutions, radios. */
    private static final int VENDOR = 0x0CAD;

    private MotoFinder() {
    }

    /** L'appareil appaire annonce-t-il un reseau ? */
    static boolean offersNetwork(BluetoothDevice d) {
        ParcelUuid[] services = d.getUuids();
        if (services != null) {
            for (ParcelUuid u : services) {
                if (NAP.equalsIgnoreCase(u.toString())) {
                    return true;
                }
            }
        }
        return false;
    }

    static boolean looksLikeMotorola(BluetoothDevice d) {
        String n = d.getName() == null ? "" : d.getName().toUpperCase(Locale.US);
        return n.contains("MOTOTRBO") || n.contains("MOTOROLA") || n.contains("XPR")
                || n.matches(".*\\bD[PM]\\s?[0-9]{4}.*");
    }

    static String whyNoBluetooth() {
        BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        if (a == null || !a.isEnabled()) {
            return "le Bluetooth du téléphone est coupé";
        }
        StringBuilder network = new StringBuilder();
        StringBuilder mute = new StringBuilder();
        for (BluetoothDevice d : a.getBondedDevices()) {
            if (offersNetwork(d)) {
                network.append(network.length() == 0 ? "" : ", ").append(d.getName());
            } else if (looksLikeMotorola(d)) {
                mute.append(mute.length() == 0 ? "" : ", ").append(d.getName());
            }
        }
        if (mute.length() > 0) {
            return "« " + mute + " » est appairée mais n'annonce pas de réseau. Dans le CPS, "
                    + "autorise les données Bluetooth, puis supprime l'appairage et refais-le";
        }
        if (network.length() > 0) {
            return "« " + network + " » annonce un réseau mais il n'est pas ouvert. Réglages "
                    + "Bluetooth du téléphone, roue dentée de la radio, active « Accès Internet »";
        }
        return "aucune radio Motorola appairée. Appaire-la dans les réglages Bluetooth du téléphone";
    }

    static String whyNoUsb(Context context) {
        UsbManager usb = (UsbManager) context.getSystemService(Context.USB_SERVICE);
        if (usb == null || usb.getDeviceList().isEmpty()) {
            return "aucun appareil USB vu par le téléphone. Vérifie l'adaptateur OTG et le câble";
        }
        StringBuilder seen = new StringBuilder();
        for (UsbDevice d : usb.getDeviceList().values()) {
            if (d.getVendorId() == VENDOR) {
                return "la Motorola est vue en USB, mais le téléphone n'a pas créé de réseau. "
                        + "Allume la radio, rebranche-la, ou passe par le Bluetooth";
            }
            seen.append(String.format(Locale.US, " %04x:%04x", d.getVendorId(),
                    d.getProductId()));
        }
        return "pas de Motorola en USB, seulement" + seen;
    }
}
