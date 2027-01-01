package it.plancia.app;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;

/**
 * VPNs inside the app, WireGuard, OpenVPN and Headscale: they turn on when needed and off when nobody uses them any
 * more. The rest of the phone doesn't go through here.
 */
public final class Vpn {
    /**
     * A running VPN is valid only for the same profile with the same user: two customers can have the same
     * configuration and different sign-ins.
     */
    public static final class Profile {
        public String id = "", name = "", conf = "", user = "", password = "";
        public boolean wireguard, headscale, always, dns;

        /** As it was when the connection started: afterwards the phone may have gone over to another vault. */
        final String place = home;

        final int round = Vpn.round;

        /** Headscale: is the page on its own server? */
        public java.util.function.Predicate<String> own = u -> false;

        String key() {
            return wireguard || headscale
                    ? conf
                    : String.join(
                            "\0",
                            id,
                            conf,
                            user == null ? "" : user,
                            password == null ? "" : password);
        }
    }

    /**
     * The engine (android/vpn/main.go), put by the system among the app's libraries: only from there does Android allow
     * it to be started.
     */
    public static volatile String program = "";

    /** The official OpenVPN program, started by the engine, and the private folder they talk through. */
    public static volatile String openvpn = "", dir = "";

    /**
     * Headscale's engine (headscale/main.go) and the folder that stays: this phone's encrypted identity is there. Each
     * vault has its own.
     */
    public static volatile String mesh = "", home = "";

    /** "address=" and "dns=" lines of the current network: on Android a program can't read them by itself. */
    public static volatile Callable<String> network = () -> "";

    /** Opens the page where the device is approved. */
    public static volatile java.util.function.Consumer<String> browse = u -> {};

    /** How long it stays on after the last use. */
    public static volatile int linger = 30;

    private static final Map<String, Vpn> LIVE = new HashMap<>();

    /** Changes when all are turned off: whoever was still starting one must not leave it on. */
    private static volatile int round;

    /** One start at a time per profile; the other VPNs don't wait for whoever is typing a password. */
    private static final Map<String, Turn> TURN = new HashMap<>();

    private static final class Turn {
        int waiting;
    }

