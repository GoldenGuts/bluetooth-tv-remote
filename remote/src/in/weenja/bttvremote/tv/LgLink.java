package in.weenja.bttvremote.tv;

import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.NoRouteToHostException;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SSLException;

import in.weenja.bttvremote.common.Protocol;

/**
 * The Wi-Fi link to an LG TV (webOS): the TV's own remote-app API, the one LG's ThinQ app uses. A port of the
 * iPhone app's TVLink. JSON requests ("ssap://...") go over a WebSocket (ws on port 3000, or wss on 3001 when the
 * firmware asks for TLS). The first time, the TV shows a prompt; OK on the TV remote gives a client key that later
 * connections show, so the pairing survives app updates. Buttons and the mouse pointer go over a second WebSocket
 * that the TV names. A TV that is off is woken with Wake-on-LAN (needs "Turn on via Wi-Fi" on the TV).
 *
 * Same shape as BoxLink: start(host) connects and stays connected (it reconnects by itself) until stop(); keys
 * pressed while it connects wait up to 1.5 s. Listener and Result calls go through the callbacks executor (the main
 * thread in the app). No Android classes: the desktop tests run it against ios/scripts/mock-box.py.
 */
public final class LgLink {

    public interface Listener {
        void status(int state, String detail);

        /** A text field on the TV took focus (true) or lost it. */
        default void keyboard(boolean open) {
        }
    }

    public interface Result {
        void done(boolean ok);
    }

    public static final int OFF = 0;          // not started
    public static final int WAITING = 1;      // no link; tries again soon (detail says why)
    public static final int CONNECTED = 2;
    public static final int CONNECTING = 3;
    /** The TV shows its prompt: the person has to accept it with OK on the TV remote. */
    public static final int PAIRING = 4;

    /** The folder in the app's files dir for the pairing. */
    public static final String DIR = "lg";

    static final int WS_PORT = 3000, WSS_PORT = 3001;
    /** Wake-on-LAN goes to this UDP port (the desktop test uses another: port 9 needs root on the Mac). */
    public static volatile int wolPort = Wol.PORT;
    /** Keys pressed while the link connects wait this long, then fail. */
    private static final long QUEUE_MS = 1500;
    /** A request the TV does not answer in this time failed. */
    private static final long REQUEST_MS = 5000;
    private static final int CONNECT_MS = 4000;
    /** After registration: no bytes for this long = a dead link (the power-state check below answers every 10 s). */
    private static final int IDLE_MS = 30_000;
    private static final long KEEPALIVE_MS = 10_000;
    /** After a wake: try to connect at least every second for this long (the TV takes a few seconds to boot). */
    private static final long WAKE_RETRY_MS = 30_000;

    static final String POINTER_SOCKET = "com.webos.service.networkinput/getPointerInputSocket";
    static final String POWER_STATE = "com.webos.service.tvpower/power/getPowerState";
    private static final Map<String, Object> EMPTY = Collections.emptyMap();

    /** The permissions this remote asks for (the same list as the iPhone app). */
    static final String[] PERMISSIONS = {
            "APP_TO_APP", "CLOSE", "CONTROL_AUDIO", "CONTROL_DISPLAY", "CONTROL_INPUT_JOYSTICK",
            "CONTROL_INPUT_MEDIA_PLAYBACK", "CONTROL_INPUT_MEDIA_RECORDING", "CONTROL_INPUT_TEXT",
            "CONTROL_INPUT_TV", "CONTROL_MOUSE_AND_KEYBOARD", "CONTROL_POWER", "CONTROL_TV_SCREEN",
            "LAUNCH", "LAUNCH_WEBAPP", "READ_APP_STATUS", "READ_COUNTRY_INFO", "READ_CURRENT_CHANNEL",
            "READ_INPUT_DEVICE_LIST", "READ_INSTALLED_APPS", "READ_LGE_SDX", "READ_LGE_TV_INPUT_EVENTS",
            "READ_NETWORK_STATE", "READ_NOTIFICATIONS", "READ_POWER_STATE", "READ_RUNNING_APPS",
            "READ_SETTINGS", "READ_TV_CHANNEL_LIST", "READ_TV_CURRENT_TIME", "READ_UPDATE_INFO", "SEARCH",
            "TEST_OPEN", "TEST_PROTECTED", "TEST_SECURE", "UPDATE_FROM_REMOTE_APP",
            "WRITE_NOTIFICATION_ALERT", "WRITE_NOTIFICATION_TOAST", "WRITE_SETTINGS",
    };

