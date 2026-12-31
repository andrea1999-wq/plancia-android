package it.plancia.app;

import com.jcraft.jsch.*;

import java.io.*;
import java.net.Socket;
import java.nio.*;
import java.nio.charset.*;
import java.security.MessageDigest;
import java.util.*;

/** SSH connection, with no dependencies on Android: it can be tested on ordinary Java too. */
public final class Ssh implements Shell {
    public static final class Hop {
        public String host, user, password, key, passphrase, name;
        public int port;
        public boolean legacy;

        /**
         * What this server is called when talking about its identity: a bridge and the server behind it can have the
         * same address. null = host:port.
         */
        public String label;

        /** Group and name, to show to whoever types the password. null = the name. */
        public String place;
    }

    public interface Ui {
        /** Known fingerprint for this server, or null. */
        String known(String label);

        /** Asks to confirm the identity. Blocks until the user answers. */
        boolean trust(String label, String known, String now);

        /** Questions from the server (password, codes). null = cancelled. */
        String[] ask(String title, String text, String[] labels, boolean[] secret);

        /** The certificate is new but valid as in a browser: it is remembered without asking. */
        default void renewed(String label, String now) {}

        /** Was the saved identity already valid as in a browser when it was accepted? Only then can it renew itself. */
        default boolean open(String label) {
            return false;
        }

        /** An accepted identity: `open` = valid as in a browser, otherwise confirmed by hand. */
        default void settled(String label, boolean open) {}

        void data(String text) throws InterruptedException;

        void closed(String why);

        /** The connection goes through this VPN. */
        default void route(String vpn) {}
    }

    /** Experimental post-quantum methods, from the advanced settings. The established ones are always on. */
    public static volatile boolean pqc;

    private static final String ML = "mlkem768x25519-sha256", SN = "sntrup761x25519-sha512";

    static {
        String bc = "com.jcraft.jsch.bc.";
        // Android doesn't have these functions in its library: the Bouncy Castle ones included in the app are always
        // used.
        JSch.setConfig("ssh-ed25519", bc + "SignatureEd25519");
        JSch.setConfig("ssh-ed448", bc + "SignatureEd448");
        JSch.setConfig("keypairgen.eddsa", bc + "KeyPairGenEdDSA");
        JSch.setConfig("keypairgen_fromprivate.eddsa", bc + "KeyPairGenEdDSA");
        JSch.setConfig("xdh", bc + "XDH");
        JSch.setConfig("mlkem768", bc + "MLKEM768");
        JSch.setConfig("mlkem1024", bc + "MLKEM1024");
        JSch.setConfig("chacha20-poly1305@openssh.com", bc + "ChaCha20Poly1305");
        // Same order as OpenSSH: first the hybrid post-quantum exchanges, then the classic ones. sntrup761 is for servers
        // from OpenSSH 8.9 to 9.8, which don't know ML-KEM yet.
        JSch.setConfig(
                "kex",
                JSch.getConfig("kex").replace(ML, ML + "," + SN + "," + SN + "@openssh.com"));
    }

    private final Ui ui;
    private final List<Session> sessions = new ArrayList<>();
    private volatile Channel shell;
    private volatile OutputStream out;
    private volatile boolean closed, cancelled;
    private final Way way;
    private volatile Session last;

    public Ssh(Ui ui, Vpn.Profile vpn) {
        this.ui = ui;
        way = new Way(ui, Collections.<Hop>emptyList(), vpn);
    }

