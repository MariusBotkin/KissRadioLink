package com.kisslink.plugin.link;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothProfile;
import android.content.Context;

import com.kisslink.plugin.proto.Kiss;

import java.io.IOException;
import java.util.Arrays;
import java.util.Locale;
import java.util.UUID;

/**
 * KISS en Bluetooth LE. Chaque famille de radio a ses propres identifiants ; en ajouter une
 * se resume a une ligne dans PROFILES.
 */
@SuppressLint("MissingPermission")
@SuppressWarnings("deprecation") // les methodes d'avant Android 13 marchent partout
final class BleTransport extends BluetoothGattCallback implements Transport {

    static final class Profile {
        final String label;
        final UUID service;
        final UUID write;
        final UUID notify;
        /** Taille maximale d'une ecriture. */
        final int maxWrite;
        final int mtu;
        /** La radio ne recolle pas les morceaux : une trame = une ecriture. */
        final boolean wholeFrame;
        final String advice;

        Profile(String label, String service, String write, String notify, int maxWrite,
                int mtu, boolean wholeFrame, String advice) {
            this.label = label;
            this.service = uuid(service);
            this.write = uuid(write);
            this.notify = uuid(notify);
            this.maxWrite = maxWrite;
            this.mtu = mtu;
            this.wholeFrame = wholeFrame;
            this.advice = advice;
        }

        private static UUID uuid(String s) {
            return UUID.fromString(s.length() == 4
                    ? "0000" + s + "-0000-1000-8000-00805f9b34fb" : s);
        }
    }

    static final Profile[] PROFILES = {
            new Profile("KISS standard",
                    "00000001-ba2a-46c9-ae49-01b0961f68bb",
                    "00000002-ba2a-46c9-ae49-01b0961f68bb",
                    "00000003-ba2a-46c9-ae49-01b0961f68bb", 512, 517, false,
                    "Vérifie que le mode KISS TNC est activé dans le menu de la radio."),
            // Le module de la 878 lit une longueur a deux chiffres : 64 octets par ecriture
            new Profile("AnyTone 878", "ffe1", "ffe3", "ffe2", 64, 185, false,
                    "AnyTone 878 : active « TNC Mode » PUIS « BLE TX » dans le menu de la radio. "
                            + "BLE TX se coupe à chaque redémarrage. Canal analogique simplex obligatoire."),
            new Profile("TIDRADIO TD-H9", "af00", "af01", "af02", 512, 517, true,
                    "TD-H9 : « APRS Switch » sur On et canal en FM large, sinon rien n'est reçu."),
            new Profile("Port série BLE",
                    "6e400001-b5a3-f393-e0a9-e50e24dcca9e",
                    "6e400002-b5a3-f393-e0a9-e50e24dcca9e",
                    "6e400003-b5a3-f393-e0a9-e50e24dcca9e", 512, 517, false, null),
    };

    private static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    private final Context context;
    private final String address;
    private final Listener listener;

    private final Object lock = new Object();
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic writer;
    private Profile profile;
    private int mtu = 23;
    private boolean opDone;
    private int opStatus;
    private boolean ready;
    private boolean closed;
    private String lost;

    BleTransport(Context context, Target target, Listener listener) {
        this.context = context;
        this.address = target.address;
        this.listener = listener;
    }

    private interface Op {
        boolean start();
    }

    /** Lance une operation GATT et attend sa reponse ; Android n'en accepte qu'une a la fois. */
    private int run(String what, long timeoutMs, Op op) throws IOException {
        synchronized (lock) {
            opDone = false;
            check();
            if (!op.start()) {
                throw new IOException(what + " : refusé par Android");
            }
            long end = System.currentTimeMillis() + timeoutMs;
            while (!opDone) {
                check();
                long left = end - System.currentTimeMillis();
                if (left <= 0) {
                    throw new IOException(what + " : pas de réponse");
                }
                try {
                    lock.wait(left);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("interrompu");
                }
            }
            return opStatus;
        }
    }

    private void check() throws IOException {
        if (closed) {
            throw new IOException("liaison fermée");
        }
        if (lost != null) {
            throw new IOException(lost);
        }
    }

    private void done(BluetoothGatt g, int status) {
        synchronized (lock) {
            if (g == gatt || gatt == null) {
                opStatus = status;
                opDone = true;
                lock.notifyAll();
            }
        }
    }

