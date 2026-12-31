package it.plancia.app;

import java.io.*;
import java.nio.*;
import java.nio.charset.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

/** Telnet, with the same rules as the PC version. No dependencies on Android. */
public final class Telnet implements Shell {
    private static final int SE = 240,
            SB = 250,
            WILL = 251,
            WONT = 252,
            DO = 253,
            DONT = 254,
            IAC = 255,
            BINARY = 0,
            ECHO = 1,
            SGA = 3,
            TTYPE = 24,
            NAWS = 31,
            ENVIRON = 39;
    private final Ssh.Ui ui;
    private final Way way;
    private final String user;
    private String login, password;
    private volatile Way.Duct d;
    private volatile boolean closed;
    private int at, cmd, cols, rows;
    private final ByteArrayOutputStream sub = new ByteArrayOutputStream(),
            line = new ByteArrayOutputStream();
    private final Boolean[] mine = new Boolean[256], theirs = new Boolean[256];
    private String tail = "";
    private long until;
    private final ExecutorService hand = Executors.newSingleThreadExecutor();

    public Telnet(Way way, String user, String password) {
        this.way = way;
        ui = way.ui;
        this.user = user;
        login = user.isEmpty() ? null : user;
        this.password = password;
    }

    /** Blocks until the end: it must be called from a dedicated thread. */
    public void run(String host, int port, int c, int r, Runnable ready) {
        String why = T.r("Sessione terminata");
        cols = c;
        rows = r;
        try {
            d = way.dial(host, port, null);
            until = System.currentTimeMillis() + 60000;
            ready.run();
            byte[] b = new byte[16384];
            CharsetDecoder dec =
                    StandardCharsets.UTF_8
                            .newDecoder()
                            .onMalformedInput(CodingErrorAction.REPLACE)
                            .onUnmappableCharacter(CodingErrorAction.REPLACE);
            ByteBuffer in = ByteBuffer.allocate(20000);
            CharBuffer out = CharBuffer.allocate(20000);
            for (int n; (n = d.in.read(b)) >= 0; ) {
                ByteArrayOutputStream wire = new ByteArrayOutputStream();
                byte[] text;
                synchronized (this) {
                    text = input(b, n, wire);
                }
                send(wire.toByteArray());
                if (text.length == 0) continue;
                in.put(text);
                in.flip();
                dec.decode(in, out, false);
                in.compact();
                out.flip();
                if (out.hasRemaining()) {
                    String t = out.toString();
                    ui.data(t);
                    String a = answer(t);
                    if (a != null) write(a);
                }
                out.clear();
            }
        } catch (Way.Trouble e) {
            if (!closed) why = e.getMessage();
        } catch (Exception e) {
            if (!closed) why = T.r("Connessione interrotta");
        }
        close();
        ui.closed(why);
    }

    /** The saved user name and password are typed by themselves, only once, when the server asks for them. */
    private String answer(String t) {
        if (login == null && password == null || System.currentTimeMillis() > until) return null;
        tail += t;
        if (tail.length() > 200) tail = tail.substring(tail.length() - 200);
        String l = tail.replaceAll("\\s+$", "").toLowerCase(Locale.ROOT), a = null;
        if (l.endsWith("password:") || l.endsWith("passwort:") || l.endsWith("kennwort:")) {
            a = password;
            password = null;
            login = null;
        } else if (l.matches("(?s).*(login|username|user name|user|utente|benutzername):")
                && !l.endsWith("last login:")) {
            a = login;
            login = null;
        }
        if (a == null) return null;
        tail = "";
        return a + "\r";
    }

    private void send(byte[] b) throws IOException {
        if (b.length == 0) return;
        OutputStream o = d.out;
        synchronized (o) {
            o.write(b);
            o.flush();
        }
    }

    private static boolean on(Boolean[] l, int o) {
        return Boolean.TRUE.equals(l[o]);
    }

    private static void put(ByteArrayOutputStream o, int... b) {
        for (int x : b) o.write(x);
    }

    private static void sub(ByteArrayOutputStream o, int opt, byte[] body) {
        put(o, IAC, SB, opt);
        for (byte b : body) {
            o.write(b);
            if ((b & 255) == IAC) o.write(IAC);
        }
        put(o, IAC, SE);
    }

    private void naws(ByteArrayOutputStream o) {
        sub(o, NAWS, new byte[] {(byte) (cols >> 8), (byte) cols, (byte) (rows >> 8), (byte) rows});
    }

    /**
     * It answers only when something changes: this way two programs don't bounce the same answer back and forth
     * forever.
     */
    private void option(int o, ByteArrayOutputStream out) {
        boolean us = cmd == DO || cmd == DONT,
                ask =
                        us
                                ? o == BINARY || o == SGA || o == TTYPE || o == NAWS || o == ENVIRON
                                : o == BINARY || o == ECHO || o == SGA;
        Boolean[] l = us ? mine : theirs;
        int yes = us ? WILL : DO, no = us ? WONT : DONT;
        if (cmd == DO || cmd == WILL) {
            if (l[o] == null || l[o] != ask) {
                l[o] = ask;
                put(out, IAC, ask ? yes : no, o);
                if (cmd == DO && o == NAWS) naws(out);
            }
        } else if (on(l, o)) {
            l[o] = false;
            put(out, IAC, no, o);
        }
    }

