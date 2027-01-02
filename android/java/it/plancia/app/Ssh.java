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

        /** The user's certificate for `key`, as it is in the vault, and the key's name. */
        public String certificate, keyName;

        /** The certificate comes from a step-ca: `key` alone opens nothing. */
        public boolean stepCa;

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

        /** The certificates that count for this server, its own and the user's. null = neither. */
        default Certs certs(Hop h) {
            return null;
        }
    }

    /**
     * The user's certificate, already checked: only `why` = there is one, but it can't be used. `refused` = what to say
     * if the server doesn't want it.
     */
    public static final class Cert {
        public String type, refused, why;
        public byte[] blob;
    }

    /** What the engine and the vault say about certificates, for one server. */
    public interface Certs {
        /** Can a CA answer for it? Only then is it asked for a certificate: it could show another key than usual. */
        boolean asks();

        /** Why a CA that covers this address doesn't count here, or null. */
        String unsure();

        /** What is wrong with a server's certificate; null = nothing, and it vouches for exactly this key. */
        String odd(byte[] certificate, byte[] key);

        /** The certificate is valid. There can still be something to confirm. */
        boolean vouched(String known, String now);

        /** Like `Ui.trust`, for a plain key. `odd` = what was wrong with the certificate the server sent before. */
        boolean trust(String known, String now, String odd);

        /** To do without the VPN: there is no fingerprint, but it already had a valid certificate. */
        boolean before();

        /** Then this one has to be valid too, and not that of a server saved elsewhere. */
        boolean same(byte[] certificate, byte[] key);

        /** The user's certificate for this public key, or null. */
        Cert own(byte[] key);

        /**
         * Gets one from the key's step-ca, for as long as the questions take: afterwards `own` has it. `who` = the session,
         * to show in the questions.
         */
        default void issue(String who, byte[] key, java.util.function.BooleanSupplier closed)
                throws IOException {}

        /** The server doesn't want it: the next connection gets another one. */
        default void refused() {}
    }

    /**
     * When a server is asked for a certificate. FIRST: a CA covers it. LAST: no CA does, so the key is that of always; only
     * a server that has nothing else shows a certificate, and then the key inside counts like any other. NEVER: a CA covers
     * it, but the certificate wasn't valid.
     */
    private enum Ask {
        FIRST,
        LAST,
        NEVER
    }

    /** Experimental post-quantum methods, from the advanced settings. The established ones are always on. */
    public static volatile boolean pqc;

    private static final String ML = "mlkem768x25519-sha256",
            SN = "sntrup761x25519-sha512",
            CERT = "-cert-v01@openssh.com";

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
        // JSch would ask every server for a certificate first: see `Ask`.
        JSch.setConfig(
                "server_host_key",
                JSch.getConfig("server_host_key").replaceAll("[^,]*" + CERT + ",", ""));
        // One attempt for an RSA certificate, not two: every refusal brings the server's limit closer.
        JSch.setConfig(
                "PubkeyAcceptedAlgorithms",
                JSch.getConfig("PubkeyAcceptedAlgorithms")
                        .replace("rsa-sha2-256" + CERT + ",", ""));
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

    /** The public part of a key, as SSH sends it. null = the passphrase is missing or wrong. */
    public static byte[] publicKey(String key, String passphrase) throws JSchException {
        KeyPair k = KeyPair.load(new JSch(), key.getBytes(StandardCharsets.UTF_8), null);
        try {
            byte[] pass = passphrase == null ? null : passphrase.getBytes(StandardCharsets.UTF_8);
            return k.isEncrypted() && !k.decrypt(pass) ? null : k.getPublicKeyBlob();
        } finally {
            k.dispose();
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
     * password. With `c` a certificate counts instead, and null = it isn't valid.
     */
    private static String look(Hop h, Certs c) throws Exception {
        final String[] seen = {null};
        Way.Duct d = Way.tcp(h.host, h.port, 1500);
        final Tap tap = new Tap(new Direct(d));
        JSch j = new JSch();
        j.setHostKeyRepository(
                new Keys() {
                    public int check(String host, byte[] key) {
                        if (c == null || tap.cert != null && c.same(tap.cert, key))
                            seen[0] = fingerprint(key);
                        return NOT_INCLUDED;
                    }
                });
        Session s = j.getSession("plancia", h.host, h.port);
        s.setConfig("StrictHostKeyChecking", "yes");
        old(s, h.legacy, c != null ? Ask.FIRST : Ask.LAST);
        s.setProxy(tap);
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
     * Reads along while the keys are exchanged, which is still in the clear, and keeps the server's certificate: JSch
     * looks at it but doesn't hand it out. Nothing depends on this for safety: whoever judges it checks that it is that
     * of the key JSch checked.
     */
    private static final class Tap implements Proxy {
        final Proxy to;
        volatile byte[] cert;

        Tap(Proxy to) {
            this.to = to;
        }

        public void connect(SocketFactory f, String host, int port, int timeout) throws Exception {
            to.connect(f, host, port, timeout);
        }

        public InputStream getInputStream() {
            return new FilterInputStream(to.getInputStream()) {
                private byte[] b = new byte[1 << 17];
                private int n, from;
                private boolean greeted;

                @Override
                public int read() throws IOException {
                    byte[] one = new byte[1];
                    return read(one, 0, 1) < 0 ? -1 : one[0] & 255;
                }

                @Override
                public int read(byte[] to, int off, int len) throws IOException {
                    int got = in.read(to, off, len);
                    if (got > 0 && b != null) {
                        if (got > b.length - n) b = null;
                        else {
                            System.arraycopy(to, off, b, n, got);
                            n += got;
                            look();
                        }
                    }
                    return got;
                }

                private void look() {
                    while (b != null && !greeted) {
                        int end = from;
                        while (end < n && b[end] != '\n') end++;
                        if (end == n) return;
                        greeted =
                                new String(b, from, end - from, StandardCharsets.ISO_8859_1)
                                        .startsWith("SSH-");
                        from = end + 1;
                    }
                    // Length, padding, message.
                    while (b != null && n - from >= 6) {
                        ByteBuffer p = ByteBuffer.wrap(b, from, n - from);
                        int len = p.getInt();
                        if (len < 2 || len > b.length) {
                            b = null;
                            return;
                        }
                        if (len > p.remaining()) return;
                        p.limit(p.position() + len).position(p.position() + 1);
                        int what = p.get();
                        // The two answers with the server's key, then NEWKEYS: from there on it is
                        // encrypted.
                        if (what == 31 || what == 33) {
                            byte[] key = piece(p);
                            byte[] type = key == null ? null : piece(ByteBuffer.wrap(key));
                            if (type != null
                                    && new String(type, StandardCharsets.ISO_8859_1).endsWith(CERT))
                                cert = key;
                        }
                        from += 4 + len;
                        if (what == 21) b = null;
                    }
                }

                private byte[] piece(ByteBuffer p) {
                    int len = p.remaining() < 4 ? -1 : p.getInt();
                    if (len < 0 || len > p.remaining()) return null;
                    byte[] x = new byte[len];
                    p.get(x);
                    return x;
                }
            };
        }

        public OutputStream getOutputStream() {
            return to.getOutputStream();
        }

        public Socket getSocket() {
            return to.getSocket();
        }

        public void close() {
            to.close();
        }
    }

    /**
     * A key with its certificate or, tried right after that one, the plain key: if JSch gets as far as the second, the
     * server refused the first.
     */
    private static final class Own implements com.jcraft.jsch.Identity {
        final KeyPair k;
        final Cert cert;
        final Info info;

        Own(KeyPair k, Cert cert, Info info) {
            this.k = k;
            this.cert = cert;
            this.info = info;
        }

        public String getName() {
            return info.h.name;
        }

        public String getAlgName() {
            if (cert != null) {
                // JSch looks at the key earlier too, and with old servers it goes through the keys
                // twice: only what it sends after this counts.
                info.shown = false;
                return cert.type;
            }
            info.signed = false;
            // No server knows the plain key, and a password asked now could get the provisioner's.
            if (info.h.stepCa && info.shown) throw new Stop("Auth fail");
            return k.getKeyTypeString();
        }

        public byte[] getPublicKeyBlob() {
            if (cert == null) return info.h.stepCa ? null : k.getPublicKeyBlob();
            info.shown = true;
            return cert.blob;
        }

        public byte[] getSignature(byte[] data) {
            return k.getSignature(data);
        }

        @Override
        public byte[] getSignature(byte[] data, String alg) {
            if (cert != null) info.signed = true;
            return k.getSignature(data, alg.replace(CERT, ""));
        }

        public boolean setPassphrase(byte[] p) {
            return true;
        }

        public boolean isEncrypted() {
            return false;
        }

        public void clear() {}
    }

    /** Leaves JSch from inside, before anything more is sent. JSch tells the server what `toString` says. */
    private static final class Stop extends RuntimeException {
        Stop(String m) {
            super(m, null, false, false);
        }

        @Override
        public String toString() {
            return "";
        }
    }

    private static final String NEEDED = "certificate";

    /**
     * Normally no SHA-1. With "legacy" the outdated methods come last: they are used only if the device knows nothing
     * better.
     */
    private static void old(Session s, boolean legacy, Ask certs) {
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
                        {"PubkeyAcceptedAlgorithms", "ssh-rsa" + CERT + ",ssh-rsa"},
                        {"cipher.s2c", "aes256-cbc,aes192-cbc,aes128-cbc,3des-cbc"},
                        {"cipher.c2s", "aes256-cbc,aes192-cbc,aes128-cbc,3des-cbc"}
                    }) s.setConfig(x[0], s.getConfig(x[0]) + "," + x[1]);
        if (certs != Ask.NEVER) {
            String plain = s.getConfig("server_host_key"),
                    signed = plain.replace(",", CERT + ",") + CERT;
            s.setConfig(
                    "server_host_key",
                    certs == Ask.FIRST ? signed + "," + plain : plain + "," + signed);
            // JSch knows no CAs: it hands us the key inside, and the engine judges the certificate.
            s.setConfig("host_certificate_to_key_fallback", "yes");
        }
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
        final Certs c = ui.certs(h);
        byte[] pass = h.passphrase == null ? null : h.passphrase.getBytes(StandardCharsets.UTF_8);
        KeyPair k = null;
        if (h.key != null) {
            k = KeyPair.load(new JSch(), h.key.getBytes(StandardCharsets.UTF_8), null);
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
                if (!k.decrypt(pass)) throw new JSchException("Incorrect passphrase provided.");
            }
        }
        final String[] odd = {null}, yes = {null};
        Ask certs = c != null && c.asks() ? Ask.FIRST : Ask.LAST;
        try {
            while (true) {
                try {
                    return attempt(h, route, label, target, who, c, k, pass, certs, odd, yes);
                } catch (Exception e) {
                    if (closed) throw e;
                    // The server is there and it is the right one: only now is it worth asking for a
                    // password, and with the connection closed, because servers don't wait long for a
                    // sign-in.
                    if (e instanceof Stop && NEEDED.equals(e.getMessage()))
                        c.issue(who, k.getPublicKeyBlob(), () -> closed);
                    // A certificate that isn't valid: once more without asking for one, so that the
                    // server shows the same key as always.
                    else if (certs == Ask.FIRST && odd[0] != null) certs = Ask.NEVER;
                    else throw e;
                }
                synchronized (this) {
                    sessions.remove(sessions.size() - 1);
                }
            }
        } finally {
            if (k != null) k.dispose();
        }
    }

    private Session attempt(
            final Hop h,
            Session route,
            final String label,
            String target,
            String who,
            final Certs c,
            final KeyPair k,
            byte[] pass,
            Ask certs,
            final String[] odd,
            final String[] yes)
            throws Exception {
        final JSch j = new JSch();
        final Info info = new Info(h, target, who);
        final boolean own = k != null && (h.certificate != null || h.stepCa);
        if (k != null && !own)
            j.addIdentity(h.name, h.key.getBytes(StandardCharsets.UTF_8), null, pass);
        Proxy road =
                route != null
                        ? new Through(route)
                        : new Direct(null) {
                            @Override
                            public void connect(SocketFactory f, String host, int port, int timeout)
                                    throws Exception {
                                d = dial(h, label, c);
                            }
                        };
        final Tap tap = certs == Ask.FIRST ? new Tap(road) : null;
        final boolean[] seen = {false};
        j.setHostKeyRepository(
                new Keys() {
                    public int check(String host, byte[] key) {
                        seen[0] = true;
                        String now = fingerprint(key), known = ui.known(label);
                        boolean ok;
                        // Already accepted a moment ago, before getting the user's certificate.
                        if (now.equals(yes[0])) ok = true;
                        else if (tap != null && tap.cert != null) {
                            odd[0] = c.odd(tap.cert, key);
                            ok = odd[0] == null && c.vouched(known, now);
                        } else
                            ok =
                                    now.equals(known)
                                            || (c == null
                                                    ? ui.trust(label, known, now)
                                                    : c.trust(known, now, odd[0]));
                        // Only now: the certificate may have expired while the VPN started or a
                        // question waited.
                        if (ok) yes[0] = now;
                        if (ok && own) info.identify(j, c, k);
                        return ok ? OK : NOT_INCLUDED;
                    }
                });
        Session s = j.getSession(h.user, h.host, h.port);
        synchronized (this) {
            sessions.add(s);
        }
        if (closed) throw new JSchException("Annullato");
        s.setConfig("StrictHostKeyChecking", "yes");
        s.setConfig(
                "PreferredAuthentications",
                h.key != null
                        ? "publickey,keyboard-interactive,password"
                        : "password,keyboard-interactive");
        s.setConfig("MaxAuthTries", "4");
        old(s, h.legacy, certs);
        // With a step-ca only after the certificate: see `Info`.
        if (h.password != null && !h.stepCa) s.setPassword(h.password);
        s.setUserInfo(info);
        s.setServerAliveInterval(20000);
        s.setServerAliveCountMax(4);
        s.setProxy(tap != null ? tap : road);
        try {
            s.connect(90000);
        } catch (Exception e) {
            String at = h.host + ":" + h.port;
            // A user's certificate, or one that can't be read: JSch stops before asking.
            if (tap != null && tap.cert != null && !seen[0])
                odd[0] = T.r("non rispetta le regole di OpenSSH");
            if (e instanceof JSchAlgoNegoFailException
                    && "server_host_key".equals(((JSchAlgoNegoFailException) e).getAlgorithmName())
                    && onlyCertificates(((JSchAlgoNegoFailException) e).getServerProposal()))
                throw new Way.Trouble(
                        odd[0] != null
                                ? T.r("Il certificato di {0} non è valido: {1}", at, odd[0])
                                // "Add its CA" would be the wrong advice: there is one.
                                : c != null && c.unsure() != null
                                        ? c.unsure()
                                        : T.r(
                                                "{0} si presenta solo con un certificato: aggiungi la sua CA nelle impostazioni, in \"CA dei server\"",
                                                at));
            if (!closed && !cancelled && info.why() != null && refused(words(e))) {
                if (h.stepCa) c.refused();
                throw new Way.Trouble(T.r("Accesso rifiutato da {0}. {1}", at, info.why()));
            }
            throw e;
        }
        return s;
    }

    private Way.Duct dial(Hop h, String label, Certs c) throws IOException {
        return way.dial(
                h.host,
                h.port,
                () -> {
                    String known = ui.known(label);
                    return known != null
                            ? known.equals(look(h, null))
                            : c != null && c.before() && look(h, c) != null;
                });
    }

    /** The server has no plain key to show. The certificates with ML-DSA have shorter names than the others. */
    static boolean onlyCertificates(String theirs) {
        for (String x : theirs.split(","))
            if (!x.contains("-cert-v01@") && !x.endsWith("-cert")) return false;
        return true;
    }

    private static boolean refused(String words) {
        return words.contains("Auth fail") || words.contains("Too many authentication");
    }

    final class Info implements UserInfo, UIKeyboardInteractive {
        final Hop h;
        final String target, who;
        String typed;
        boolean savedUsed;

        /** The user's certificate, and whether the server let it sign and then didn't refuse it. */
        Cert given;

        volatile boolean signed;

        /** Has the server been asked whether it accepts it? */
        volatile boolean shown;

        Info(Hop h, String target, String who) {
            this.h = h;
            this.target = target;
            this.who = who;
        }

        /** The key's certificate first, then the key alone. */
        void identify(JSch j, Certs c, KeyPair k) {
            given = c.own(k.getPublicKeyBlob());
            if (given == null && h.stepCa) throw new Stop(NEEDED);
            try {
                if (given != null && given.why == null)
                    j.addIdentity(new Own(k, given, this), null);
                j.addIdentity(new Own(k, null, this), null);
            } catch (JSchException e) {
                throw new IllegalStateException(e);
            }
        }

        /** Why a certificate didn't open the door, or null. */
        String why() {
            return given == null || signed ? null : given.why != null ? given.why : given.refused;
        }

        String who() {
            if (why() != null) return why() + "\n\n" + who;
            return !h.stepCa
                    ? who
                    : who
                            + "\n\n"
                            + T.r(
                                    "Il certificato non basta: il server chiede altro. Non scrivere qui la password del provisioner.");
        }

        /** Without the certificate a step-ca session has nothing else to offer. */
        void afterTheCertificate() {
            if (h.stepCa && !signed) throw new Stop("Auth fail");
        }

        public String getPassphrase() {
            return h.passphrase;
        }

        public String getPassword() {
            return typed;
        }

        public boolean promptPassword(String m) {
            afterTheCertificate();
            if (h.stepCa && h.password != null && !savedUsed) {
                savedUsed = true;
                typed = h.password;
                return true;
            }
            String[] a =
                    cancelled
                            ? null
                            : ui.ask(
                                    T.r("Password per {0}", target),
                                    who(),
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
            afterTheCertificate();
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
                                    who() + "\n\n" + asked(name, text),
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

    /** The error and its causes, to look for what happened. */
    private static String words(Exception e) {
        StringBuilder all = new StringBuilder();
        for (Throwable t = e; t != null; t = t.getCause())
            all.append(t.getClass().getSimpleName())
                    .append(' ')
                    .append(t.getMessage())
                    .append('\n');
        return all.toString();
    }

    private String explain(Exception e, List<Hop> hops) {
        for (Throwable t = e; t != null; t = t.getCause())
            if (t instanceof Way.Trouble) return t.getMessage();
        String m = words(e),
                where = hops.get(Math.max(0, Math.min(sessions.size(), hops.size()) - 1)).host;
        if (cancelled || m.contains("Annullato") || m.contains("Auth cancel"))
            return T.r("Annullato");
        if (m.contains("reject HostKey") || m.contains("UnknownHostKey"))
            return T.r("Identità di {0} non accettata", where);
        if (m.contains("Algorithm negotiation fail"))
            return T.r(
                    "{0} usa solo cifrature superate. Se è un apparato vecchio, attiva \"Permetti cifrature vecchie\" nella sessione",
                    where);
        if (refused(m))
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
