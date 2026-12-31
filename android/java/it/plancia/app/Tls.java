package it.plancia.app;

import java.io.*;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.security.*;
import java.security.cert.X509Certificate;
import java.util.Arrays;

import javax.net.ssl.*;

/** TLS over any connection, even inside a bridge server: no open ports on the phone. */
final class Tls {
    private static final ByteBuffer NONE = ByteBuffer.allocate(0);
    private final SSLEngine e;
    private final Way.Duct d;
    private ByteBuffer net, app;
    private final ByteBuffer wire;
    private boolean end;

    /** Accepts any certificate: the identity is checked afterwards, with the fingerprint. */
    static SSLContext any(String protocol) {
        try {
            SSLContext c = SSLContext.getInstance(protocol);
            c.init(
                    null,
                    new TrustManager[] {
                        new X509ExtendedTrustManager() {
                            public void checkClientTrusted(X509Certificate[] a, String b) {}

                            public void checkServerTrusted(X509Certificate[] a, String b) {}

                            public void checkClientTrusted(
                                    X509Certificate[] a, String b, Socket s) {}

                            public void checkServerTrusted(
                                    X509Certificate[] a, String b, Socket s) {}

                            public void checkClientTrusted(
                                    X509Certificate[] a, String b, SSLEngine s) {}

                            public void checkServerTrusted(
                                    X509Certificate[] a, String b, SSLEngine s) {}

                            public X509Certificate[] getAcceptedIssuers() {
                                return new X509Certificate[0];
                            }
                        }
                    },
                    new SecureRandom());
            return c;
        } catch (GeneralSecurityException x) {
            throw new IllegalStateException(x);
        }
    }

    /** Accepts only what comes from this root certificate. The name still has to be checked: `named`. */
    static SSLContext only(byte[] root) throws IOException {
        try {
            KeyStore k = KeyStore.getInstance(KeyStore.getDefaultType());
            k.load(null);
            k.setCertificateEntry(
                    "ca",
                    java.security.cert.CertificateFactory.getInstance("X.509")
                            .generateCertificate(new ByteArrayInputStream(root)));
            TrustManagerFactory f =
                    TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            f.init(k);
            SSLContext c = SSLContext.getInstance("TLS");
            c.init(null, f.getTrustManagers(), new SecureRandom());
            return c;
        } catch (GeneralSecurityException x) {
            throw new IOException(x);
        }
    }

    /** `ctx` null = a certificate that is valid and issued to that name, as in a browser. */
    Tls(Way.Duct d, SSLContext ctx, String host, int port, String... versions) throws IOException {
        this(d, ctx, ctx == null, host, port, versions);
    }

    Tls(Way.Duct d, SSLContext ctx, boolean named, String host, int port, String... versions)
            throws IOException {
        this.d = d;
        try {
            if (ctx == null) ctx = SSLContext.getDefault();
        } catch (NoSuchAlgorithmException x) {
            throw new IOException(x);
        }
        e = ctx.createSSLEngine(host, port);
        e.setUseClientMode(true);
        if (versions.length > 0) e.setEnabledProtocols(versions);
        if (named) {
            SSLParameters p = e.getSSLParameters();
            p.setEndpointIdentificationAlgorithm("HTTPS");
            e.setSSLParameters(p);
        }
        net = ByteBuffer.allocate(e.getSession().getPacketBufferSize());
        app = ByteBuffer.allocate(e.getSession().getApplicationBufferSize() + 64);
        wire = ByteBuffer.allocate(e.getSession().getPacketBufferSize() * 2);
        net.flip();
        app.flip();
        e.beginHandshake();
        SSLEngineResult.HandshakeStatus s = e.getHandshakeStatus();
        while (s != SSLEngineResult.HandshakeStatus.FINISHED
                && s != SSLEngineResult.HandshakeStatus.NOT_HANDSHAKING)
            switch (s) {
                case NEED_TASK:
                    tasks();
                    s = e.getHandshakeStatus();
                    break;
                case NEED_WRAP:
                    s = wrap(NONE);
                    break;
                default:
                    SSLEngineResult r = unwrap();
                    if (r == null || r.getStatus() == SSLEngineResult.Status.CLOSED)
                        throw new EOFException("handshake");
                    s = r.getHandshakeStatus();
            }
    }