    public static String fingerprint(byte[] key) {
        try {
            String b =
                    Base64.getEncoder()
                            .encodeToString(MessageDigest.getInstance("SHA-256").digest(key));
            return "SHA256:" + b.replaceAll("=+$", "");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Blocks until the end of the connection: it must be called from a dedicated thread. `start` is the command the
     * terminal starts from; null = the login shell.
     */
    public void run(List<Hop> hops, String start, int cols, int rows, Runnable ready) {
        String why = T.r("Sessione terminata");
        try {
            enter(hops);
            Channel sh = last.openChannel(start == null ? "shell" : "exec");
            shell = sh;
            if (start == null) ((ChannelShell) sh).setPtyType("xterm-256color", cols, rows, 0, 0);
            else {
                ChannelExec x = (ChannelExec) sh;
                x.setPty(true);
                x.setPtyType("xterm-256color", cols, rows, 0, 0);
                x.setCommand(start.getBytes(StandardCharsets.UTF_8));
            }
            InputStream in = sh.getInputStream();
            out = sh.getOutputStream();
            sh.connect(20000);
            ready.run();
            CharsetDecoder dec =
                    StandardCharsets.UTF_8
                            .newDecoder()
                            .onMalformedInput(CodingErrorAction.REPLACE)
                            .onUnmappableCharacter(CodingErrorAction.REPLACE);
            ByteBuffer b = ByteBuffer.allocate(16384);
            CharBuffer c = CharBuffer.allocate(16384);
            for (int n; (n = in.read(b.array(), b.position(), b.remaining())) >= 0; ) {
                b.position(b.position() + n);
                b.flip();
                dec.decode(b, c, false);
                b.compact();
                c.flip();
                if (c.hasRemaining()) ui.data(c.toString());
                c.clear();
            }
        } catch (Exception e) {
            if (!closed) why = explain(e, hops);
        }
        close();
        ui.closed(why);
    }

    private void enter(List<Hop> hops) throws Exception {
        Session previous = null;
        for (Hop h : hops) {
            previous = login(h, previous);
            if (closed) throw new JSchException("Annullato");
        }
        last = previous;
    }

    /** Signs in to all the servers of the chain without opening a terminal. */
    void join(List<Hop> hops) throws IOException {
        try {
            enter(hops);
        } catch (Exception e) {
            String m = explain(e, hops);
            close();
            throw new Way.Trouble(m);
        }
    }

    /** After `join`: connection to host:port as seen from the last server. */
    Way.Duct channel(String host, int port) throws IOException {
        final Through x = new Through(last);
        try {
            x.connect(null, host, port, 0);
        } catch (Exception e) {
            x.close();
            throw new Way.Trouble(
                    last.isConnected()
                            ? T.r("Il server ponte non raggiunge {0}", host + ":" + port)
                            : T.r("Connessione interrotta"));
        }
        return new Way.Duct(x.in, x.out, null, x::close);
    }

    /** After `join`: channel for the files. */
    ChannelSftp sftp() throws IOException {
        try {
            ChannelSftp c = (ChannelSftp) last.openChannel("sftp");
            c.connect(20000);
            return c;
        } catch (JSchException e) {
            throw new Way.Trouble(
                    last.isConnected()
                            ? T.r("Il server non offre SFTP")
                            : T.r("Connessione interrotta"));
        }
    }

    boolean alive() {
        Session s = last;
        return s != null && s.isConnected();
    }

    /** A command's output. What exceeds 4 MB is thrown away. */
    private static final class Room extends ByteArrayOutputStream {
        @Override
        public synchronized void write(byte[] b, int off, int len) {
            super.write(b, off, Math.min(len, (4 << 20) - count));
        }

        @Override
        public synchronized void write(int b) {
            if (count < 4 << 20) super.write(b);
        }

        synchronized String text() {
            return new String(buf, 0, count, StandardCharsets.UTF_8);
        }
    }

    /** `code` is null if the server didn't say it. */
    public static final class Out {
        public Integer code;
        public String out, err;
    }

    /** The data arrives from the connection's thread: `out` must never make it wait, or the terminal stops too. */
    private ChannelExec exec(String cmd, String stdin, OutputStream out, OutputStream err)
            throws IOException {
        Session s = last;
        if (s == null || !s.isConnected()) throw new Way.Trouble(T.r("Connessione interrotta"));
        try {
            ChannelExec c = (ChannelExec) s.openChannel("exec");
            c.setCommand(cmd);
            if (stdin != null)
                c.setInputStream(new ByteArrayInputStream(stdin.getBytes(StandardCharsets.UTF_8)));
            c.setOutputStream(out);
            c.setErrStream(err);
            c.connect(20000);
            return c;
        } catch (JSchException e) {
            throw new Way.Trouble(
                    s.isConnected()
                            ? T.r("Il server non accetta altri comandi in questa connessione")
                            : T.r("Connessione interrotta"));
        }
    }

    /**
     * A one-off command in the same connection, outside the terminal. The script goes in through the standard input of
     * `sh`: it works with any login shell.
     */
    public Out exec(String script, int secs) throws IOException {
        Room out = new Room(), err = new Room();
        ChannelExec c = exec("sh", script, out, err);
        long end = System.nanoTime() + Math.max(5, Math.min(1800, secs)) * 1_000_000_000L;
        try {
            while (!c.isClosed()) {
                if (System.nanoTime() > end)
                    throw new Way.Trouble(
                            T.r(
                                    "Il server non ha ancora risposto: il lavoro può essere ancora in corso, ricontrolla fra poco"));
                Thread.sleep(25);
            }
        } catch (InterruptedException e) {
            throw new InterruptedIOException();
        } finally {
            c.disconnect();
        }
        if (c.getExitStatus() < 0 && !alive()) throw new Way.Trouble(T.r("Connessione interrotta"));
        Out o = new Out();
        o.code = c.getExitStatus() < 0 ? null : c.getExitStatus();
        o.out = out.text();
        o.err = err.text();
        return o;
    }

    public interface Lines {
        /** One or more whole lines. */
        void text(String t);

        /** The command ended, or the line dropped. */
        void end();
    }

    /** A command that keeps writing, until it is closed. */
    public Closeable follow(String cmd, String stdin, final Lines l) throws IOException {
        final ChannelExec c =
                exec(
                        cmd,
                        stdin,
                        new ByteArrayOutputStream() {
                            private boolean over;

                            @Override
                            public synchronized void write(byte[] b, int off, int len) {
                                super.write(b, off, len);
                                int i = count;
                                while (i > 0 && buf[i - 1] != '\n') i--;
                                if (i > 0) {
                                    String t = new String(buf, 0, i, StandardCharsets.UTF_8);
                                    byte[] rest = Arrays.copyOfRange(buf, i, count);
                                    reset();
                                    super.write(rest, 0, rest.length);
                                    l.text(t);
                                } else if (count > 4 << 20) reset();
                            }

                            @Override
                            public synchronized void write(int b) {
                                write(new byte[] {(byte) b}, 0, 1);
                            }

                            @Override
                            public synchronized void close() {
                                if (!over) {
                                    over = true;
                                    l.end();
                                }
                            }
                        },
                        new OutputStream() {
                            @Override
                            public void write(int b) {}

                            @Override
                            public void write(byte[] b, int off, int len) {}
                        });
        return c::disconnect;
    }

    /**
     * Fingerprint of whoever answers at that address without a VPN. It never gets as far as sending a user name or a
     * password.
     */
    static String look(String host, int port, boolean legacy) throws Exception {
        final String[] seen = {null};
        Way.Duct d = Way.tcp(host, port, 1500);
        JSch j = new JSch();
        j.setHostKeyRepository(
                new Keys() {
                    public int check(String h, byte[] key) {
                        seen[0] = fingerprint(key);
                        return NOT_INCLUDED;
                    }
                });
        Session s = j.getSession("plancia", host, port);
        s.setConfig("StrictHostKeyChecking", "yes");
        old(s, legacy);
        s.setProxy(new Direct(d));
        try {
            s.connect(4000);
        } catch (JSchException e) {
            /* only the key was wanted */
        } finally {
            s.disconnect();
            d.close();
        }
        return seen[0];
    }

    private abstract static class Keys implements HostKeyRepository {
        public void add(HostKey k, UserInfo u) {}

        public void remove(String a, String t) {}

        public void remove(String a, String t, byte[] k) {}

        public String getKnownHostsRepositoryID() {
            return "Plancia";
        }

        public HostKey[] getHostKey() {
            return new HostKey[0];
        }

        public HostKey[] getHostKey(String a, String t) {
            return new HostKey[0];
        }
    }

    /** Makes JSch use a connection that is already open. */
    private static class Direct implements Proxy {
        Way.Duct d;

        Direct(Way.Duct d) {
            this.d = d;
        }

        public void connect(SocketFactory f, String host, int port, int timeout) throws Exception {}

        public InputStream getInputStream() {
            return d.in;
        }

        public OutputStream getOutputStream() {
            return d.out;
        }

        public Socket getSocket() {
            return d.sock;
        }

        public void close() {
            if (d != null) d.close();
        }
    }

    /**
     * Normally no SHA-1. With "legacy" the outdated methods come last: they are used only if the device knows nothing
     * better.
     */
    private static void old(Session s, boolean legacy) {
        if (pqc) {
            String last = SN + "@openssh.com", nist = "mlkem768nistp256-sha256,mlkem1024nistp384-sha384";
            s.setConfig("kex", s.getConfig("kex").replace(last, last + "," + nist));
        }
        if (legacy)
            for (String[] x :
                    new String[][] {
                        {
                            "kex",
                            "diffie-hellman-group-exchange-sha1,diffie-hellman-group14-sha1,diffie-hellman-group1-sha1"
                        },
                        {"server_host_key", "ssh-rsa"},
                        {"PubkeyAcceptedAlgorithms", "ssh-rsa"},
                        {"cipher.s2c", "aes256-cbc,aes192-cbc,aes128-cbc,3des-cbc"},
                        {"cipher.c2s", "aes256-cbc,aes192-cbc,aes128-cbc,3des-cbc"}
                    }) s.setConfig(x[0], s.getConfig(x[0]) + "," + x[1]);
        for (String k : new String[] {"mac.s2c", "mac.c2s"}) {
            List<String> good = new ArrayList<>(), weak = new ArrayList<>();
            for (String x : s.getConfig(k).split(","))
                (x.contains("sha1") || x.contains("md5") ? weak : good).add(x);
            if (legacy) good.addAll(weak);
            s.setConfig(k, String.join(",", good));
        }
    }

    private Session login(final Hop h, Session route) throws Exception {
        final String label = h.label != null ? h.label : h.host + ":" + h.port,
                who =
                        T.r("Sessione: {0}", h.place != null ? h.place : String.valueOf(h.name))
                                + "\n"
                                + h.host
                                + ":"
                                + h.port;
        JSch j = new JSch();
        if (h.user == null || h.user.isEmpty()) {
            String[] a =
                    ui.ask(
                            T.r("Utente per {0}", h.name),
                            who,
                            new String[] {T.r("Utente")},
                            new boolean[] {false});
            if (a == null || a[0].isEmpty()) {
                cancelled = true;
                throw new JSchException("Annullato");
            }
            h.user = a[0];
        }
        final String target = h.user + "@" + h.host + ":" + h.port;
        if (h.key != null) {
            byte[] pass =
                    h.passphrase == null ? null : h.passphrase.getBytes(StandardCharsets.UTF_8);
            KeyPair k = KeyPair.load(j, h.key.getBytes(StandardCharsets.UTF_8), null);
            if (k.isEncrypted() && !k.decrypt(pass)) {
                String[] a =
                        ui.ask(
                                T.r("Passphrase della chiave per {0}", h.name),
                                null,
                                new String[] {"Passphrase"},
                                new boolean[] {true});
                if (a == null) {
                    cancelled = true;
                    throw new JSchException("Annullato");
                }
                pass = a[0].getBytes(StandardCharsets.UTF_8);
            }
            k.dispose();
            j.addIdentity(h.name, h.key.getBytes(StandardCharsets.UTF_8), null, pass);
        }
        j.setHostKeyRepository(
                new Keys() {
                    public int check(String host, byte[] key) {
                        String now = fingerprint(key), known = ui.known(label);
                        return now.equals(known) || ui.trust(label, known, now) ? OK : NOT_INCLUDED;
                    }
                });
        Session s = j.getSession(h.user, h.host, h.port);
        synchronized (this) {
            sessions.add(s);
        }
        s.setConfig("StrictHostKeyChecking", "yes");
        s.setConfig(
                "PreferredAuthentications",
                h.key != null
                        ? "publickey,keyboard-interactive,password"
                        : "password,keyboard-interactive");
        s.setConfig("MaxAuthTries", "4");
        old(s, h.legacy);
        if (h.password != null) s.setPassword(h.password);
        s.setUserInfo(new Info(h, target, who));
        s.setServerAliveInterval(20000);
        s.setServerAliveCountMax(4);
        if (route != null) s.setProxy(new Through(route));
        else
            s.setProxy(
                    new Direct(null) {
                        @Override
                        public void connect(SocketFactory f, String host, int port, int timeout)
                                throws Exception {
                            d =
                                    way.dial(
                                            h.host,
                                            h.port,
                                            () -> {
                                                String k = ui.known(label);
                                                return k != null
                                                        && k.equals(look(h.host, h.port, h.legacy));
                                            });
                        }
                    });
        s.connect(90000);
        return s;
    }

    private final class Info implements UserInfo, UIKeyboardInteractive {
        final Hop h;
        final String target, who;
        String typed;
        boolean savedUsed;

        Info(Hop h, String target, String who) {
            this.h = h;
            this.target = target;
            this.who = who;
        }

        public String getPassphrase() {
            return h.passphrase;
        }

        public String getPassword() {
            return typed;
        }

        public boolean promptPassword(String m) {
            String[] a =
                    cancelled
                            ? null
                            : ui.ask(
                                    T.r("Password per {0}", target),
                                    who,
                                    new String[] {T.r("Password")},
                                    new boolean[] {true});
            if (a == null) {
                cancelled = true;
                return false;
            }
            typed = a[0];
            return true;
        }

        public boolean promptPassphrase(String m) {
            return false;
        }

        public boolean promptYesNo(String m) {
            return false;
        }

        public void showMessage(String m) {}

        public String[] promptKeyboardInteractive(
                String d, String name, String text, String[] prompt, boolean[] echo) {
            if (prompt.length == 0) return new String[0];
            if (prompt.length == 1
                    && h.password != null
                    && !savedUsed
                    && prompt[0].toLowerCase(Locale.ROOT).matches("(?s).*(pass|kennwort).*")) {
                savedUsed = true;
                return new String[] {h.password};
            }
            boolean[] secret = new boolean[echo.length];
            String[] labels = new String[prompt.length];
            for (int i = 0; i < echo.length; i++) {
                secret[i] = !echo[i];
                labels[i] = prompt[i].replaceAll(":\\s*$", "");
            }
            String[] a =
                    cancelled
                            ? null
                            : ui.ask(
                                    T.r("Il server {0} chiede:", target),
                                    who + "\n\n" + asked(name, text),
                                    labels,
                                    secret);
            if (a == null) cancelled = true;
            return a;
        }
    }

    /**
     * The server writes the questions: title and notice always come from Plancia, so it can't pass itself off as the
     * app and ask for the master password.
     */
    static String asked(String name, String text) {
        StringBuilder o =
                new StringBuilder(
                        T.r(
                                "Questa domanda viene dal server, non da Plancia: non scrivere mai qui la password principale."));
        for (String x : new String[] {name, text}) {
            String t = x == null ? "" : x.replaceAll("[\\p{Cc}\\p{Cf}&&[^\n]]", "").trim();
            if (!t.isEmpty())
                o.append(o.indexOf("\n\n") < 0 ? "\n\n" : "\n")
                        .append(t, 0, Math.min(1000, t.length()));
        }
        return o.toString();
    }

    /** Carries the connection inside that of the bridge server, without opening ports on the phone. */
    private static final class Through implements Proxy {
        final Session route;
        ChannelDirectTCPIP c;
        InputStream in;
        OutputStream out;

        Through(Session v) {
            route = v;
        }

        public void connect(SocketFactory f, String host, int port, int timeout) throws Exception {
            c = (ChannelDirectTCPIP) route.openChannel("direct-tcpip");
            c.setHost(host);
            c.setPort(port);
            in = c.getInputStream();
            out = c.getOutputStream();
            c.connect(20000);
        }

        public InputStream getInputStream() {
            return in;
        }

        public OutputStream getOutputStream() {
            return out;
        }

        public Socket getSocket() {
            return null;
        }

        public void close() {
            if (c != null) c.disconnect();
        }
    }

    /**
     * Keys and size are sent from a thread of their own, in order: Android forbids network access from the interface
     * thread.
     */
    private final java.util.concurrent.ExecutorService hand =
            java.util.concurrent.Executors.newSingleThreadExecutor();

    private void later(Runnable r) {
        try {
            hand.execute(r);
        } catch (java.util.concurrent.RejectedExecutionException e) {
            /* closed in the meantime */
        }
    }

    public void write(String s) {
        OutputStream o = out;
        if (o != null && !closed)
            later(() -> {
                try {
                    o.write(s.getBytes(StandardCharsets.UTF_8));
                    o.flush();
                } catch (IOException e) {
                    close();
                }
            });
    }

    public void resize(int cols, int rows) {
        Channel s = shell;
        if (s == null || closed || cols < 2 || rows < 1) return;
        later(() -> {
            if (s instanceof ChannelShell) ((ChannelShell) s).setPtySize(cols, rows, 0, 0);
            else ((ChannelExec) s).setPtySize(cols, rows, 0, 0);
        });
    }

    public void close() {
        closed = true;
        hand.shutdown();
        List<Session> l;
        synchronized (this) {
            l = new ArrayList<>(sessions);
        }
        Collections.reverse(l);
        Channel sh = shell;
        if (sh != null) sh.disconnect();
        for (Session s : l) s.disconnect();
        way.close();
    }

    private String explain(Exception e, List<Hop> hops) {
        StringBuilder all = new StringBuilder();
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof Way.Trouble) return t.getMessage();
            all.append(t.getClass().getSimpleName())
                    .append(' ')
                    .append(t.getMessage())
                    .append('\n');
        }
        String m = all.toString(),
                where = hops.get(Math.max(0, Math.min(sessions.size(), hops.size()) - 1)).host;
        if (cancelled || m.contains("Annullato") || m.contains("Auth cancel"))
            return T.r("Annullato");
        if (m.contains("reject HostKey") || m.contains("UnknownHostKey"))
            return T.r("Identità di {0} non accettata", where);
        if (m.contains("Algorithm negotiation fail"))
            return T.r(
                    "{0} usa solo cifrature superate. Se è un apparato vecchio, attiva \"Permetti cifrature vecchie\" nella sessione",
                    where);
        if (m.contains("Auth fail") || m.contains("Too many authentication"))
            return T.r("Accesso rifiutato da {0}: controlla utente, password o chiave", where);
        if (m.contains("Timeout")
                || m.contains("ETIMEDOUT")
                || m.contains("EHOSTUNREACH")
                || m.contains("ENETUNREACH")
                || m.contains("timed out")
                || m.contains("unreachable")
                || m.contains("timeout"))
            return T.r("{0} non risponde: controlla rete o VPN", where);
        if (m.contains("ConnectException") || m.contains("refused"))
            return T.r("{0} rifiuta la connessione: servizio spento o porta sbagliata", where);
        return T.r("Connessione interrotta")
                + (e.getMessage() == null ? "" : ": " + e.getMessage());
    }
}