    /** An answer to a request: the payload, or null on an error or no answer. */
    private interface Reply {
        void got(Map<String, Object> payload);
    }

    private static final class Pending {
        final Runnable run;
        final Result result;
        final long deadline;

        Pending(Runnable run, Result result, long deadline) {
            this.run = run;
            this.result = result;
            this.deadline = deadline;
        }
    }

    /** The registration was refused (the person said no, or the prompt timed out). */
    private static final class RefusedException extends IOException {
        RefusedException(String message) {
            super(message);
        }
    }

    private final LgStore store;
    private final Executor callbacks;
    private final Listener listener;
    /** Writes in order (network writes must not run on Android's main thread); also the timers. */
    private final ScheduledThreadPoolExecutor writer;
    private final Object lock = new Object();

    // guarded by lock
    private String host = "";
    private int generation;
    private boolean started;
    /** The person refused the prompt: no new prompt until start() again. */
    private boolean refused;
    private WebSocket main;
    private WebSocket pointer;
    /** The session that got its "registered" (a second one must not open a second pointer socket). */
    private WebSocket registeredOn;
    private int nextId = 1;
    /** Requests waiting for an answer, and subscriptions (they answer more than once). */
    private final Map<String, Reply> replies = new HashMap<>();
    private final Set<String> subscriptions = new HashSet<>();
    private final ArrayDeque<Pending> queue = new ArrayDeque<>();

    private volatile boolean ready;
    private volatile long wokenAt = -WAKE_RETRY_MS;
    /** What plays on the TV (from its foreground app), null = not known: Play/Pause follows it. */
    private volatile Boolean playing;
    // touchpad pointer remainder, the caller's thread only
    private float restX, restY;

    public volatile int state = OFF;
    public volatile String detail = "";
    /** The TV name, e.g. "LG OLED65G5PUA" (saved at pairing, so it is known before the link is up). */
    public volatile String model;
    /** The TV's power state: "Active", "Active Standby", "Screen Off", "Suspend", or "" (not known yet). */
    public volatile String power = "";

    public LgLink(File dir, Executor callbacks, Listener listener) {
        this.store = new LgStore(dir);
        this.callbacks = callbacks;
        this.listener = listener;
        this.model = store.name();
        writer = new ScheduledThreadPoolExecutor(1, r -> {
            Thread t = new Thread(r, "lg-writer");
            t.setDaemon(true);
            return t;
        });
        writer.setKeepAliveTime(10, TimeUnit.SECONDS);
        writer.allowCoreThreadTimeOut(true);
    }

    // ---- what is saved ----

    /** The TV gave this phone a client key (the prompt was accepted once). */
    public static boolean paired(File dir) {
        return new LgStore(dir).key() != null;
    }

    /** The TV name saved at pairing, or "". */
    public static String savedName(File dir) {
        return new LgStore(dir).name();
    }

    /** The TV's MAC addresses saved at pairing (for Wake-on-LAN). */
    public static List<String> savedMacs(File dir) {
        return new LgStore(dir).macs();
    }

    /** Forgets the client key, the MAC addresses and the name: the next connection shows the prompt again. */
    public static void forget(File dir) {
        new LgStore(dir).clear();
    }

    /** An LG TV answers on its remote-app ports (3001, then 3000). Blocks up to 3 s: not on the main thread. */
    public static boolean at(String host) {
        return open(host, WSS_PORT) || open(host, WS_PORT);
    }

