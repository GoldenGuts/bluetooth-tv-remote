package in.weenja.bttvremote.tv;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds LG TVs on the phone's Wi-Fi with SSDP: an M-SEARCH for LG's second-screen service (the one LG's own apps
 * look for). Each answer names a UPnP description, which has the TV's name. Plain Java; on Android the caller holds
 * a Wi-Fi MulticastLock during the scan.
 */
public final class LgFinder {

    public static final String SERVICE = "urn:lge-com:service:webos-second-screen:1";
    static final String GROUP = "239.255.255.250";
    static final int SSDP_PORT = 1900;
    private static final long SCAN_MS = 3500;
    private static final long[] SEND_AT = {0, 800, 1600};

    public static final class Found {
        public final String host;
        /** The TV's name (its friendly name, e.g. "[LG] webOS TV OLED65G5PUA"), or "LG TV". */
        public final String name;
        /** The model, e.g. "OLED65G5PUA", or "". */
        public final String model;

        Found(String host, String name, String model) {
            this.host = host;
            this.name = name;
            this.model = model;
        }

        public String label() {
            return name + " · " + host;
        }
    }

    public interface Listener {
        /** On a scan thread: one more TV. */
        void found(Found f);

        /** On a scan thread: the scan is over. */
        void done(List<Found> all);
    }

    private final String group;
    private final int port;
    private volatile Thread scan;
    private volatile DatagramSocket socket;

    public LgFinder() {
        this(GROUP, SSDP_PORT);
    }

    /** Tests send the search to a local responder instead of the multicast group. */
    LgFinder(String group, int port) {
        this.group = group;
        this.port = port;
    }

    /** Searches for about 3.5 s. Calls the listener on other threads. */
    public void scan(Listener listener) {
        cancel();
        Thread t = new Thread(() -> run(listener), "lg-finder");
        t.setDaemon(true);
        scan = t;
        t.start();
    }

    public void cancel() {
        scan = null;
        DatagramSocket s = socket;
        if (s != null) s.close();
    }

    static String searchMessage() {
        return "M-SEARCH * HTTP/1.1\r\n"
                + "HOST: " + GROUP + ":" + SSDP_PORT + "\r\n"
                + "MAN: \"ssdp:discover\"\r\n"
                + "MX: 2\r\n"
                + "ST: " + SERVICE + "\r\n"
                + "USER-AGENT: Android/13 UPnP/1.1 BluetoothTVRemote/1\r\n\r\n";
    }

    private void run(Listener listener) {
        Thread me = Thread.currentThread();
        List<Found> all = new ArrayList<>();
        List<Thread> lookups = new ArrayList<>();
        DatagramSocket mine = null;
        try (DatagramSocket s = new DatagramSocket()) {
            mine = s;
            socket = s;
            if (scan != me) return;   // cancelled before the socket was there to close
            byte[] search = searchMessage().getBytes(StandardCharsets.US_ASCII);
            InetAddress to = InetAddress.getByName(group);
            long start = System.currentTimeMillis();
            int sent = 0;
            byte[] buf = new byte[4096];
            List<String> hosts = new ArrayList<>();
            while (scan == me) {
                long elapsed = System.currentTimeMillis() - start;
                if (elapsed >= SCAN_MS) break;
                if (sent < SEND_AT.length && elapsed >= SEND_AT[sent]) {
                    try {
                        s.send(new DatagramPacket(search, search.length, to, port));
                    } catch (IOException ignored) {
                        // no network yet: the next send may work
                    }
                    sent++;
                }
                long next = sent < SEND_AT.length ? SEND_AT[sent] : SCAN_MS;
                s.setSoTimeout((int) Math.max(50, Math.min(250, next - elapsed)));
                DatagramPacket packet = new DatagramPacket(buf, buf.length);
                try {
                    s.receive(packet);
                } catch (SocketTimeoutException e) {
                    continue;
                }
                if (!(packet.getAddress() instanceof Inet4Address)) continue;
                Map<String, String> h = parseResponse(new String(packet.getData(), 0, packet.getLength(),
                        StandardCharsets.ISO_8859_1));
                if (h == null || !isLgTv(h)) continue;
                String host = packet.getAddress().getHostAddress();
                if (hosts.contains(host)) continue;
                hosts.add(host);
                String location = h.get("location");
                Thread lookup = new Thread(() -> {
                    Found f = describe(host, location);
                    synchronized (all) {
                        all.add(f);
                    }
                    if (scan == me) listener.found(f);
                }, "lg-describe");
                lookup.setDaemon(true);
                lookups.add(lookup);
                lookup.start();
            }
        } catch (IOException e) {
            // closed by cancel(), or no socket
        } finally {
            if (socket == mine) socket = null;   // a newer scan may have its own by now
        }
        for (Thread t : lookups) {
            try {
                t.join(2500);
            } catch (InterruptedException e) {
                return;
            }
        }
        if (scan != me) return;
        scan = null;
        List<Found> copy;
        synchronized (all) {
            copy = new ArrayList<>(all);
        }
        copy.sort((x, y) -> Integer.compare(last(x.host), last(y.host)));
        listener.done(copy);
    }

