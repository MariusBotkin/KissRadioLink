package com.kisslink.plugin.link;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** Base commune du Bluetooth classique et du TCP : deux flux et un fil de lecture. */
abstract class StreamTransport implements Transport {
    protected final Listener listener;
    private OutputStream out;
    protected volatile boolean closed;

    StreamTransport(Listener listener) {
        this.listener = listener;
    }

    protected final void start(final InputStream in, OutputStream output) {
        out = output;
        Thread t = new Thread(() -> {
            byte[] buf = new byte[1024];
            String why = "liaison fermée par la radio";
            try {
                int n;
                while (!closed && (n = in.read(buf)) >= 0) {
                    listener.onBytes(this, buf, n);
                }
            } catch (IOException e) {
                why = "liaison perdue";
            }
            if (!closed) {
                listener.onClosed(this, why);
            }
        }, "KissLink-read");
        t.setDaemon(true);
        t.start();
    }

    @Override
    public void write(byte[] frame) throws IOException {
        OutputStream o = out;
        if (closed || o == null) {
            throw new IOException("liaison fermée");
        }
        o.write(frame);
        o.flush();
    }

    @Override
    public boolean isPlainSerial() {
        return false;
    }
}