    private void asked(ByteArrayOutputStream out) {
        byte[] s = sub.toByteArray();
        if (s.length < 2 || s[1] != 1) return;
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(0);
        byte[] x = "xterm-256color".getBytes(StandardCharsets.US_ASCII);
        if (s[0] == TTYPE) {
            b.write(x, 0, x.length);
            sub(out, TTYPE, b.toByteArray());
        } else if (s[0] == ENVIRON) {
            if (!user.isEmpty()) {
                put(b, 0, 'U', 'S', 'E', 'R', 1);
                for (byte c : user.getBytes(StandardCharsets.UTF_8)) if ((c & 255) > 3) b.write(c);
            }
            sub(out, ENVIRON, b.toByteArray());
        }
    }

    /**
     * Separates the text from the commands. States: 0 text, 1 after a carriage return, 2 command, 3 option, 4 detail, 5
     * command inside the detail.
     */
    byte[] input(byte[] b, int n, ByteArrayOutputStream out) {
        ByteArrayOutputStream t = new ByteArrayOutputStream();
        for (int i = 0; i < n; i++) {
            int c = b[i] & 255;
            switch (at) {
                case 1:
                    if (c == 0) {
                        at = 0;
                        break;
                    }
                case 0:
                    if (c == IAC) at = 2;
                    else {
                        t.write(c);
                        at = c == '\r' ? 1 : 0;
                    }
                    break;
                case 2:
                    if (c == IAC) {
                        t.write(c);
                        at = 0;
                    } else if (c == SB) {
                        sub.reset();
                        at = 4;
                    } else if (c >= WILL && c <= DONT) {
                        cmd = c;
                        at = 3;
                    } else at = 0;
                    break;
                case 3:
                    option(c, out);
                    at = 0;
                    break;
                case 4:
                    if (c == IAC) at = 5;
                    else if (sub.size() < 4096) sub.write(c);
                    break;
                default:
                    if (c == SE) {
                        asked(out);
                        at = 0;
                    } else {
                        if (sub.size() < 4096) sub.write(c);
                        at = 4;
                    }
            }
        }
        return t.toByteArray();
    }

    /** What is typed: `wire` goes to the server, `shown` is shown here when the server doesn't echo. */
    void output(byte[] b, ByteArrayOutputStream wire, ByteArrayOutputStream shown) {
        boolean echo = on(theirs, ECHO);
        if (echo || on(theirs, SGA)) {
            for (byte x : b) {
                int c = x & 255;
                if (c == IAC) put(wire, IAC, IAC);
                else if (c == '\r' && !on(mine, BINARY)) put(wire, '\r', 0);
                else wire.write(c);
                if (!echo) {
                    if (c == '\r') put(shown, '\r', '\n');
                    else if (c == 127) put(shown, 8, ' ', 8);
                    else if (c >= 32) shown.write(c);
                }
            }
            return;
        }
        // The server doesn't echo (e.g. any port tried by hand): the line is written here and leaves with Enter.
        if (b.length > 0 && b[0] == 27) return;
        for (byte x : b) {
            int c = x & 255;
            if (c == '\r') {
                for (byte y : line.toByteArray()) {
                    wire.write(y);
                    if ((y & 255) == IAC) wire.write(IAC);
                }
                put(wire, '\r', '\n');
                line.reset();
                put(shown, '\r', '\n');
            } else if (c == 8 || c == 127) {
                byte[] l = line.toByteArray();
                int k = l.length;
                if (k > 0) {
                    do k--;
                    while (k > 0 && (l[k] & 0xc0) == 0x80);
                    line.reset();
                    line.write(l, 0, k);
                    put(shown, 8, ' ', 8);
                }
            } else if (c == 3 || c == 4 || c == 26) {
                line.reset();
                wire.write(c);
            } else {
                line.write(c);
                if (c >= 32 || c == '\t') shown.write(c);
            }
        }
    }

    /** In a thread apart: the interface is what writes, and waiting here for it to read would block everything. */
    public void write(final String s) {
        try {
            hand.execute(() -> put(s));
        } catch (RejectedExecutionException e) {
            /* closed in the meantime */
        }
    }

    private void put(String s) {
        if (d == null || closed) return;
        ByteArrayOutputStream wire = new ByteArrayOutputStream(),
                shown = new ByteArrayOutputStream();
        synchronized (this) {
            output(s.getBytes(StandardCharsets.UTF_8), wire, shown);
        }
        try {
            send(wire.toByteArray());
            if (shown.size() > 0) ui.data(new String(shown.toByteArray(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            close();
        } catch (InterruptedException e) {
            /* in chiusura */
        }
    }

    public void resize(int c, int r) {
        if (c < 2 || r < 1) return;
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        synchronized (this) {
            cols = c;
            rows = r;
            if (on(mine, NAWS)) naws(o);
        }
        if (d != null && !closed)
            try {
                hand.execute(() -> {
                    try {
                        send(o.toByteArray());
                    } catch (IOException e) {
                        close();
                    }
                });
            } catch (RejectedExecutionException e) {
                /* closed in the meantime */
            }
    }

    public void close() {
        closed = true;
        hand.shutdown();
        way.close();
    }
}
