package it.plancia.app;

import org.bouncycastle.tls.*;
import org.bouncycastle.tls.crypto.*;
import org.bouncycastle.tls.crypto.impl.bc.*;

import java.io.*;
import java.net.*;
import java.security.SecureRandom;
import java.util.*;

/**
 * Connection to an RDP server: TCP (or inside an SSH bridge), first greeting, then TLS. No dependencies on Android.
 * IronRDP speaks the real RDP protocol: only bytes pass through here, and no port is opened on the phone.
 */
public final class Rdp extends Feed {
    /**
     * Windows' RDP certificates don't declare "digitalSignature": that is normal, the identity is checked with the
     * fingerprint.
     */
    private static final class Crypto extends BcTlsCrypto {
        Crypto() {
            super(new SecureRandom());
        }

        @Override
        public TlsCertificate createCertificate(short type, byte[] der) throws IOException {
            return type != CertificateType.X509
                    ? super.createCertificate(type, der)
                    : new BcTlsCertificate(this, der) {
                        @Override
                        protected boolean supportsKeyUsage(int bits) {
                            return true;
                        }
                    };
        }
    }

    private final Ssh.Ui ui;
    private final Way way;
    private volatile Way.Duct duct;
    private InputStream in;
    private OutputStream out;
    private volatile TlsClientProtocol tls;
    public volatile String version = "";
    private volatile boolean tls13;
    private volatile long ready;

    /** Right after the greeting: not while whoever is in front of the phone reads the certificate's question. */
    private boolean isRecent() {
        return System.nanoTime() - ready < 10_000_000_000L;
    }

    /** The server didn't answer in time. */
    private static final class Silent extends Way.Trouble {
        Silent(String m) {
            super(m);
        }
    }

    /** Servers that accept TLS 1.3 and then drop the connection: until the app restarts they get TLS 1.2. */
    private static final Set<String> stumbles =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
    public byte[] answer;
    public final List<byte[]> chain = new ArrayList<>();

    public Rdp(Ssh.Ui ui, List<Ssh.Hop> route, Vpn.Profile vpn) {
        this.ui = ui;
        way = new Way(ui, route, vpn);
    }

    /** On return `answer` is the server's answer; `chain` is empty if the server refused the type of security. */
    public void open(final String host, final int port, byte[] hello, final boolean legacy)
            throws Exception {
        try {
            greet(
                    host,
                    port,
                    hello,
                    legacy,
                    () -> {
                        String k = ui.known("rdp:" + host + ":" + port);
                        return k != null && k.equals(look(host, port, legacy));
                    });
            if (answer[11] == 3) return;
            String label = host + ":" + port,
                    now = Ssh.fingerprint(chain.get(0)),
                    known = ui.known("rdp:" + label);
            if (!now.equals(known) && !ui.trust("rdp:" + label, known, now))
                throw new Way.Trouble(T.r("Certificato di {0} non accettato", label));
            if (closed) throw new Way.Trouble(T.r("Annullato"));
            pump(
                    new FilterInputStream(tls.getInputStream()) {
                        private boolean any;

                        /** Some servers accept TLS 1.3 and then drop the connection before saying anything. */
                        @Override
                        public int read(byte[] b, int from, int size) throws IOException {
                            int n = -1;
                            try {
                                n = super.read(b, from, size);
                                return n;
                            } finally {
                                if (n > 0) any = true;
                                else if (n < 0 && !any && !closed && tls13 && isRecent())
                                    stumbles.add(host + ":" + port);
                            }
                        }
                    });
        } catch (Exception e) {
            close();
            throw e;
        }
    }

    /** TCP, first greeting and TLS: at the end `chain` holds the server's certificate. */
    private void greet(String host, int port, byte[] hello, boolean legacy, Way.Near near)
            throws IOException {
        // From the best to the oldest: TLS 1.3 and 1.2 together, then 1.2 alone for servers that stumble over 1.3. The
        // outdated ciphers come last, only if allowed, and RSA key exchange after all the others: offered straight
        // away, some Windows pick it even though they know better.
        boolean pqc = Ssh.pqc;
        IOException why = null;
        String where = host + ":" + port;
        // For those that stumble 1.2 comes first, but 1.3 stays: they may know nothing else.
        int[] steps = stumbles.contains(where) ? new int[] {1, 0, 2, 3} : new int[] {0, 1, 2, 3};
        for (int step : legacy ? steps : Arrays.copyOf(steps, 2)) {
            if (closed) throw new Way.Trouble(T.r("Annullato"));
            duct = near == null ? Way.tcp(host, port, 1500) : way.dial(host, port, near);
            in = duct.in;
            out = duct.out;
            duct.patience(near == null ? 4000 : 20000);
            out.write(hello);
            out.flush();
            answer = tpkt();
            if (answer[11] == 3) return;
            if (answer[11] != 2 || (answer[15] | answer[16] | answer[17] | answer[18]) == 0)
                throw new Way.Trouble(
                        T.r(
                                "Il server offre solo la vecchia sicurezza RDP senza TLS: attiva TLS o NLA sul server"));
            try {
                secure(host, step, pqc);
                why = null;
                break;
            } catch (IOException e) {
                if (closed) throw e;
                if (why == null || step > 1) why = e;
                way.done(duct);
                chain.clear();
                if (step == 1) stumbles.remove(where);
                // Silence says nothing about the ciphers: not a reason to go down to the outdated ones.
                if (e instanceof Silent && step != steps[0]) break;
            }
        }
        if (why != null) throw why;
        ready = System.nanoTime();
        duct.patience(0);
        if (chain.isEmpty())
            throw new Way.Trouble(T.r("Il server RDP non ha presentato un certificato"));
    }

