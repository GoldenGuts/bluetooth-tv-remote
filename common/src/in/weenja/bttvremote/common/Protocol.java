package in.weenja.bttvremote.common;

/**
 * Messages between the screens (CoreClient) and the Bluetooth link service (ble.LinkService, the GATT server).
 * Both live in the remote app; the service is not exported.
 */
public final class Protocol {

    private Protocol() {
    }

    /** Donations: the browser opens it. The app talks only to the TV (and to a box on the local network). */
    public static final String SPONSOR_URL = "https://github.com/sponsors/GoldenGuts";

    // ---- client -> link ----

    /** replyTo gets STATUS now and on each change. */
    public static final int MSG_REGISTER = 1;
    public static final int MSG_UNREGISTER = 2;
    /** arg1 = action, arg2 = token (0 = no reply). Reply: RESULT. */
    public static final int MSG_ACTION = 3;
    /** data "text". arg2 = token. Reply: RESULT. */
    public static final int MSG_TEXT = 4;
    /** Any key: arg1 = report id (1 keyboard, 2 consumer), data "press" = the press bytes. arg2 = token. Reply: RESULT. */
    public static final int MSG_KEY = 5;
    /** arg1 = TV type (TV_LG, TV_ANDROID). The link keeps it for shortcut keys. */
    public static final int MSG_SET_TV = 6;
    /**
     * arg1 = 1: the remote is on screen, so the link advertises until the TV connects (at most ADVERTISE_MS,
     * again after a disconnect). arg1 = 0: the remote left the screen, advertising stops.
     */
    public static final int MSG_ADVERTISE = 7;
    /**
     * arg1 = 1: a pairing screen is open (the setup's Bluetooth step, Bluetooth link). The link advertises without
     * a time limit until a TV connects, and a TV that subscribes now becomes the remembered TV. arg1 = 0: closed.
     */
    public static final int MSG_PAIR_SCREEN = 8;
    /** Forget the remembered TV: its address, name and pairing handle. The link to it closes. */
    public static final int MSG_FORGET = 9;
    /** data "address": keys go to this connected device, and it becomes the remembered TV. */
    public static final int MSG_SELECT_HOST = 12;
    /** One advertising window. Without a TV link the phone stops advertising after it, to save battery. */
    public static final long ADVERTISE_MS = 60_000;

    /** LG webOS: Home = Win key, Back = Escape (tested on an LG G5). */
    public static final int TV_LG = 0;
    /** Android TV, Google TV, Fire TV: Home and Back are consumer keys (not tested). */
    public static final int TV_ANDROID = 1;

    // ---- link -> client ----

    /**
     * arg1 = state, arg2 = flags, data: "host" (name), "address", "log" (recent lines). The remembered TV is in the
     * link's preferences (LinkService.pairedName), so the screens can show it before the service runs.
     */
    public static final int MSG_STATUS = 10;
    /** arg1 = token, arg2 = 1 if the stack accepted the report, else 0. */
    public static final int MSG_RESULT = 11;

    public static final int STATE_OFF = 0;        // Bluetooth off or no permission
    public static final int STATE_WAITING = 1;    // no host (FLAG_ADVERTISING: the TV can connect now)
    public static final int STATE_CONNECTED = 2;  // host selected, reports go out

    public static final int FLAG_FOREGROUND = 1;  // the link service runs in the foreground
    /** The HID service handle differs from the handle at pairing: the TV will not find the keys. */
    public static final int FLAG_STALE = 2;
    /** The phone advertises: the TV can find it and connect. Without it, the link is idle until a key or the remote. */
    public static final int FLAG_ADVERTISING = 4;
    /** A device pairs (bonds) with the phone right now: the TV and the phone show a number to accept. */
    public static final int FLAG_BONDING = 8;

    // ---- logical actions ----

    public static final int UP = 1;
    public static final int DOWN = 2;
    public static final int LEFT = 3;
    public static final int RIGHT = 4;
    public static final int OK = 5;
    public static final int BACK = 6;
    public static final int HOME = 7;
    public static final int SETTINGS = 8;
    public static final int INPUT = 9;
    public static final int VOLUME_UP = 10;
    public static final int VOLUME_DOWN = 11;
    public static final int MUTE = 12;
    public static final int PLAY_PAUSE = 13;
    public static final int REWIND = 14;
    public static final int FAST_FORWARD = 15;
    public static final int POWER = 16;

    private static final String[] NAMES = {"?", "up", "down", "left", "right", "ok", "back", "home", "settings",
            "input", "volume_up", "volume_down", "mute", "play_pause", "rewind", "fast_forward", "power"};

    public static String name(int action) {
        return action > 0 && action < NAMES.length ? NAMES[action] : "?";
    }

    /** For deep links: bttvremote://key/home. Returns 0 if unknown. */
    public static int action(String name) {
        for (int i = 1; i < NAMES.length; i++) if (NAMES[i].equals(name)) return i;
        return 0;
    }
}
