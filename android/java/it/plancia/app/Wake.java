package it.plancia.app;

import java.io.IOException;
import java.net.*;
import java.util.*;

/**
 * Turns on a machine that is off (Wake-on-LAN). The signal doesn't leave its network: here it starts from the phone,
 * which must be in the same one.
 */
final class Wake {
    /**
     * `mac` is already in the form aa:bb:cc:dd:ee:ff. `host` only serves to find its network, so it may well not
     * answer.
     */
    static void send(String mac, String host, int port) throws IOException {
        byte[] p = new byte[102];
        String[] h = mac.split(":");
        if (h.length != 6) throw new Way.Trouble(T.r("Valore non valido"));
        Arrays.fill(p, 0, 6, (byte) 255);
        for (int i = 6; i < p.length; i++) p[i] = (byte) Integer.parseInt(h[i % 6], 16);
        List<InetAddress> to = new ArrayList<>();
        to.add(InetAddress.getByAddress(new byte[] {-1, -1, -1, -1}));
        try {
            for (InetAddress a : InetAddress.getAllByName(host))
                if (a instanceof Inet4Address) {
                    byte[] b = a.getAddress();
                    b[3] = -1;
                    to.add(InetAddress.getByAddress(b));
                    break;
                }
        } catch (IOException e) {
            /* the name may not be found while the machine is off */
        }
        IOException bad = null;
        boolean sent = false;
        // A UDP packet can get lost: three are sent.
        try (DatagramSocket s = new DatagramSocket()) {
            s.setBroadcast(true);
            for (int i = 0; i < 3; i++) {
                if (i > 0) Thread.sleep(120);
                for (InetAddress a : to)
                    try {
                        s.send(new DatagramPacket(p, p.length, a, port));
                        sent = true;
                    } catch (IOException e) {
                        bad = e;
                    }
            }
        } catch (InterruptedException e) {
            /* the one already sent is enough */
        }
        if (!sent)
            throw new Way.Trouble(
                    T.r("Il segnale non è partito: {0}", bad == null ? "?" : bad.getMessage()));
    }
}