    /** Fingerprint of whoever answers at that address without a VPN. */
    private static String look(String host, int port, boolean legacy) throws IOException {
        Rdp r = new Rdp(null, Collections.<Ssh.Hop>emptyList(), null);
        try {
            r.greet(
                    host,
                    port,
                    new byte[] {
                        3, 0, 0, 19, 14, (byte) 0xe0, 0, 0, 0, 0, 0, 1, 0, 8, 0, 3, 0, 0, 0
                    },
                    legacy,
                    null);
            return r.chain.isEmpty() ? null : Ssh.fingerprint(r.chain.get(0));
        } finally {
            r.close();
            if (r.duct != null) r.duct.close();
        }
    }

    @Override
    void hangup() {
        way.close();
    }

    @Override
    OutputStream sink() {
        return tls.getOutputStream();
    }

    private byte[] tpkt() throws IOException {
        DataInputStream d = new DataInputStream(in);
        byte[] h = new byte[4];
        try {
            d.readFully(h);
            if (h[0] != 3) throw new Way.Trouble(T.r("Su questa porta non risponde un server RDP"));
            int n = (h[2] & 255) << 8 | h[3] & 255;
            if (n < 11 || n > 1024) throw new Way.Trouble(T.r("Risposta RDP non valida"));
            byte[] b = new byte[Math.max(n, 19)];
            System.arraycopy(h, 0, b, 0, 4);
            d.readFully(b, 4, n - 4);
            return n < 19 ? b : Arrays.copyOf(b, n);
        } catch (EOFException e) {
            throw new Way.Trouble(T.r("Il server RDP ha chiuso la connessione"));
        } catch (SocketTimeoutException e) {
            throw new Way.Trouble(T.r("Il server RDP non risponde"));
        }
    }