    @Override
    public void open() throws IOException {
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null || !adapter.isEnabled()) {
            throw new IOException("le Bluetooth est coupé");
        }
        BluetoothDevice device = adapter.getRemoteDevice(address);
        run("connexion", 15_000, () -> {
            gatt = device.connectGatt(context, false, this, BluetoothDevice.TRANSPORT_LE);
            return gatt != null;
        });
        if (run("lecture des services", 15_000, () -> gatt.discoverServices()) != 0) {
            throw new IOException("lecture des services impossible");
        }
        BluetoothGattCharacteristic reader = null;
        for (Profile p : PROFILES) {
            BluetoothGattService s = gatt.getService(p.service);
            if (s != null && s.getCharacteristic(p.write) != null
                    && s.getCharacteristic(p.notify) != null) {
                profile = p;
                writer = s.getCharacteristic(p.write);
                reader = s.getCharacteristic(p.notify);
                break;
            }
        }
        if (profile == null) {
            throw new IOException("aucun service KISS sur cet appareil");
        }
        subscribe(reader);
        final int wanted = profile.mtu;
        try {
            run("taille des paquets", 5_000, () -> gatt.requestMtu(wanted));
        } catch (IOException e) {
            check(); // sinon on reste sur 23, plus lent mais valable
        }
        int props = writer.getProperties();
        boolean ack = (props & BluetoothGattCharacteristic.PROPERTY_WRITE) != 0
                && !profile.wholeFrame;
        writer.setWriteType(ack ? BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                : BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE);
        pause(300); // le module de la 878 perd une ecriture faite trop tot
        synchronized (lock) {
            check();
            ready = true;
        }
    }

    private void subscribe(BluetoothGattCharacteristic reader) throws IOException {
        if (!gatt.setCharacteristicNotification(reader, true)) {
            throw new IOException("abonnement refusé");
        }
        BluetoothGattDescriptor d = reader.getDescriptor(CCCD);
        if (d == null) {
            return;
        }
        boolean notify = (reader.getProperties()
                & BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0;
        d.setValue(notify ? BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                : BluetoothGattDescriptor.ENABLE_INDICATION_VALUE);
        // 30 s : la radio peut demander un appairage ici
        if (run("abonnement", 30_000, () -> gatt.writeDescriptor(d)) != 0) {
            throw new IOException("abonnement refusé, appaire la radio puis réessaie");
        }
    }

    @Override
    public void write(byte[] frame) throws IOException {
        int size = Math.min(profile.maxWrite, mtu - 3);
        if (profile.wholeFrame && frame.length > size) {
            throw new IOException("trame trop longue pour cette radio");
        }
        for (int i = 0; i < frame.length; i += size) {
            final byte[] chunk = Arrays.copyOfRange(frame, i, Math.min(frame.length, i + size));
            int status = run("envoi", 8_000, () -> {
                for (int attempt = 0; attempt < 20; attempt++) {
                    writer.setValue(chunk);
                    if (gatt.writeCharacteristic(writer)) {
                        return true;
                    }
                    try {
                        lock.wait(50); // Android occupe
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return false;
                    }
                }
                return false;
            });
            if (status != BluetoothGatt.GATT_SUCCESS) {
                throw new IOException("envoi refusé par la radio (" + status + ")");
            }
        }
    }

    private static void pause(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        BluetoothGatt g;
        synchronized (lock) {
            closed = true;
            g = gatt;
            lock.notifyAll();
        }
        if (g != null) {
            g.disconnect();
            g.close();
        }
    }

    @Override
    public String advice() {
        return profile == null ? null : profile.advice;
    }

    @Override
    public boolean isPlainSerial() {
        return false;
    }

    /**
     * La 878 n'a de place que pour une trame a la fois, et attend le canal libre au hasard avant
     * chacune. On fixe aussi son preambule : celui de ses reglages APRS peut etre bien plus long.
     */
    @Override
    public void send(byte[] ax25) throws IOException {
        if (isAnytone()) {
            write(Kiss.frame(1, new byte[] {
                    40
            }));
        }
        write(Kiss.frame(Kiss.CMD_DATA, ax25));
    }

    @Override
    public long gapMs() {
        return isAnytone() ? 2_000 : 600;
    }

    @Override
    public boolean isAnytone() {
        return profile == PROFILES[1];
    }

    static boolean looksLikeRadio(String name) {
        String n = name.toUpperCase(Locale.US);
        return n.startsWith("ELET_AGHF_LE") || n.contains("TD-H9") || n.contains("UV-PRO")
                || n.contains("UV-50") || n.contains("VR-N") || n.contains("GA-5WB")
                || n.contains("DB50") || n.contains("HA2") || n.contains("TNC")
                || n.contains("KISS") || n.contains("RT-950") || n.contains("PICOAPRS");
    }

    // --- reponses d'Android ---

    @Override
    public void onConnectionStateChange(BluetoothGatt g, int status, int state) {
        if (state == BluetoothProfile.STATE_CONNECTED) {
            done(g, status);
            return;
        }
        if (state != BluetoothProfile.STATE_DISCONNECTED) {
            return;
        }
        boolean tell;
        synchronized (lock) {
            tell = ready && !closed;
            lost = "liaison perdue (" + status + ")";
            lock.notifyAll();
        }
        if (tell) {
            listener.onClosed(this, "liaison perdue");
        }
    }

    @Override
    public void onServicesDiscovered(BluetoothGatt g, int status) {
        done(g, status);
    }

    @Override
    public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
        done(g, status);
    }

    @Override
    public void onMtuChanged(BluetoothGatt g, int newMtu, int status) {
        synchronized (lock) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                mtu = newMtu;
            }
        }
        done(g, status);
    }

    @Override
    public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c,
            int status) {
        done(g, status);
    }

    @Override
    public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
        byte[] v = c.getValue();
        if (v != null) {
            listener.onBytes(this, v, v.length);
        }
    }
}