    private static int last(String host) {
        try {
            return Integer.parseInt(host.substring(host.lastIndexOf('.') + 1));
        } catch (RuntimeException e) {
            return 0;
        }
    }

    /** The headers of an SSDP answer (names in lower case), or null when it is not a 200 answer. */
    static Map<String, String> parseResponse(String text) {
        String[] lines = text.split("\r?\n");
        if (lines.length == 0 || !lines[0].toUpperCase(Locale.US).startsWith("HTTP/") || !lines[0].contains(" 200")) {
            return null;
        }
        Map<String, String> h = new HashMap<>();
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon <= 0) continue;
            h.put(lines[i].substring(0, colon).trim().toLowerCase(Locale.US), lines[i].substring(colon + 1).trim());
        }
        return h;
    }

    /** The answer is for LG's second-screen service (an answer to another search may come in too). */
    static boolean isLgTv(Map<String, String> h) {
        String st = h.getOrDefault("st", "") + " " + h.getOrDefault("usn", "");
        return st.contains("webos-second-screen");
    }

    /** The TV with its name from its UPnP description (or "LG TV" when that does not answer in time). */
    static Found describe(String host, String location) {
        String xml = location == null ? null : httpGet(location, 1500);
        String name = xml == null ? "" : xmlValue(xml, "friendlyName");
        String model = xml == null ? "" : xmlValue(xml, "modelName");
        if (name.isEmpty()) name = model.isEmpty() ? "LG TV" : "LG " + model;
        return new Found(host, name, model);
    }

    /** The text of the first <tag>, unescaped, or "". */
    static String xmlValue(String xml, String tag) {
        Matcher m = Pattern.compile("<(?:\\w+:)?" + tag + ">([^<]*)</").matcher(xml);
        if (!m.find()) return "";
        return m.group(1).trim().replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
                .replace("&apos;", "'").replace("&amp;", "&");
    }

    /** A small HTTP GET (the description is on the local network, plain HTTP). Null on any failure. */
    static String httpGet(String url, int timeoutMs) {
        Matcher m = Pattern.compile("(?i)http://([^/:]+)(?::(\\d+))?(/.*)?").matcher(url.trim());
        if (!m.matches()) return null;
        String host = m.group(1);
        int port = m.group(2) != null ? Integer.parseInt(m.group(2)) : 80;
        String path = m.group(3) != null ? m.group(3) : "/";
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host, port), timeoutMs);
            s.setSoTimeout(timeoutMs);
            OutputStream out = s.getOutputStream();
            // HTTP/1.0: no chunked body to undo
            out.write(("GET " + path + " HTTP/1.0\r\nHost: " + host + ":" + port + "\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            out.flush();
            InputStream in = s.getInputStream();
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                b.write(buf, 0, n);
                if (b.size() > 256 * 1024) break;
            }
            String text = b.toString("UTF-8");
            int body = text.indexOf("\r\n\r\n");
            if (!text.startsWith("HTTP/") || !text.substring(0, Math.max(0, text.indexOf('\r'))).contains(" 200")) {
                return null;
            }
            return body < 0 ? "" : text.substring(body + 4);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }
}
