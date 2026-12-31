package it.plancia.app;

import java.io.*;
import java.net.*;
import java.util.*;

/**
 * The way to a server: direct, inside a VPN or through bridge servers. It serves several connections (FTP opens one per
 * file).
 */
public final class Way {
    /** An error already explained for the user. */
    public static final class Trouble extends IOException {
        public Trouble(String m) {
            super(m);
        }
    }

    /** An open connection. `sock` is missing when going through a bridge server. */
    public static final class Duct {
        final InputStream in;
        final OutputStream out;
        final Socket sock;
        private final Runnable end;

        Duct(InputStream in, OutputStream out, Socket sock, Runnable end) {
            this.in = in;
            this.out = out;
            this.sock = sock;
            this.end = end;
        }

        void patience(int ms) {
            if (sock != null)
                try {
                    sock.setSoTimeout(ms);
                } catch (SocketException e) {
                    /* already closed */
                }
        }

        void close() {
            if (sock != null)
                try {
                    sock.close();
                } catch (IOException e) {
                    /* already closed */
                }
            if (end != null) end.run();
        }
    }

    /** Tells whether the server can already be reached without a VPN and really is the right one. */
    interface Near {
        boolean sure() throws Exception;
    }

    final Ssh.Ui ui;
    private final List<Ssh.Hop> hops;
    private final Vpn.Profile vpn;
    private Vpn on;
    private boolean chosen;
    private volatile boolean closed;
    private volatile Ssh ssh;
    private final Set<Duct> open = Collections.synchronizedSet(new HashSet<>());

    public Way(Ssh.Ui ui, List<Ssh.Hop> hops, Vpn.Profile vpn) {
        this.ui = ui;
        this.hops = hops;
        this.vpn = vpn;
    }

    static Duct tcp(String host, int port, int ms) throws IOException {
        String h = host.replaceAll("^\\[|\\]$", "");
        InetAddress[] all;
        IOException last = null;
        try {
            all = InetAddress.getAllByName(h);
        } catch (UnknownHostException e) {
            throw new Trouble(T.r("Nome non trovato: {0}", host));
        }
        for (InetAddress a : all) {
            Socket s = new Socket();
            try {
                s.setTcpNoDelay(true);
                s.connect(new InetSocketAddress(a, port), ms);
                return new Duct(s.getInputStream(), s.getOutputStream(), s, null);
            } catch (IOException e) {
                last = e;
                try {
                    s.close();
                } catch (IOException x) {
                    /* never opened */
                }
            }
        }
        if (last instanceof ConnectException
                && String.valueOf(last.getMessage()).contains("refused"))
            throw new Trouble(
                    T.r(
                            "{0} rifiuta la connessione: servizio spento o porta sbagliata",
                            host + ":" + port));
        throw new Trouble(T.r("{0} non risponde: controlla rete o VPN", host + ":" + port));
    }

    /**
     * First it tries without a VPN. It isn't enough that someone answers: in another network the same address may
     * belong to a stranger, so only a server with an identity already saved counts. Whatever has no identity (Telnet,
     * FTP, VNC…) goes through the VPN.
     */
    private synchronized void choose(Near near) throws IOException {
        if (chosen || vpn == null) return;
        boolean up = Vpn.up(vpn);
        if (!up && !vpn.always && near != null) {
            boolean sure = false;
            try {
                sure = near.sure();
            } catch (Exception e) {
                /* can't be reached: the VPN is needed */
            }
            if (sure) {
                chosen = true;
                return;
            }
        }
        if (closed) throw new Trouble(T.r("Annullato"));
        on = Vpn.acquire(vpn, ui);
        if (closed) {
            on.release();
            on = null;
            throw new Trouble(T.r("Annullato"));
        }
        chosen = true;
        ui.route(vpn.name);
    }

    Duct dial(String host, int port, Near near) throws IOException {
        Duct d;
        if (!hops.isEmpty()) {
            synchronized (this) {
                if (ssh == null) {
                    Ssh s = new Ssh(ui, vpn);
                    ssh = s;
                    s.join(hops);
                }
            }
            d = ssh.channel(host, port);
        } else {
            choose(near);
            Vpn v = on;
            d = v == null ? tcp(host, port, 15000) : v.dial(host, port);
        }
        open.add(d);
        if (closed) {
            close();
            throw new Trouble(T.r("Annullato"));
        }
        return d;
    }

    void close() {
        closed = true;
        List<Duct> l;
        synchronized (open) {
            l = new ArrayList<>(open);
            open.clear();
        }
        for (Duct d : l) d.close();
        Ssh s = ssh;
        if (s != null) s.close();
        Vpn v;
        synchronized (this) {
            v = on;
            on = null;
        }
        if (v != null) v.release();
    }

    void done(Duct d) {
        open.remove(d);
        d.close();
    }
}
