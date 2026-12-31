package it.plancia.app;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.cert.CertificateException;
import java.util.Locale;

import javax.net.ssl.SSLContext;

/** One HTTPS request, for a step-ca and its sign-in: no redirects, and a limit on time and size. */
final class Web {
    interface Road {
        Way.Duct dial(String host, int port) throws IOException;
    }

    /** `body` is empty if it is far too long. */
    static final class Reply {
        int status;
        String date = "", body = "";
    }

    /** Someone answers, but the certificate isn't the right one. */
    static final class Stranger extends IOException {
        Stranger(Throwable t) {
            super(t);
        }
    }

    /** `trust` null = as in a browser. `named` = the certificate must be issued to that name. */
    static Reply ask(
            Road road,
            SSLContext trust,
            boolean named,
            String host,
            int port,
            String path,
            String type,
            String body,
            int secs)
            throws IOException {
        final long end = System.nanoTime() + secs * 1_000_000_000L;
        final Way.Duct d = road.dial(host, port);
        try {
            InputStream patient =
                    new FilterInputStream(d.in) {
                        @Override
                        public int read(byte[] b, int off, int len) throws IOException {
                            long left = (end - System.nanoTime()) / 1_000_000;
                            if (left <= 0) throw new InterruptedIOException("timeout");
                            d.patience((int) left);
                            return in.read(b, off, len);
                        }
                    };
            Tls t =
                    new Tls(
                            new Way.Duct(patient, d.out, d.sock, null),
                            trust,
                            named,
                            host.replaceAll("^\\[|\\]$", ""),
                            port);
            byte[] b = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
            String head =
                    (body == null ? "GET " : "POST ")
                            + path
                            + " HTTP/1.1\r\nhost: "
                            + host
                            + (port == 443 ? "" : ":" + port)
                            + "\r\naccept: application/json\r\nconnection: close\r\n"
                            + (body == null
                                    ? ""
                                    : "content-type: "
                                            + type
                                            + "\r\ncontent-length: "
                                            + b.length
                                            + "\r\n")
                            + "\r\n";
            t.out.write(head.getBytes(StandardCharsets.UTF_8));
            t.out.write(b);
            return answer(new BufferedInputStream(t.in));
        } catch (IOException | RuntimeException e) {
            for (Throwable t = e; t != null; t = t.getCause())
                if (t instanceof CertificateException) throw new Stranger(t);
            throw e instanceof IOException ? (IOException) e : new IOException(e);
        } finally {
            d.close();
        }
    }

    private static Reply answer(InputStream in) throws IOException {
        Reply r = new Reply();
        r.status = Integer.parseInt(S3.line(in).split(" ")[1]);
        long size = -1;
        boolean parts = false;
        int n = 0;
        for (String l; !(l = S3.line(in)).isEmpty(); ) {
            if (++n > 200) throw new IOException("head");
            int i = Math.max(0, l.indexOf(':'));
            String v = l.substring(i).replaceFirst(":", "").trim();
            switch (l.substring(0, i).toLowerCase(Locale.ROOT)) {
                case "date":
                    r.date = v;
                    break;
                case "content-length":
                    size = Long.parseLong(v);
                    break;
                case "transfer-encoding":
                    parts = v.toLowerCase(Locale.ROOT).contains("chunked");
                    break;
                default:
            }
        }
        InputStream body = S3.body(in, size, parts);
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] b = new byte[16384];
        for (int k; (k = body.read(b)) >= 0; ) {
            if (o.size() + k > 4 << 20) return r;
            o.write(b, 0, k);
        }
        r.body = new String(o.toByteArray(), StandardCharsets.UTF_8);
        return r;
    }
}