    /** `step`: 0 = TLS 1.3 and 1.2, 1 = only 1.2, 2 = also SHA-1 and TLS 1.0, 3 = also RSA key exchange. */
    private void secure(final String host, final int step, final boolean pqc) throws IOException {
        final boolean legacy = step > 1;
        tls13 = false;
        tls = new TlsClientProtocol(in, out);
        try {
            tls.connect(
                    new DefaultTlsClient(new Crypto()) {
                        @Override
                        protected ProtocolVersion[] getSupportedVersions() {
                            return (step == 0 ? ProtocolVersion.TLSv13 : ProtocolVersion.TLSv12)
                                    .downTo(
                                            legacy
                                                    ? ProtocolVersion.TLSv10
                                                    : ProtocolVersion.TLSv12);
                        }

                        /**
                         * Without this extension Windows Server 2025 doesn't know which ticket to prepare and closes with
                         * "internal_error" right after the greeting.
                         */
                        @Override
                        public Hashtable getClientExtensions() throws IOException {
                            Hashtable e =
                                    TlsExtensionsUtils.ensureExtensionsInitialised(
                                            super.getClientExtensions());
                            if (step == 0)
                                TlsExtensionsUtils.addPSKKeyExchangeModesExtension(
                                        e, new short[] {PskKeyExchangeMode.psk_dhe_ke});
                            return e;
                        }

                        /** The hybrids first: a Windows may have only one of the three turned on. */
                        @Override
                        protected Vector getSupportedGroups(Vector roles) {
                            Vector g = super.getSupportedGroups(roles);
                            if (step == 0 && pqc)
                                g.addAll(
                                        0,
                                        Arrays.asList(
                                                NamedGroup.X25519MLKEM768,
                                                NamedGroup.SecP384r1MLKEM1024,
                                                NamedGroup.SecP256r1MLKEM768));
                            return g;
                        }

                        @Override
                        protected int[] getSupportedCipherSuites() {
                            // Explicit list: the default one doesn't offer AES-256-GCM, which many Windows Servers
                            // require.
                            int[] base = {
                                CipherSuite.TLS_AES_256_GCM_SHA384,
                                CipherSuite.TLS_AES_128_GCM_SHA256,
                                CipherSuite.TLS_CHACHA20_POLY1305_SHA256,
                                CipherSuite.TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384,
                                CipherSuite.TLS_ECDHE_ECDSA_WITH_AES_128_GCM_SHA256,
                                CipherSuite.TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384,
                                CipherSuite.TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256,
                                CipherSuite.TLS_ECDHE_RSA_WITH_CHACHA20_POLY1305_SHA256,
                                CipherSuite.TLS_DHE_RSA_WITH_AES_256_GCM_SHA384,
                                CipherSuite.TLS_DHE_RSA_WITH_AES_128_GCM_SHA256,
                                CipherSuite.TLS_ECDHE_RSA_WITH_AES_256_CBC_SHA384,
                                CipherSuite.TLS_ECDHE_RSA_WITH_AES_128_CBC_SHA256
                            };
                            if (!legacy) return base;
                            int[] old = {
                                CipherSuite.TLS_ECDHE_RSA_WITH_AES_256_CBC_SHA,
                                CipherSuite.TLS_ECDHE_RSA_WITH_AES_128_CBC_SHA,
                                CipherSuite.TLS_RSA_WITH_AES_256_GCM_SHA384,
                                CipherSuite.TLS_RSA_WITH_AES_128_GCM_SHA256,
                                CipherSuite.TLS_RSA_WITH_AES_256_CBC_SHA,
                                CipherSuite.TLS_RSA_WITH_AES_128_CBC_SHA
                            };
                            int more = step == 2 ? 2 : old.length; // the first two are still ECDHE
                            int[] all = Arrays.copyOf(base, base.length + more);
                            System.arraycopy(old, 0, all, base.length, more);
                            return all;
                        }

                        @Override
                        protected Vector getSNIServerNames() {
                            if (host.indexOf(':') >= 0 || host.matches("[0-9.]+")) return null;
                            Vector<ServerName> v = new Vector<>();
                            v.add(
                                    new ServerName(
                                            NameType.host_name,
                                            host.getBytes(
                                                    java.nio.charset.StandardCharsets.US_ASCII)));
                            return v;
                        }

                        @Override
                        public TlsAuthentication getAuthentication() {
                            return new TlsAuthentication() {
                                public void notifyServerCertificate(TlsServerCertificate c)
                                        throws IOException {
                                    for (TlsCertificate x : c.getCertificate().getCertificateList())
                                        if (chain.size() < 8) chain.add(x.getEncoded());
                                }

                                public TlsCredentials getClientCredentials(CertificateRequest r) {
                                    return null;
                                }
                            };
                        }

                        @Override
                        public boolean requiresExtendedMasterSecret() {
                            return false;
                        }

                        @Override
                        public void notifyAlertRaised(
                                short level, short code, String m, Throwable t) {
                            if (code != AlertDescription.close_notify)
                                why +=
                                        " avviso inviato: "
                                                + AlertDescription.getText(code)
                                                + (m == null ? "" : " " + m)
                                                + (t == null ? "" : " " + t);
                        }

                        @Override
                        public void notifyAlertReceived(short level, short code) {
                            why += " avviso ricevuto: " + AlertDescription.getText(code);
                        }

                        @Override
                        public void notifyServerVersion(ProtocolVersion v) throws IOException {
                            super.notifyServerVersion(v);
                            version = v.toString();
                            tls13 = v.equals(ProtocolVersion.TLSv13);
                        }
                    });
        } catch (IOException e) {
            String m = String.valueOf(e.getMessage()),
                    text = T.r("TLS con il server RDP non riuscito: {0}", m);
            if (e instanceof InterruptedIOException) throw new Silent(text);
            short alert = e instanceof TlsFatalAlert ? ((TlsFatalAlert) e).getAlertDescription() : -1;
            if (e instanceof TlsFatalAlertReceived)
                alert = ((TlsFatalAlertReceived) e).getAlertDescription();
            if (!legacy
                    && (alert == AlertDescription.handshake_failure
                            || alert == AlertDescription.protocol_version
                            || alert == AlertDescription.insufficient_security
                            || e instanceof EOFException
                            || e instanceof SocketException))
                text =
                        T.r(
                                "Nessuna cifratura attuale in comune con il server, oppure ha chiuso la connessione ({0}). Solo se è un Windows fino a 7 / Server 2008 R2, attiva \"Permetti cifrature vecchie\" nella sessione",
                                m);
            throw new Way.Trouble(text);
        }
    }
}