    private static final Set<Process> ALL = Collections.synchronizedSet(new HashSet<>());
    private static final ScheduledExecutorService LATER =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "vpn");
                t.setDaemon(true);
                return t;
            });

    private final Profile p;
    private final Process engine;
    private final OutputStream life;
    private final String token;
    private final int port;
    private final boolean dns;
    private final String key;
    private int uses, turn;

    static boolean up(Profile p) {
        synchronized (LIVE) {
            Vpn v = LIVE.get(p.key());
            return v != null && v.engine.isAlive();
        }
    }

    private static Vpn use(Profile p) {
        synchronized (LIVE) {
            Vpn v = LIVE.get(p.key());
            if (v == null || !v.engine.isAlive()) return null;
            v.uses++;
            v.turn++;
            return v;
        }
    }

    static Vpn acquire(Profile p, Ssh.Ui ui) throws IOException {
        if (p.round != round) throw new Way.Trouble(T.r("Annullato"));
        String k = p.key();
        Turn t;
        synchronized (TURN) {
            t = TURN.computeIfAbsent(k, x -> new Turn());
            t.waiting++;
        }
        try {
            synchronized (t) {
                Vpn v = use(p);
                if (v != null) return v;
                v = new Vpn(p, ui);
                synchronized (LIVE) {
                    if (p.round == round) {
                        v.uses = 1;
                        LIVE.put(k, v);
                        return v;
                    }
                }
                v.engine.destroy();
                throw new Way.Trouble(T.r("Annullato"));
            }
        } finally {
            synchronized (TURN) {
                if (--t.waiting == 0) TURN.remove(k);
            }
        }
    }

    void release() {
        int now;
        synchronized (LIVE) {
            if (--uses > 0) return;
            now = turn;
        }
        LATER.schedule(
                () -> {
                    synchronized (LIVE) {
                        if (uses > 0 || turn != now) return;
                        LIVE.remove(key, this);
                    }
                    engine.destroy();
                },
                linger,
                TimeUnit.SECONDS);
    }

    /** The phone moved to another network: the running Headscale engines are told. */
    public static void changed() {
        LATER.execute(() -> {
            List<Vpn> l;
            synchronized (LIVE) {
                l = new ArrayList<>(LIVE.values());
            }
            for (Vpn v : l)
                if (v.p.headscale)
                    try {
                        v.life.write((network.call() + "\n").getBytes(StandardCharsets.UTF_8));
                        v.life.flush();
                    } catch (Exception e) {
                        /* turned off in the meantime */
                    }
        });
    }

    /** Is anyone using one, or about to? */
    static boolean busy() {
        synchronized (TURN) {
            if (!TURN.isEmpty()) return true;
        }
        synchronized (LIVE) {
            for (Vpn v : LIVE.values()) if (v.uses > 0) return true;
            return false;
        }
    }

    static void stopAll() {
        synchronized (LIVE) {
            round++;
            LIVE.clear();
        }
        synchronized (ALL) {
            for (Process x : ALL) x.destroy();
            ALL.clear();
        }
    }

    private static Way.Trouble bad(Profile p, String why) {
        return new Way.Trouble(T.r("VPN {0}: {1}", p.name, why));
    }

    private static String b64(String s) {
        return Base64.getEncoder().encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }

    private static String text(String s) {
        return new String(Base64.getDecoder().decode(s), StandardCharsets.UTF_8);
    }

    /** Empty folders left behind if the system killed the app with a VPN on. */
    public static void clean() {
        java.io.File[] l = new java.io.File(dir).listFiles((d, n) -> n.startsWith("ovpn-"));
        if (l != null) for (java.io.File f : l) f.delete();
    }

    /** Address of a name, IPv4 if there is one; null if it can't be found. */
    private static String address(String name) {
        InetAddress a = null;
        try {
            for (InetAddress x : InetAddress.getAllByName(name.replaceAll("^\\[|\\]$", "")))
                if (a == null || a instanceof Inet6Address && x instanceof Inet4Address) a = x;
        } catch (UnknownHostException e) {
            return null;
        }
        String n = a.getHostAddress();
        int z = n.indexOf('%');
        return z > 0 ? n.substring(0, z) : n;
    }

    private static final java.util.regex.Pattern FAR =
            java.util.regex.Pattern.compile(
                    "^\\s*(remote|http-proxy|socks-proxy)\\s+\"?([^\\s\"]+)\"?(.*)$");

    /**
     * OpenVPN profile with addresses in place of names. A server that can't be found is skipped, if there are others.
     */
    private static String resolved(Profile p) throws IOException {
        StringBuilder o = new StringBuilder();
        String in = null;
        int found = 0, lost = 0;
        for (String l : p.conf.split("\n", -1)) {
            String t = l.trim();
            if (in != null) {
                if (t.equals("</" + in + ">")) in = null;
            } else if (t.startsWith("<") && t.endsWith(">") && !t.contains("connection>"))
                in = t.substring(1, t.length() - 1);
            java.util.regex.Matcher m = in == null ? FAR.matcher(l) : null;
            if (m != null && m.matches()) {
                boolean r = m.group(1).equals("remote");
                String a = address(m.group(2));
                if (a == null && !r) throw bad(p, T.r("nome del server non trovato"));
                if (r) {
                    if (a == null) {
                        lost++;
                        a = "0.0.0.0";
                    } else found++;
                }
                l = m.group(1) + " " + a + m.group(3);
                if (r && a.equals("0.0.0.0") && !p.conf.contains("<connection>")) continue;
            }
            o.append(l).append('\n');
        }
        if (found == 0 && lost > 0) throw bad(p, T.r("nome del server non trovato"));
        return o.toString();
    }

    /** Answers OpenVPN's questions until it is connected. Returns the "porta …" (port) line. */
    private String login(Ssh.Ui ui, BufferedReader in) throws IOException {
        for (String l; (l = in.readLine()) != null; ) {
            String[] w = l.split(" ");
            if (w[0].equals("porta")) return l;
            if (w[0].equals("chiedi")) {
                String title = T.r("Accesso alla VPN {0}", p.name), text = null;
                List<String> f = new ArrayList<>();
                List<Boolean> hide = new ArrayList<>();
                if (w[1].equals("chiave")) {
                    title = T.r("VPN {0}: password della chiave", p.name);
                    f.add(T.r("Password"));
                    hide.add(true);
                } else if (w[1].equals("codice")) {
                    text = w.length > 3 ? text(w[3]) : null;
                    f.add(T.r("Risposta"));
                    hide.add(false);
                } else
                    for (char c : w[2].toCharArray()) {
                        f.add(
                                c == 'u'
                                        ? T.r("Utente")
                                        : c == 'p'
                                                ? T.r("Password")
                                                : w.length > 3 ? text(w[3]) : T.r("Risposta"));
                        hide.add(c == 'p');
                    }
                boolean[] h = new boolean[f.size()];
                for (int i = 0; i < h.length; i++) h[i] = hide.get(i);
                String[] a = ui.ask(title, text, f.toArray(new String[0]), h);
                StringBuilder r = new StringBuilder(a == null ? "annulla" : "ecco");
                if (a != null) for (String x : a) r.append(" =").append(b64(x == null ? "" : x));
                life.write(r.append('\n').toString().getBytes(StandardCharsets.UTF_8));
                life.flush();
                continue;
            }
            if (!w[0].equals("errore") || w.length < 2) continue;
            String more = w.length > 2 ? text(w[2]) : "";
            switch (w[1]) {
                case "annullato":
                    throw new Way.Trouble(T.r("Annullato"));
                case "accesso":
                    throw bad(p, T.r("utente o password errati"));
                case "chiave":
                    throw bad(p, T.r("password della chiave errata"));
                case "tempo":
                    throw bad(p, T.r("il server OpenVPN non risponde"));
                case "tap":
                    throw bad(p, T.r("il profilo usa TAP, che sul telefono non funziona"));
                case "profilo":
                    throw bad(
                            p,
                            T.r("OpenVPN rifiuta il profilo")
                                    + (more.isEmpty() ? "" : ": " + more));
                case "configurazione":
                    throw bad(p, T.r("configurazione rifiutata"));
                default:
                    throw bad(p, T.r("si è chiusa da sola"));
            }
        }
        throw bad(p, T.r("si è chiusa da sola"));
    }

    /**
     * Headscale: waits for the phone to be approved, if it is new, and connected. Returns the "porta …" (port) line.
     */
    private String join(Ssh.Ui ui, BufferedReader in) throws IOException {
        boolean[] late = {false, false};
        ScheduledFuture<?> g =
                LATER.schedule(
                        () -> {
                            late[0] = true;
                            engine.destroy();
                        },
                        45,
                        TimeUnit.SECONDS);
        try {
            for (String l; (l = in.readLine()) != null; ) {
                String[] w = l.split(" ");
                if (w[0].equals("porta")) return l;
                if (w[0].equals("attesa") || w[0].equals("accesso")) {
                    late[1] = true;
                    g.cancel(false);
                    g =
                            LATER.schedule(
                                    () -> {
                                        late[0] = true;
                                        engine.destroy();
                                    },
                                    600,
                                    TimeUnit.SECONDS);
                    if (w.length > 1
                            && w[1].matches("https?://.+")
                            && allowed(ui, w[1])
                            && p.round == round) browse.accept(w[1]);
                }
                if (w[0].equals("errore") && w.length > 1)
                    throw bad(
                            p,
                            w[1].equals("rifiutato")
                                    ? T.r(
                                            "il server Headscale rifiuta l'accesso: {0}",
                                            w.length > 2 ? text(w[2]) : "")
                                    : w[1].equals("configurazione")
                                            ? T.r("configurazione rifiutata")
                                            : w[1].equals("scaduto")
                                                    ? T.r(
                                                            "questo dispositivo è stato tolto dalla rete o è scaduto: riaccendi la VPN per approvarlo di nuovo")
                                                    : T.r("non parte"));
            }
        } catch (Way.Trouble e) {
            throw e;
        } catch (IOException e) {
            /* closed by us: explained just below */
        } finally {
            g.cancel(false);
        }
        throw bad(
                p,
                !late[0]
                        ? T.r("si è chiusa da sola")
                        : late[1]
                                ? T.r("il dispositivo non è stato approvato in tempo: riprova")
                                : T.r("il server Headscale non risponde"));
    }

    /** The server chooses the address: it opens by itself only if it is its own, otherwise the user decides. */
    private boolean allowed(Ssh.Ui ui, String page) {
        return p.own.test(page)
                || ui != null
                        && ui.ask(
                                        T.r("Aprire questa pagina?"),
                                        T.r(
                                                "Per approvare questo dispositivo la VPN {0} rimanda a un altro indirizzo:\n\n{1}\n\nAprila solo se lo riconosci.",
                                                p.name, page),
                                        new String[0],
                                        new boolean[0])
                                != null;
    }

    private Vpn(Profile p, Ssh.Ui ui) throws IOException {
        this.p = p;
        key = p.key();
        byte[] k = new byte[24];
        new SecureRandom().nextBytes(k);
        StringBuilder t = new StringBuilder();
        for (byte b : k) t.append(String.format("%02x", b));
        token = t.toString();
        // The engine can't resolve names on Android: it is given the address straight away.
        StringBuilder c = new StringBuilder("token=").append(token).append('\n');
        if (p.headscale)
            try {
                c.append("dir=")
                        .append(p.place)
                        .append("/headscale-")
                        .append(p.id.replaceAll("[^A-Za-z0-9-]", ""))
                        .append('\n')
                        .append(p.conf)
                        .append(network.call());
            } catch (Exception e) {
                throw bad(p, T.r("non parte"));
            }
        else if (!p.wireguard)
            c.append("kind=openvpn\nprogram=")
                    .append(openvpn)
                    .append("\ndir=")
                    .append(dir)
                    .append("\nconfig=")
                    .append(b64(resolved(p)))
                    .append("\nuser=")
                    .append(b64(p.user))
                    .append("\npassword=")
                    .append(b64(p.password))
                    .append("\n\n");
        else
            for (String l : p.conf.split("\n", -1)) {
                if (l.startsWith("endpoint=")) {
                    int i = l.lastIndexOf(':');
                    String a = address(l.substring(9, i));
                    if (a == null) throw bad(p, T.r("nome del server non trovato"));
                    l = "endpoint=" + (a.contains(":") ? "[" + a + "]" : a) + l.substring(i);
                }
                c.append(l).append('\n');
            }
        try {
            engine =
                    new ProcessBuilder(p.headscale ? mesh : program)
                            .redirectError(new File("/dev/null"))
                            .start();
        } catch (IOException e) {
            throw bad(p, T.r("non parte"));
        }
        ALL.removeIf(x -> !x.isAlive());
        ALL.add(engine);
        if (p.round != round) {
            engine.destroy();
            throw new Way.Trouble(T.r("Annullato"));
        }
        // OpenVPN keeps its own time and stops while the user is typing.
        ScheduledFuture<?> guard =
                p.wireguard ? LATER.schedule(engine::destroy, 10, TimeUnit.SECONDS) : null;
        String l = null;
        boolean ok = false;
        life = engine.getOutputStream();
        try {
            BufferedReader in =
                    new BufferedReader(
                            new InputStreamReader(engine.getInputStream(), StandardCharsets.UTF_8));
            life.write(c.append('\n').toString().getBytes(StandardCharsets.UTF_8));
            life.flush();
            l = p.wireguard ? in.readLine() : p.headscale ? join(ui, in) : login(ui, in);
            if (l == null || !l.startsWith("porta "))
                throw bad(
                        p,
                        "errore configurazione".equals(l)
                                ? T.r("configurazione rifiutata")
                                : T.r("non parte"));
            ok = true;
        } catch (Way.Trouble e) {
            throw e;
        } catch (IOException e) {
            throw bad(p, T.r("non parte"));
        } finally {
            if (guard != null) guard.cancel(false);
            if (!ok) engine.destroy();
        }
        String[] w = l.split(" ");
        port = Integer.parseInt(w[1]);
        dns = p.headscale || (p.wireguard ? p.dns : w.length > 2);
    }

    Way.Duct dial(String host, int to) throws IOException {
        String h = host.replaceAll("^\\[|\\]$", "");
        if (!h.matches("[\\w.:%-]+")) throw new Way.Trouble(T.r("Nome non trovato: {0}", host));
        // Without a DNS in the profile the names are resolved from the phone.
        if (!dns && !h.contains(":") && !h.matches("[0-9.]+"))
            try {
                h = InetAddress.getByName(h).getHostAddress();
            } catch (UnknownHostException e) {
                throw new Way.Trouble(T.r("Nome non trovato: {0}", host));
            }
        Socket s = new Socket();
        String r = "";
        try {
            s.connect(
                    new InetSocketAddress(
                            InetAddress.getByAddress(new byte[] {127, 0, 0, 1}), port),
                    5000);
            s.setTcpNoDelay(true);
            s.setSoTimeout(25000);
            s.getOutputStream()
                    .write((token + " " + h + " " + to + "\n").getBytes(StandardCharsets.UTF_8));
            StringBuilder b = new StringBuilder();
            InputStream in = s.getInputStream();
            for (int c; (c = in.read()) >= 0 && c != '\n' && b.length() < 20; ) b.append((char) c);
            r = b.toString();
            if (r.equals("ok")) {
                s.setSoTimeout(0);
                return new Way.Duct(in, s.getOutputStream(), s, null);
            }
        } catch (IOException e) {
            /* explained just below */
        }
        s.close();
        if (r.equals("no rotta"))
            throw new Way.Trouble(
                    T.r(
                            "{0} non fa parte della rete \"{1}\": controlla che quel dispositivo sia collegato a Headscale",
                            host, p.name));
        if (p.headscale && !r.equals("no rete"))
            throw new Way.Trouble(
                    T.r("La VPN {0} non è collegata: il server Headscale non risponde", p.name));
        throw r.equals("no rete")
                ? new Way.Trouble(T.r("{0}:{1} non risponde attraverso la VPN", host, to))
                : p.wireguard
                        ? new Way.Trouble(
                                T.r(
                                        "La VPN non si collega: controlla che il server WireGuard sia raggiungibile e che il profilo sia ancora valido"))
                        : bad(p, T.r("il server OpenVPN non risponde"));
    }
}
