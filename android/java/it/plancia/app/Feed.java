package it.plancia.app;

import java.io.*;
import java.util.Arrays;
import java.util.concurrent.*;

/** Byte channel between a remote desktop and the page, which reads it in pieces. */
abstract class Feed {
    private static final byte[] END = new byte[0];
    private final ExecutorService writer = Executors.newSingleThreadExecutor();
    private final LinkedBlockingQueue<byte[]> ready = new LinkedBlockingQueue<>(64);
    volatile boolean closed;

    /** Why the connection dropped, for the diagnosis. */
    public volatile String why = "";

    abstract void hangup();

    final void pump(InputStream i) {
        Thread t =
                new Thread(
                        () -> {
                            byte[] b = new byte[65536];
                            try {
                                for (int n; !closed && (n = i.read(b, 0, b.length)) >= 0; )
                                    if (n > 0) {
                                        byte[] x = Arrays.copyOf(b, n);
                                        while (!closed && !ready.offer(x, 1, TimeUnit.SECONDS)) {
                                            /* the page is behind: wait, but not after the close */
                                        }
                                    }
                            } catch (IOException | InterruptedException e) {
                                why += " lettura: " + e;
                            }
                            close();
                        },
                        "canale");
        t.setDaemon(true);
        t.start();
    }

    /** Everything that arrived since the last read (about 1 MB at most). Waits for at least one byte; empty = end. */
    public final byte[] next() throws InterruptedException {
        byte[] first;
        do {
            first = ready.poll(1, TimeUnit.SECONDS);
            if (first == null && closed && ready.isEmpty()) return END;
        } while (first == null);
        if (first.length == 0) return END;
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(first, 0, first.length);
        while (o.size() < 1 << 20) {
            byte[] x = ready.poll();
            if (x == null || x.length == 0) break;
            o.write(x, 0, x.length);
        }
        return o.toByteArray();
    }

    abstract OutputStream sink();

    public final void write(final byte[] d) {
        if (closed) return;
        try {
            writer.execute(() -> {
                try {
                    OutputStream o = sink();
                    o.write(d);
                    o.flush();
                } catch (IOException e) {
                    why += " scrittura: " + e;
                    close();
                }
            });
        } catch (RejectedExecutionException e) {
            /* closed in the meantime */
        }
    }

    public final void close() {
        if (closed) return;
        closed = true;
        writer.shutdown();
        hangup();
        ready.offer(END);
    }

    /** Bytes as they are, for VNC: the page speaks the protocol. */
    static final class Raw extends Feed {
        private final Way way;
        private volatile Way.Duct d;

        Raw(Way w) {
            way = w;
        }

        void open(String host, int port) throws IOException {
            try {
                d = way.dial(host, port, null);
                pump(d.in);
            } catch (IOException e) {
                close();
                throw e;
            }
        }

        @Override
        void hangup() {
            way.close();
        }

        @Override
        OutputStream sink() {
            return d.out;
        }
    }
}