    String print() throws IOException {
        try {
            return Ssh.fingerprint(e.getSession().getPeerCertificates()[0].getEncoded());
        } catch (GeneralSecurityException x) {
            throw new IOException(x);
        }
    }

    /** Is the certificate valid as in a browser: an authority the phone knows, issued to that name, not expired? */
    boolean valid(String host) {
        try {
            java.security.cert.Certificate[] c = e.getSession().getPeerCertificates();
            java.security.cert.X509Certificate[] l =
                    Arrays.copyOf(c, c.length, java.security.cert.X509Certificate[].class);
            TrustManagerFactory f =
                    TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            f.init((KeyStore) null);
            boolean ok = false;
            for (TrustManager t : f.getTrustManagers())
                if (t instanceof X509TrustManager) {
                    ((X509TrustManager) t).checkServerTrusted(l, "UNKNOWN");
                    ok = true;
                }
            return ok
                    && HttpsURLConnection.getDefaultHostnameVerifier().verify(host, e.getSession());
        } catch (Exception x) {
            return false;
        }
    }

    private void tasks() {
        for (Runnable r; (r = e.getDelegatedTask()) != null; ) r.run();
    }

    private synchronized SSLEngineResult.HandshakeStatus wrap(ByteBuffer src) throws IOException {
        wire.clear();
        SSLEngineResult r = e.wrap(src, wire);
        wire.flip();
        if (wire.hasRemaining()) {
            d.out.write(wire.array(), 0, wire.remaining());
            d.out.flush();
        }
        if (r.getStatus() == SSLEngineResult.Status.CLOSED && src.hasRemaining())
            throw new IOException("chiuso");
        return r.getHandshakeStatus();
    }

    /** One read step; null = the connection is over. */
    private SSLEngineResult unwrap() throws IOException {
        while (true) {
            app.compact();
            SSLEngineResult r;
            try {
                r = e.unwrap(net, app);
            } finally {
                app.flip();
            }
            if (r.getStatus() == SSLEngineResult.Status.BUFFER_OVERFLOW) {
                ByteBuffer b = ByteBuffer.allocate(app.capacity() * 2);
                b.put(app);
                b.flip();
                app = b;
                continue;
            }
            if (r.getStatus() != SSLEngineResult.Status.BUFFER_UNDERFLOW) return r;
            net.compact();
            if (!net.hasRemaining()) {
                ByteBuffer b = ByteBuffer.allocate(net.capacity() * 2);
                net.flip();
                b.put(net);
                net = b;
            }
            int n = d.in.read(net.array(), net.position(), net.remaining());
            if (n > 0) net.position(net.position() + n);
            net.flip();
            if (n < 0) return null;
        }
    }

    final InputStream in =
            new InputStream() {
                @Override
                public int read() throws IOException {
                    byte[] b = new byte[1];
                    return read(b, 0, 1) < 0 ? -1 : b[0] & 255;
                }

                @Override
                public int read(byte[] b, int off, int len) throws IOException {
                    if (len == 0) return 0;
                    while (!app.hasRemaining()) {
                        if (end) return -1;
                        SSLEngineResult r = unwrap();
                        if (r == null || r.getStatus() == SSLEngineResult.Status.CLOSED) {
                            end = true;
                            if (!app.hasRemaining()) return -1;
                            break;
                        }
                        if (r.getHandshakeStatus() == SSLEngineResult.HandshakeStatus.NEED_TASK)
                            tasks();
                        if (e.getHandshakeStatus() == SSLEngineResult.HandshakeStatus.NEED_WRAP)
                            wrap(NONE);
                    }
                    int n = Math.min(len, app.remaining());
                    app.get(b, off, n);
                    return n;
                }
            };
    final OutputStream out =
            new OutputStream() {
                @Override
                public void write(int b) throws IOException {
                    write(new byte[] {(byte) b}, 0, 1);
                }

                @Override
                public void write(byte[] b, int off, int len) throws IOException {
                    ByteBuffer s = ByteBuffer.wrap(b, off, len);
                    while (s.hasRemaining()) wrap(s);
                }

                /** Final greeting: whoever receives knows the file is whole. */
                @Override
                public void close() throws IOException {
                    e.closeOutbound();
                    for (int i = 0; i < 4 && !e.isOutboundDone(); i++) wrap(NONE);
                    d.out.flush();
                }
            };

    Way.Duct duct() {
        return new Way.Duct(in, out, d.sock, d::close);
    }
}