    private static boolean open(String host, int port) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host, port), 1500);
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    // ---- start and stop ----

    /** Connects and stays connected until stop(). Same host again: tries again now if it waits (or was refused). */
    public void start(String host) {
        List<Runnable> after;
        synchronized (lock) {
            refused = false;
            if (started && host.equals(this.host)) {
                lock.notifyAll();
                return;
            }
            after = stopLocked();
            this.host = host;
            started = true;
            int gen = ++generation;
            Thread t = new Thread(() -> run(gen), "lg-link");
            t.setDaemon(true);
            t.start();
        }
        for (Runnable r : after) r.run();
    }

    public void stop() {
        List<Runnable> after;
        synchronized (lock) {
            if (!started) return;
            after = stopLocked();
            setStateLocked(OFF, "");
        }
        for (Runnable r : after) r.run();
    }

    /** The address given to start(), or "". */
    public String host() {
        synchronized (lock) {
            return host;
        }
    }

    public boolean isConnected() {
        return ready;
    }

    public boolean hasPointer() {
        synchronized (lock) {
            return ready && pointer != null;
        }
    }

    /** The TV is in standby: the link works, the screen is off. */
    public boolean standby() {
        String p = power;
        return ready && ("Active Standby".equals(p) || "Suspend".equals(p) || "Power Off".equals(p));
    }

    // ---- keys ----

    /** A remote action (Protocol.UP ... Protocol.POWER). POWER: off when the TV is on, else Wake-on-LAN. */
    public void send(int action, Result r) {
        Result done = onCallbacks(r);
        if (action == Protocol.POWER) {
            if (ready && !standby()) turnOff(r);
            else done.done(wake());
            return;
        }
        String name = button(action);
        if (name == null) {
            done.done(false);
            return;
        }
        String message = buttonMessage(name);
        submit(() -> pointerSend(message, done), done);
    }

    /** Text into the focused text field on the TV. */
    public void text(String text, Result r) {
        Result done = onCallbacks(r);
        Map<String, Object> p = new HashMap<>();
        p.put("text", text);
        p.put("replace", 0);
        submit(() -> request("com.webos.service.ime/insertText", p, done), done);
    }

    /** Deletes n characters before the cursor. */
    public void delete(int n, Result r) {
        if (n <= 0) return;
        Result done = onCallbacks(r);
        Map<String, Object> p = new HashMap<>();
        p.put("count", n);
        submit(() -> request("com.webos.service.ime/deleteCharacters", p, done), done);
    }

    public void enter(Result r) {
        Result done = onCallbacks(r);
        submit(() -> request("com.webos.service.ime/sendEnterKey", EMPTY, done), done);
    }

    /** Turns the TV off (ssap://system/turnOff). */
    public void turnOff(Result r) {
        Result done = onCallbacks(r);
        submit(() -> request("system/turnOff", EMPTY, done), done);
    }

    /**
     * Turns the TV on: Wake-on-LAN to its address and the subnet (with the MAC saved at pairing), a turn-on request
     * when the link is up in standby, and a new connection attempt now (and every second for a while). False when
     * no packet could go out: no MAC address saved yet, or no address.
     */
    public boolean wake() {
        String h;
        synchronized (lock) {
            h = host;
            wokenAt = now();
            lock.notifyAll();   // connect again soon: the TV takes a few seconds
        }
        if (ready) writer.execute(() -> request("system/turnOn", EMPTY, null));
        List<String> macs = store.macs();
        if (h.isEmpty() || macs.isEmpty()) return false;
        int port = wolPort;
        writer.execute(() -> Wol.send(h, macs, port));
        return true;
    }

    /** Moves the TV's mouse pointer, in TV pixels. */
    public void pointerMove(int dx, int dy) {
        if (!ready || (dx == 0 && dy == 0)) return;
        String message = "type:move\ndx:" + dx + "\ndy:" + dy + "\ndown:0\n\n";
        writer.execute(() -> {
            WebSocket p;
            synchronized (lock) {
                p = pointer;
            }
            if (p != null) p.sendText(message);
        });
    }

    /** Moves the pointer by a part of the screen (1 = the full width or height of a 1920 x 1080 screen). */
    public void pointerMoveScreen(float fx, float fy) {
        restX += fx * 1920;
        restY += fy * 1080;
        int dx = (int) restX, dy = (int) restY;
        restX -= dx;
        restY -= dy;
        pointerMove(dx, dy);
    }

    public void pointerClick(Result r) {
        Result done = onCallbacks(r);
        submit(() -> pointerSend("type:click\n\n", done), done);
    }

    /** Wheel steps: up is negative. */
    public void scroll(int steps, Result r) {
        Result done = onCallbacks(r);
        String message = "type:scroll\ndx:0\ndy:" + steps * 40 + "\n\n";
        submit(() -> pointerSend(message, done), done);
    }

    /** The LG button for an action. Play/Pause follows the player state when the TV tells it. */
    private String button(int action) {
        if (action != Protocol.PLAY_PAUSE) return buttonName(action);
        Boolean p = playing;
        boolean pause = p == null || p;
        playing = !pause;
        return pause ? "PAUSE" : "PLAY";
    }

    /** The button names of the pointer socket (Play/Pause: see button()). */
    static String buttonName(int action) {
        switch (action) {
            case Protocol.UP: return "UP";
            case Protocol.DOWN: return "DOWN";
            case Protocol.LEFT: return "LEFT";
            case Protocol.RIGHT: return "RIGHT";
            case Protocol.OK: return "ENTER";
            case Protocol.BACK: return "BACK";
            case Protocol.HOME: return "HOME";
            case Protocol.SETTINGS: return "MENU";        // quick settings, like the remote's gear key
            case Protocol.INPUT: return "INPUT_HUB";      // the inputs on the home dashboard
            case Protocol.VOLUME_UP: return "VOLUMEUP";
            case Protocol.VOLUME_DOWN: return "VOLUMEDOWN";
            case Protocol.MUTE: return "MUTE";
            case Protocol.REWIND: return "REWIND";
            case Protocol.FAST_FORWARD: return "FASTFORWARD";
            default: return null;
        }
    }

    static String buttonMessage(String name) {
        return "type:button\nname:" + name + "\n\n";
    }

    private void pointerSend(String message, Result done) {
        WebSocket p;
        synchronized (lock) {
            p = pointer;
        }
        if (p == null) {
            done.done(false);
            return;
        }
        boolean ok = p.sendText(message);
        if (!ok) dropSession();
        done.done(ok);
    }

    /** Runs now when the link is up; else waits up to 1.5 s for it. */
    private void submit(Runnable run, Result done) {
        boolean now = false, fail = false;
        synchronized (lock) {
            if (ready) {
                now = true;
            } else if (!started) {
                fail = true;
            } else {
                queue.add(new Pending(run, done, now() + QUEUE_MS));
                lock.notifyAll();   // the session loop tries again at once
            }
        }
        if (now) writer.execute(run);
        else if (fail) done.done(false);
        else writer.schedule(this::expire, QUEUE_MS + 20, TimeUnit.MILLISECONDS);
    }

    private void expire() {
        List<Result> late = new ArrayList<>();
        synchronized (lock) {
            long now = now();
            while (!queue.isEmpty() && queue.peek().deadline <= now) late.add(queue.poll().result);
        }
        for (Result r : late) r.done(false);
    }

    /** The result on the callbacks executor (the app's main thread). */
    private Result onCallbacks(Result r) {
        return ok -> callbacks.execute(() -> {
            if (r != null) r.done(ok);
        });
    }

    private static long now() {
        return System.nanoTime() / 1_000_000;
    }

    // ---- requests ----

    private void request(String uri, Map<String, Object> payload, Result done) {
        request(uri, payload, false, reply -> {
            if (done != null) done.done(reply != null);
        });
    }

    /** A request (or a subscription: it answers on each change). Any thread. */
    private void request(String uri, Map<String, Object> payload, boolean subscribe, Reply reply) {
        WebSocket c;
        String id = null;
        synchronized (lock) {
            c = main;
            if (c != null) {
                id = String.valueOf(nextId++);
                replies.put(id, reply);
                if (subscribe) subscriptions.add(id);
            }
        }
        if (c == null) {
            reply.got(null);
            return;
        }
        String text = Json.write(requestMessage(id, subscribe, uri, payload));
        String key = id;
        writer.execute(() -> {
            if (c.sendText(text)) return;
            Reply r = take(key);
            if (r != null) r.got(null);
            dropSession();
        });
        if (!subscribe) {
            writer.schedule(() -> {
                Reply late = take(key);
                if (late != null) late.got(null);
            }, REQUEST_MS, TimeUnit.MILLISECONDS);
        }
    }

    static Map<String, Object> requestMessage(String id, boolean subscribe, String uri, Map<String, Object> payload) {
        Map<String, Object> m = new HashMap<>();
        m.put("id", id);
        m.put("type", subscribe ? "subscribe" : "request");
        m.put("uri", "ssap://" + uri);
        m.put("payload", payload);
        return m;
    }

    private Reply take(String id) {
        synchronized (lock) {
            subscriptions.remove(id);
            return replies.remove(id);
        }
    }

    /** The registration: the permissions this remote asks for, and the client key from an earlier prompt. */
    static Map<String, Object> registration(String clientKey) {
        Map<String, Object> manifest = new HashMap<>();
        manifest.put("manifestVersion", 1);
        manifest.put("appVersion", "1.1");
        manifest.put("permissions", Arrays.asList(PERMISSIONS));
        Map<String, Object> payload = new HashMap<>();
        payload.put("forcePairing", false);
        payload.put("pairingType", "PROMPT");
        payload.put("manifest", manifest);
        if (clientKey != null) payload.put("client-key", clientKey);
        Map<String, Object> m = new HashMap<>();
        m.put("id", "register_0");
        m.put("type", "register");
        m.put("payload", payload);
        return m;
    }

    /** The TV's MAC addresses from connectionmanager/getinfo (wired, then Wi-Fi; zeros left out). */
    static List<String> macs(Map<String, Object> info) {
        List<String> out = new ArrayList<>();
        if (info == null) return out;
        for (String k : new String[]{"wiredInfo", "wifiInfo"}) {
            Map<String, Object> m = Json.obj(info.get(k));
            String mac = m == null ? null : Json.str(m.get("macAddress"));
            if (mac != null && !mac.isEmpty() && !mac.equals("00:00:00:00:00:00")) out.add(mac);
        }
        return out;
    }

    /** The TV names its button socket with ws:// and port 3000; a TV that wants TLS takes it on wss:// and 3001. */
    static String pointerUrl(String path, boolean secure) {
        if (secure && path.startsWith("ws://")) {
            return "wss://" + path.substring(5).replace(":" + WS_PORT + "/", ":" + WSS_PORT + "/");
        }
        return path;
    }

    /**
     * The same, with the host the main link already reaches. The TV names its own address in the path, which can
     * differ from the one the phone uses (another interface, or a mapped address); the port and the path stay.
     */
    static String pointerUrl(String path, boolean secure, String host) {
        String url = pointerUrl(path, secure);
        if (host == null || host.isEmpty()) return url;
        int scheme = url.indexOf("://");
        if (scheme < 0) return url;
        int start = scheme + 3;
        int slash = url.indexOf('/', start);
        String authority = slash < 0 ? url.substring(start) : url.substring(start, slash);
        int colon = authority.startsWith("[") ? authority.indexOf("]:") + 1 : authority.lastIndexOf(':');
        String port = colon > 0 ? authority.substring(colon) : "";
        String h = host.contains(":") && !host.startsWith("[") ? "[" + host + "]" : host;
        return url.substring(0, start) + h + port + (slash < 0 ? "" : url.substring(slash));
    }

    // ---- the session ----

    private boolean alive(int gen) {
        synchronized (lock) {
            return started && gen == generation;
        }
    }

    private void run(int gen) {
        long delay = 500;
        while (alive(gen)) {
            try {
                session(gen);
                delay = 500;
            } catch (Exception e) {
                if (alive(gen)) report(gen, WAITING, reason(e));
            }
            dropConnections(gen);
            synchronized (lock) {
                if (!alive(gen)) break;
                try {
                    if (refused) {
                        while (refused && alive(gen)) lock.wait();   // until start() again (Settings → Pair again)
                    } else {
                        long wait = queue.isEmpty() ? delay : 200;   // keys wait: try again soon
                        if (now() - wokenAt < WAKE_RETRY_MS) wait = Math.min(wait, 1000);
                        lock.wait(wait);
                    }
                } catch (InterruptedException e) {
                    break;
                }
            }
            delay = Math.max(1000, Math.min(delay * 2, 10_000));
        }
    }

    static String reason(Exception e) {
        String m = String.valueOf(e.getMessage());
        if (e instanceof RefusedException) return e.getMessage();
        if (e instanceof SocketTimeoutException || e instanceof NoRouteToHostException) {
            return "the TV does not answer (off?)";
        }
        if (e instanceof ConnectException) {
            return m.contains("unreachable") ? "no Wi-Fi" : "the TV refused the link (off?)";
        }
        if (e instanceof EOFException) return "the TV closed the link";
        if (e instanceof SSLException) return "the TV refused the secure link";
        if (e instanceof UnknownHostException) return "unknown address";
        if (e instanceof SocketException) return "the TV closed the link";
        return e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
    }

    private void session(int gen) throws IOException {
        report(gen, CONNECTING, "");
        WebSocket c = openMain();
        synchronized (lock) {
            if (!alive(gen)) {
                c.close();
                return;
            }
            main = c;
        }
        c.setReadTimeout(0);   // the prompt on the TV may wait a while for the person
        if (!c.sendText(Json.write(registration(store.key())))) throw new EOFException("the TV closed the link");
        while (alive(gen)) {
            String text = c.readText();
            Map<String, Object> m;
            try {
                m = Json.obj(Json.parse(text));
            } catch (IllegalArgumentException e) {
                continue;
            }
            if (m != null) handle(m, gen, c);
        }
    }

    /** ws on 3000 first (older firmware), wss on 3001 when the TV wants TLS. The last way that worked goes first. */
    private WebSocket openMain() throws IOException {
        String h;
        synchronized (lock) {
            h = host;
        }
        String address = h.contains(":") ? "[" + h + "]" : h;
        boolean secureFirst = store.secure();
        IOException last = null;
        for (boolean secure : secureFirst ? new boolean[]{true, false} : new boolean[]{false, true}) {
            String url = (secure ? "wss://" : "ws://") + address + ":" + (secure ? WSS_PORT : WS_PORT) + "/";
            try {
                WebSocket c = WebSocket.open(url, CONNECT_MS);
                if (secure != store.secure()) store.put(LgStore.SECURE, String.valueOf(secure));
                return c;
            } catch (SocketTimeoutException e) {
                if (connectTimeout(e)) throw e;   // off or away: the other port will not answer either
                last = e;
            } catch (NoRouteToHostException | UnknownHostException e) {
                throw e;
            } catch (IOException e) {
                last = e;
            }
        }
        throw last;
    }

    /** The TCP connect timed out (the TV is off or away), not a read after it. */
    private static boolean connectTimeout(SocketTimeoutException e) {
        String m = String.valueOf(e.getMessage()).toLowerCase(java.util.Locale.US);
        return m.contains("connect");
    }

    private void handle(Map<String, Object> m, int gen, WebSocket c) throws IOException {
        String id = Json.str(m.get("id"));
        String type = Json.str(m.get("type"));
        if (type == null) type = "";
        Map<String, Object> payload = Json.obj(m.get("payload"));
        if ("register_0".equals(id)) {
            switch (type) {
                case "response":
                    if (payload != null && "PROMPT".equals(Json.str(payload.get("pairingType")))) {
                        report(gen, PAIRING, "accept the prompt on the TV (OK on the TV remote)");
                    }
                    return;
                case "registered":
                    String key = payload == null ? null : Json.str(payload.get("client-key"));
                    if (key != null && !key.isEmpty() && !key.equals(store.key())) store.put(LgStore.KEY, key);
                    registered(gen, c);
                    return;
                default:   // "error": the person said no, or the prompt timed out
                    String error = Json.str(m.get("error"));
                    synchronized (lock) {
                        if (gen == generation) refused = true;
                    }
                    throw new RefusedException("the TV refused this phone"
                            + (error == null || error.isEmpty() ? "" : " (" + error + ")") + ": pair again");
            }
        }
        if (id == null) return;
        Reply reply;
        synchronized (lock) {
            reply = replies.get(id);
            if (reply == null) return;
            if (!subscriptions.contains(id)) replies.remove(id);
        }
        boolean ok = !"error".equals(type) && !(payload != null && Boolean.FALSE.equals(payload.get("returnValue")));
        reply.got(ok ? (payload != null ? payload : new HashMap<>()) : null);
    }

    /** The TV knows this phone: open the button socket, then read the name, the MAC address and the power state. */
    private void registered(int gen, WebSocket c) {
        synchronized (lock) {
            if (!alive(gen) || main != c || registeredOn == c) return;
            registeredOn = c;
        }
        c.setReadTimeout(IDLE_MS);
        request(POINTER_SOCKET, EMPTY, false, reply -> {
            if (!alive(gen)) return;
            String path = reply == null ? null : Json.str(reply.get("socketPath"));
            if (path == null || path.isEmpty()) {
                drop(c);
                return;
            }
            String url = pointerUrl(path, store.secure(), host());
            Thread t = new Thread(() -> openPointer(url, gen, c), "lg-pointer");
            t.setDaemon(true);
            t.start();
        });
        request("system/getSystemInfo", EMPTY, false, info -> {
            String name = info == null ? null : Json.str(info.get("modelName"));
            if (name == null || name.isEmpty()) return;
            model = "LG " + name;
            if (!model.equals(store.name())) store.put(LgStore.NAME, model);
        });
        request("com.webos.service.connectionmanager/getinfo", EMPTY, false, info -> {
            List<String> found = macs(info);
            if (!found.isEmpty() && !found.equals(store.macs())) store.macs(found);
        });
        request(POWER_STATE, EMPTY, true, s -> {
            String p = s == null ? null : Json.str(s.get("state"));
            if (p == null) return;
            power = p;
            if (ready) report(gen, CONNECTED, standby() ? "standby" : "");
        });
        request("com.webos.media/getForegroundAppInfo", EMPTY, true, info -> {
            List<Object> apps = Json.list(info == null ? null : info.get("foregroundAppInfo"));
            Map<String, Object> first = apps.isEmpty() ? null : Json.obj(apps.get(0));
            String ps = first == null ? null : Json.str(first.get("playState"));
            if (ps != null) playing = ps.equals("playing");
        });
        request("com.webos.service.ime/registerRemoteKeyboard", EMPTY, true, info -> {
            Map<String, Object> widget = info == null ? null : Json.obj(info.get("currentWidget"));
            if (widget == null || !alive(gen)) return;
            boolean focus = Boolean.TRUE.equals(widget.get("focus"));
            callbacks.execute(() -> listener.keyboard(focus));
        });
        // A check every 10 s keeps the link known to be alive (the read timeout closes a dead one)
        writer.schedule(new Runnable() {
            @Override
            public void run() {
                synchronized (lock) {
                    if (!alive(gen) || main != c) return;
                }
                request(POWER_STATE, EMPTY, false, x -> { });
                writer.schedule(this, KEEPALIVE_MS, TimeUnit.MILLISECONDS);
            }
        }, KEEPALIVE_MS, TimeUnit.MILLISECONDS);
    }

    private void openPointer(String url, int gen, WebSocket session) {
        WebSocket p;
        try {
            p = WebSocket.open(url, CONNECT_MS);
        } catch (IOException e) {
            drop(session);
            return;
        }
        synchronized (lock) {
            if (!alive(gen) || main != session) {
                p.close();
                return;
            }
            pointer = p;
        }
        becomeReady(gen);
        // The socket sends nothing; a read ends when it closes, and then the link connects again
        try {
            while (true) p.readText();
        } catch (IOException e) {
            boolean mine;
            synchronized (lock) {
                mine = pointer == p;
            }
            if (mine) drop(session);
        }
    }

    /** The link works: run the keys that waited. */
    private void becomeReady(int gen) {
        List<Pending> waiting;
        synchronized (lock) {
            if (!alive(gen)) return;
            ready = true;
            waiting = new ArrayList<>(queue);
            queue.clear();
            setStateLocked(CONNECTED, standby() ? "standby" : "");
        }
        long now = now();
        for (Pending p : waiting) {
            if (p.deadline > now) writer.execute(p.run);
            else p.result.done(false);
        }
    }

    /** Something broke: close this session's socket, and the session loop connects again. */
    private void drop(WebSocket session) {
        synchronized (lock) {
            if (main != session) return;
        }
        session.close();
    }

    private void dropSession() {
        WebSocket m;
        synchronized (lock) {
            m = main;
        }
        if (m != null) m.close();
    }

    /** After a session: close it, fail its requests. Nothing to do when stop() or start() already cleaned up. */
    private void dropConnections(int gen) {
        WebSocket m, p;
        List<Reply> waiting;
        synchronized (lock) {
            if (gen != generation) return;
            ready = false;
            m = main;
            p = pointer;
            main = null;
            pointer = null;
            registeredOn = null;
            waiting = new ArrayList<>(replies.values());
            replies.clear();
            subscriptions.clear();
        }
        if (m != null) m.close();
        if (p != null) p.close();
        for (Reply r : waiting) r.got(null);
    }

    /** Ends the current generation. Returns what to run after the lock: closing sockets and failing waiters. */
    private List<Runnable> stopLocked() {
        List<Runnable> after = new ArrayList<>();
        started = false;
        generation++;
        ready = false;
        WebSocket m = main, p = pointer;
        main = null;
        pointer = null;
        registeredOn = null;
        if (m != null || p != null) {
            // Not on the caller's thread: stop() runs on Android's main thread, and closing a TLS socket may write
            after.add(() -> {
                Thread t = new Thread(() -> {
                    if (m != null) m.close();
                    if (p != null) p.close();
                }, "lg-close");
                t.setDaemon(true);
                t.start();
            });
        }
        List<Reply> waiting = new ArrayList<>(replies.values());
        replies.clear();
        subscriptions.clear();
        for (Reply r : waiting) after.add(() -> r.got(null));
        while (!queue.isEmpty()) {
            Result r = queue.poll().result;
            after.add(() -> r.done(false));
        }
        lock.notifyAll();
        return after;
    }

    /** The state, for this generation only (a stopped or restarted link ignores its old session thread). */
    private void report(int gen, int s, String d) {
        synchronized (lock) {
            if (!started || gen != generation) return;
            setStateLocked(s, d);
        }
    }

    private void setStateLocked(int s, String d) {
        if (state == s && detail.equals(d)) return;
        state = s;
        detail = d;
        callbacks.execute(() -> listener.status(s, d));
    }
}
