package in.weenja.bttvremote.tv;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;

/**
 * Wake-on-LAN: a magic packet (6 x 0xFF, then the MAC address 16 times) over UDP. An LG TV in standby wakes up when
 * "Turn on via Wi-Fi" (TV On With Mobile, or Mobile TV On on older models) is on.
 */
public final class Wol {

    private Wol() {
    }

    /** The usual port. */
    public static final int PORT = 9;

    /** The packet for "aa:bb:cc:dd:ee:ff" (or with dashes), or null for anything else. */
    public static byte[] magicPacket(String mac) {
        if (mac == null) return null;
        String[] parts = mac.trim().split("[:-]");
        if (parts.length != 6) return null;
        byte[] m = new byte[6];
        for (int i = 0; i < 6; i++) {
            if (parts[i].isEmpty() || parts[i].length() > 2) return null;
            try {
                m[i] = (byte) Integer.parseInt(parts[i], 16);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        byte[] p = new byte[102];
        for (int i = 0; i < 6; i++) p[i] = (byte) 0xFF;
        for (int r = 0; r < 16; r++) System.arraycopy(m, 0, p, 6 + r * 6, 6);
        return p;
    }

    /**
     * Where the packets go: the TV's own address (a TV in standby keeps its address and may still answer ARP), the
     * /24 subnet broadcast (the usual home network), and the local broadcast address.
     */
    public static List<String> targets(String host) {
        List<String> t = new ArrayList<>();
        if (host == null || host.isEmpty()) return t;
        t.add(host);
        String[] parts = host.split("\\.");
        if (parts.length == 4) {
            String subnet = parts[0] + "." + parts[1] + "." + parts[2] + ".255";
            if (!subnet.equals(host)) t.add(subnet);
            t.add("255.255.255.255");
        }
        return t;
    }

    /** Sends the packets for every MAC to every target. Blocks briefly (not on Android's main thread). */
    public static boolean send(String host, List<String> macs, int port) {
        boolean sent = false;
        try (DatagramSocket s = new DatagramSocket()) {
            s.setBroadcast(true);
            for (String mac : macs) {
                byte[] packet = magicPacket(mac);
                if (packet == null) continue;
                for (String target : targets(host)) {
                    try {
                        s.send(new DatagramPacket(packet, packet.length, InetAddress.getByName(target), port));
                        sent = true;
                    } catch (IOException | SecurityException ignored) {
                        // one target may be refused (a broadcast on a network that has none): try the others
                    }
                }
            }
        } catch (IOException ignored) {
        }
        return sent;
    }
}
