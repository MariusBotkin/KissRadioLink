package com.kisslink.plugin.link;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;

import java.io.IOException;
import java.util.UUID;

/** Bluetooth classique (port serie) : BTECH et cousines, AT-D890UV, Kenwood, RT-950 Pro... */
@SuppressLint("MissingPermission")
final class SppTransport extends StreamTransport {
    private static final UUID SPP = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");

    private final String address;
    private final String name;
    private volatile BluetoothSocket socket;

    SppTransport(Target target, Listener listener) {
        super(listener);
        address = target.address;
        name = target.name;
    }

    @Override
    public void open() throws IOException {
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null || !adapter.isEnabled()) {
            throw new IOException("le Bluetooth est coupé");
        }
        BluetoothDevice device = adapter.getRemoteDevice(address);
        adapter.cancelDiscovery();
        IOException last = null;
        // Certaines radios refusent la premiere methode : on essaie les trois
        for (int way = 0; way < 3 && !closed; way++) {
            BluetoothSocket s = null;
            try {
                if (way == 0) {
                    s = device.createRfcommSocketToServiceRecord(SPP);
                } else if (way == 1) {
                    s = device.createInsecureRfcommSocketToServiceRecord(SPP);
                } else {
                    s = (BluetoothSocket) device.getClass()
                            .getMethod("createRfcommSocket", int.class).invoke(device, 1);
                }
                socket = s;
                s.connect();
                if (closed) {
                    throw new IOException("liaison fermée");
                }
                start(s.getInputStream(), s.getOutputStream());
                return;
            } catch (IOException e) {
                last = e;
                shut(s);
            } catch (ReflectiveOperationException e) {
                shut(s);
            }
        }
        throw new IOException("la radio ne répond pas en Bluetooth classique", last);
    }

    private static void shut(BluetoothSocket s) {
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
                // deja ferme
            }
        }
    }

    @Override
    public void close() {
        closed = true;
        shut(socket);
    }

    @Override
    public String advice() {
        String n = name.toUpperCase(java.util.Locale.US);
        if (n.contains("ELET_AGHF")) {
            return "Cette entrée est l'audio de l'AnyTone 878. Choisis plutôt ELET_AGHF_LE en Bluetooth LE.";
        }
        return "Vérifie que le mode KISS TNC est activé dans le menu de la radio.";
    }
}
