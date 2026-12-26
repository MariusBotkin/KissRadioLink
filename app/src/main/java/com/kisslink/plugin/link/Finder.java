package com.kisslink.plugin.link;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Cherche les radios : cables USB, appareils appaires, puis Bluetooth LE pendant 8 s. */
@SuppressLint("MissingPermission")
public final class Finder {
    public interface Callback {
        void onFound(List<Target> targets, String problem);
    }

    private Finder() {
    }

    /** Sur le fil principal. onFound est appele une seule fois. */
    public static void search(final Context context, final Callback callback) {
        final List<Target> radios = new ArrayList<>(UsbTransport.list(context));
        final List<Target> others = new ArrayList<>();
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null || !adapter.isEnabled()) {
            callback.onFound(radios, "Bluetooth coupé : seul l'USB est affiché.");
            return;
        }
        if (!allowed(context)) {
            callback.onFound(radios,
                    "Autorise le Bluetooth pour ATAK, puis relance la recherche.");
            return;
        }
        for (BluetoothDevice d : adapter.getBondedDevices()) {
            if (d.getType() == BluetoothDevice.DEVICE_TYPE_LE) {
                continue; // sera vu par la recherche LE
            }
            if (MotoFinder.looksLikeMotorola(d)) {
                // Elle se joint par son reseau, pas par le port serie Bluetooth
                radios.add(new Target(Target.Kind.MOTO, "bt", d.getName()));
                continue;
            }
            Target t = new Target(Target.Kind.SPP, d.getAddress(), d.getName());
            (BleTransport.looksLikeRadio(t.name) ? radios : others).add(t);
        }
        final BluetoothLeScanner scanner = adapter.getBluetoothLeScanner();
        if (scanner == null) {
            radios.addAll(others);
            callback.onFound(radios, null);
            return;
        }
        final Map<String, Target> le = new LinkedHashMap<>();
        final String[] problem = new String[1];
        final ScanCallback scan = new ScanCallback() {
            @Override
            public void onScanResult(int type, ScanResult r) {
                String name = r.getScanRecord() == null ? null
                        : r.getScanRecord().getDeviceName();
                if (name == null) {
                    name = r.getDevice().getName();
                }
                if (name != null && !name.isEmpty()) {
                    le.put(r.getDevice().getAddress(),
                            new Target(Target.Kind.BLE, r.getDevice().getAddress(), name));
                }
            }

            @Override
            public void onScanFailed(int error) {
                problem[0] = "Recherche Bluetooth LE impossible (" + error + ").";
            }
        };
        scanner.startScan(scan);
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            try {
                scanner.stopScan(scan);
            } catch (IllegalStateException ignored) {
                // Bluetooth coupe entre-temps
            }
            List<Target> rest = new ArrayList<>();
            for (Target t : le.values()) {
                (BleTransport.looksLikeRadio(t.name) ? radios : rest).add(t);
            }
            radios.addAll(others);
            radios.addAll(rest);
            callback.onFound(radios, problem[0]);
        }, 8000);
    }

    private static boolean allowed(Context context) {
        String[] needed = Build.VERSION.SDK_INT >= 31 ? new String[] {
                Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN
        } : new String[] {
                Manifest.permission.ACCESS_FINE_LOCATION
        };
        if (Build.VERSION.SDK_INT < 23) {
            return true;
        }
        for (String p : needed) {
            if (context.checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) {
                if (context instanceof Activity) {
                    ((Activity) context).requestPermissions(needed, 7301);
                }
                return false;
            }
        }
        return true;
    }
}
