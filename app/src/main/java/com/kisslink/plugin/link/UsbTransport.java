package com.kisslink.plugin.link;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbManager;
import android.os.Build;

import com.kisslink.plugin.usbserial.driver.CdcAcmSerialDriver;
import com.kisslink.plugin.usbserial.driver.Cp21xxSerialDriver;
import com.kisslink.plugin.usbserial.driver.UsbSerialDriver;
import com.kisslink.plugin.usbserial.driver.UsbSerialPort;
import com.kisslink.plugin.usbserial.driver.UsbSerialProber;
import com.kisslink.plugin.usbserial.util.SerialInputOutputManager;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Cable de programmation (CH340, FTDI, CP210x, Prolific) ou port USB de la radio (CDC). */
final class UsbTransport implements Transport, SerialInputOutputManager.Listener {
    private static final String ACTION_PERMISSION = "com.kisslink.plugin.USB_PERMISSION";

    private final Context context;
    private final String address;
    private final int baud;
    private final boolean mayAsk;
    private final Listener listener;

    private volatile boolean closed;
    private UsbSerialPort port;
    private SerialInputOutputManager reader;
    private boolean plainSerial;

    /** mayAsk : ouvre la fenetre d'autorisation si besoin (jamais lors d'une reconnexion). */
    UsbTransport(Context context, Target target, int baud, boolean mayAsk, Listener listener) {
        this.context = context;
        this.address = target.address;
        this.baud = baud;
        this.mayAsk = mayAsk;
        this.listener = listener;
    }

    static List<Target> list(Context context) {
        List<Target> out = new ArrayList<>();
        UsbManager usb = (UsbManager) context.getSystemService(Context.USB_SERVICE);
        if (usb == null) {
            return out;
        }
        for (UsbSerialDriver d : UsbSerialProber.getDefaultProber().findAllDrivers(usb)) {
            UsbDevice dev = d.getDevice();
            String chip = d.getClass().getSimpleName().replace("SerialDriver", "");
            if (d instanceof CdcAcmSerialDriver) {
                out.add(new Target(Target.Kind.USB, id(dev), "Radio USB (" + id(dev) + ")"));
            } else {
                out.add(new Target(Target.Kind.DMR, id(dev), "DM-32 en DMR, câble " + chip));
                out.add(new Target(Target.Kind.USB, id(dev), "DM-32 en FM (KISS), câble " + chip));
            }
        }
        return out;
    }

    private static String id(UsbDevice d) {
        return String.format(Locale.US, "%04x:%04x", d.getVendorId(), d.getProductId());
    }

    @Override
    public void open() throws IOException {
        UsbManager usb = (UsbManager) context.getSystemService(Context.USB_SERVICE);
        UsbSerialDriver driver = null;
        if (usb != null) {
            for (UsbSerialDriver d : UsbSerialProber.getDefaultProber().findAllDrivers(usb)) {
                if (id(d.getDevice()).equals(address)) {
                    driver = d;
                    break;
                }
            }
        }
        if (driver == null) {
            throw new IOException("câble USB débranché");
        }
        if (!usb.hasPermission(driver.getDevice())) {
            if (!mayAsk || !askPermission(usb, driver.getDevice())) {
                throw new IOException("accès USB non autorisé, touche Connecter");
            }
        }
        UsbDeviceConnection connection = usb.openDevice(driver.getDevice());
        if (connection == null) {
            throw new IOException("ouverture USB impossible");
        }
        UsbSerialPort p = driver.getPorts().get(0);
        try {
            p.open(connection);
            p.setParameters(baud, UsbSerialPort.DATABITS_8, UsbSerialPort.STOPBITS_1,
                    UsbSerialPort.PARITY_NONE);
            lines(p, driver);
        } catch (IOException | RuntimeException e) {
            try {
                p.close();
            } catch (IOException ignored) {
                connection.close();
            }
            throw new IOException("port série inutilisable : " + e.getMessage(), e);
        }
        plainSerial = !(driver instanceof CdcAcmSerialDriver);
        synchronized (this) {
            port = p;
            reader = new SerialInputOutputManager(p, this);
            if (closed) {
                shut();
                throw new IOException("liaison fermée");
            }
            reader.start();
        }
    }

    /** Certains cables tirent leur alimentation de ces lignes, comme avec un PC. */
    private static void lines(UsbSerialPort p, UsbSerialDriver driver) {
        try {
            p.setDTR(true);
            // Sur un Digirig (CP210x), RTS passe la radio en emission : il reste au repos.
            // Sur le port USB d'une radio, il n'est pas utile
            if (!(driver instanceof Cp21xxSerialDriver) && !(driver instanceof CdcAcmSerialDriver)) {
                p.setRTS(true);
            }
        } catch (IOException | UnsupportedOperationException ignored) {
            // cable sans ces lignes
        }
    }

    private boolean askPermission(UsbManager usb, UsbDevice device) {
        final CountDownLatch answered = new CountDownLatch(1);
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                answered.countDown();
            }
        };
        IntentFilter filter = new IntentFilter(ACTION_PERMISSION);
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            context.registerReceiver(receiver, filter);
        }
        try {
            // Android ajoute la reponse dans l'intention : elle doit rester modifiable
            int flags = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
            usb.requestPermission(device, PendingIntent.getBroadcast(context, 0,
                    new Intent(ACTION_PERMISSION).setPackage(context.getPackageName()), flags));
            answered.await(60, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            context.unregisterReceiver(receiver);
        }
        return usb.hasPermission(device);
    }

    @Override
    public void write(byte[] frame) throws IOException {
        UsbSerialPort p;
        synchronized (this) {
            p = port;
        }
        if (closed || p == null) {
            throw new IOException("liaison fermée");
        }
        // 30 s : la 878 fait patienter le port tant que le canal est occupé
        p.write(frame, 30_000);
    }

    @Override
    public void onNewData(byte[] data) {
        listener.onBytes(this, data, data.length);
    }

    @Override
    public void onRunError(Exception e) {
        if (!closed) {
            listener.onClosed(this, "câble USB débranché");
        }
    }

    @Override
    public void close() {
        synchronized (this) {
            closed = true;
            shut();
        }
    }

    private void shut() {
        if (reader != null) {
            reader.setListener(null);
            reader.stop();
            reader = null;
        }
        if (port != null) {
            try {
                port.close();
            } catch (IOException ignored) {
                // deja ferme
            }
            port = null;
        }
    }

    @Override
    public String advice() {
        return plainSerial
                ? "Câble série : diagnostic de la radio…"
                : "Active le mode TNC / KISS dans le menu de la radio.";
    }

    @Override
    public boolean isPlainSerial() {
        return plainSerial;
    }
}
