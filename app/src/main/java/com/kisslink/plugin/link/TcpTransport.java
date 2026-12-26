package com.kisslink.plugin.link;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;

/** KISS sur TCP : Dire Wolf, TNC reseau, passerelle KISS. */
final class TcpTransport extends StreamTransport {
    private final String host;
    private final int port;
    private final Socket socket = new Socket();

    TcpTransport(String address, Listener listener) throws IOException {
        super(listener);
        int colon = address.lastIndexOf(':');
        try {
            host = address.substring(0, colon);
            port = Integer.parseInt(address.substring(colon + 1));
        } catch (RuntimeException e) {
            throw new IOException("adresse invalide : " + address);
        }
    }

    @Override
    public void open() throws IOException {
        socket.connect(new InetSocketAddress(host, port), 8000);
        socket.setTcpNoDelay(true);
        start(socket.getInputStream(), socket.getOutputStream());
    }

    @Override
    public void close() {
        closed = true;
        try {
            socket.close();
        } catch (IOException ignored) {
            // deja ferme
        }
    }

    @Override
    public String advice() {
        return null;
    }
}
