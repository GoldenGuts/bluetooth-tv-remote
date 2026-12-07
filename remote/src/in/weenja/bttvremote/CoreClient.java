package in.weenja.bttvremote;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.provider.Settings;
import android.util.SparseArray;

import in.weenja.bttvremote.ble.LinkService;
import in.weenja.bttvremote.common.Protocol;

/**
 * The link to the Bluetooth keyboard service of this app (ble.LinkService). Every send gets an answer: the
 * result, or "failed" after a timeout. Also the helpers of the pairing screens: permissions, the remembered TV,
 * and the old companion app that is no longer needed.
 */
final class CoreClient {

    interface Listener {
        void status(int state, int flags, Bundle data);
    }

    interface Result {
        void done(boolean ok);
    }

    /** Runtime permissions of the Bluetooth link. Notifications only show the link's status; the link runs without. */
    static final String[] PERMISSIONS = {Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.POST_NOTIFICATIONS};

    /** The old companion app (up to remote 1.2). It held the Bluetooth link; this app does now. */
    static final String OLD_CORE_PACKAGE = "in.weenja.bttvremote.core";
    static final String OLD_CORE_TITLE = "Uninstall Remote Core";
    static final String OLD_CORE_TEXT = "Remote Core is no longer needed: this app now holds the Bluetooth link "
            + "itself. Two Bluetooth keyboards on one phone confuse the TV, so uninstall Remote Core, then pair "
            + "the TV again (••• → Bluetooth link).";

    /** No answer in this time = the key did not go out. */
    private static final long RESULT_TIMEOUT_MS = 150;

    // Keys in the link's preferences (LinkService.PREFS), for the screens only.
    /** true: this install used the old two-app setup (or set up the remote before 1.3), so the TV must pair once more. */
    private static final String KEY_MOVED = "movedFromCore";
    private static final String KEY_OLD_CORE_SHOWN = "oldCoreNoticeShown";
    private static final String KEY_PAIR_SHOWN = "pairNoticeShown";
    private static final String KEY_ASKED = "bluetoothAsked";

    private final Context context;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final SparseArray<Result> pending = new SparseArray<>();
    private final Messenger replies;

    private Messenger core;
    private boolean bound;
    private boolean startRequested;
    private boolean onScreen;
    private boolean pairScreen;
    private int nextToken = 1;

    /** Sent to the link on each connect, so it uses the right key map. */
    int tvType = Protocol.TV_LG;

    int state = Protocol.STATE_OFF;
    int flags;
    Bundle data = new Bundle();

    CoreClient(Context context, Listener listener) {
        this.context = context;
        this.listener = listener;
        noteInstall(context);
        replies = new Messenger(new Handler(Looper.getMainLooper()) {
            @Override
            public void handleMessage(Message msg) {
                if (msg.what == Protocol.MSG_STATUS) {
                    state = msg.arg1;
                    flags = msg.arg2;
                    data = msg.getData();
                    if ((flags & Protocol.FLAG_FOREGROUND) == 0) startCore();
                    listener.status(state, flags, data);
                } else if (msg.what == Protocol.MSG_RESULT) {
                    finish(msg.arg1, msg.arg2 == 1);
                }
            }
        });
    }

    /** Binds to the link service of this app. Never asks for anything: without permission the link stays off. */
    boolean bind() {
        if (bound) return true;
        try {
            bound = context.bindService(new Intent(context, LinkService.class), connection, Context.BIND_AUTO_CREATE);
        } catch (SecurityException e) {
            bound = false;
        }
        return bound;
    }

    void unbind() {
        if (!bound) return;
        if (core != null) post(Message.obtain(null, Protocol.MSG_UNREGISTER));
        context.unbindService(connection);
        bound = false;
        core = null;
        state = Protocol.STATE_OFF;
        flags = 0;
        startRequested = false;   // the next bind may start the link again (the TV link changed back to Bluetooth)
    }

    boolean isConnected() {
        return core != null && state == Protocol.STATE_CONNECTED;
    }

    void send(int action, Result result) {
        Message m = Message.obtain(null, Protocol.MSG_ACTION, action, track(result));
        if (!post(m)) finishLater(m.arg2);
    }

    void text(String text, Result result) {
        Message m = Message.obtain(null, Protocol.MSG_TEXT, 0, track(result));
        Bundle b = new Bundle();
        b.putString("text", text);
        m.setData(b);
        if (!post(m)) finishLater(m.arg2);
    }

    /** The remote is on screen: the link advertises so the TV can connect. Off saves battery. */
    void onScreen(boolean on) {
        onScreen = on;
        post(Message.obtain(null, Protocol.MSG_ADVERTISE, on ? 1 : 0, 0));
    }

    /** A pairing screen is open: the link advertises until a TV connects, and remembers a newly paired TV. */
    void pairScreen(boolean on) {
        pairScreen = on;
        post(Message.obtain(null, Protocol.MSG_PAIR_SCREEN, on ? 1 : 0, 0));
    }

    void setTv(int type) {
        tvType = type;
        post(Message.obtain(null, Protocol.MSG_SET_TV, type, 0));
    }

    /** Any key report (1 = keyboard, 2 = consumer). */
    void key(int reportId, byte[] press, Result result) {
        Message m = Message.obtain(null, Protocol.MSG_KEY, reportId, track(result));
        Bundle b = new Bundle();
        b.putByteArray("press", press);
        m.setData(b);
        if (!post(m)) finishLater(m.arg2);
    }

    /** Forget the remembered TV (the link to it closes). */
    void forget() {
        post(Message.obtain(null, Protocol.MSG_FORGET));
    }

    /** Keys go to this connected device; it becomes the remembered TV. */
    void select(String address) {
        Message m = Message.obtain(null, Protocol.MSG_SELECT_HOST);
        Bundle b = new Bundle();
        b.putString("address", address);
        m.setData(b);
        post(m);
    }

    /** Name of the TV paired with this app, or null. */
    String pairedName() {
        return LinkService.pairedName(context);
    }

    /**
     * The link service runs in the foreground, so it outlives the screens. This app's visible screen starts it
     * (each status without FLAG_FOREGROUND, and onResume: Bluetooth may have been allowed in the system settings).
     * A connectedDevice service needs the Bluetooth permission first, so without it nothing starts.
     */
    void startCore() {
        if (startRequested || (flags & Protocol.FLAG_FOREGROUND) != 0 || !hasPermissions(context)) return;
        startRequested = true;
        try {
            context.startForegroundService(new Intent(context, LinkService.class));
        } catch (RuntimeException e) {
            startRequested = false;   // not in the foreground right now: the next status tries again
        }
    }

    private int track(Result result) {
        int token = nextToken++;
        if (nextToken == Integer.MAX_VALUE) nextToken = 1;
        pending.put(token, result != null ? result : ok -> { });
        main.postDelayed(() -> finish(token, false), RESULT_TIMEOUT_MS);
        return token;
    }

    private void finishLater(int token) {
        main.post(() -> finish(token, false));
    }

    private void finish(int token, boolean ok) {
        Result r = pending.get(token);
        if (r == null) return;
        pending.remove(token);
        r.done(ok);
    }

    private boolean post(Message m) {
        if (core == null) return false;
        m.replyTo = replies;
        try {
            core.send(m);
            return true;
        } catch (RemoteException e) {
            return false;
        }
    }

    private final ServiceConnection connection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            core = new Messenger(service);
            post(Message.obtain(null, Protocol.MSG_SET_TV, tvType, 0));
            post(Message.obtain(null, Protocol.MSG_REGISTER));
            post(Message.obtain(null, Protocol.MSG_ADVERTISE, onScreen ? 1 : 0, 0));
            if (pairScreen) post(Message.obtain(null, Protocol.MSG_PAIR_SCREEN, 1, 0));
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            core = null;
            state = Protocol.STATE_OFF;
            flags = 0;
            startRequested = false;
            listener.status(state, flags, new Bundle());
        }
    };

    // ---- for the pairing screens ----

    static boolean hasPermissions(Context c) {
        return LinkService.hasPermissions(c);
    }

    /**
     * Asks for the Bluetooth permission (with notifications). After two refusals Android no longer shows the
     * question, so then the app's system settings open, where Bluetooth ("Nearby devices") can be allowed.
     */
    static void askBluetooth(Activity a, int requestCode) {
        if (hasPermissions(a)) return;
        SharedPreferences p = linkPrefs(a);
        if (p.getBoolean(KEY_ASKED, false)
                && !a.shouldShowRequestPermissionRationale(Manifest.permission.BLUETOOTH_CONNECT)) {
            try {
                a.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + a.getPackageName())));
                return;
            } catch (RuntimeException ignored) {
            }
        }
        p.edit().putBoolean(KEY_ASKED, true).apply();
        a.requestPermissions(PERMISSIONS, requestCode);
    }

    static boolean bluetoothOn(Context c) {
        BluetoothManager m = c.getSystemService(BluetoothManager.class);
        BluetoothAdapter a = m != null ? m.getAdapter() : null;
        try {
            return a != null && a.isEnabled();
        } catch (SecurityException e) {
            return false;
        }
    }

    /** Why the link is off (no permission, Bluetooth off), or null. */
    static String offReason(Context c) {
        if (!hasPermissions(c)) return "Bluetooth is not allowed";
        if (!bluetoothOn(c)) return "Bluetooth is off";
        return null;
    }

    static SharedPreferences linkPrefs(Context c) {
        return c.getSharedPreferences(LinkService.PREFS, Context.MODE_PRIVATE);
    }

    /** True when this install paired its TV with the old two-app setup: the TV must pair once more. */
    static boolean movedFromCore(Context c) {
        return linkPrefs(c).getBoolean(KEY_MOVED, false);
    }

    /** Once, at the first start of 1.3, before the setup can run: an older install or the old app = an upgrade. */
    private static void noteInstall(Context c) {
        SharedPreferences link = linkPrefs(c);
        if (link.contains(KEY_MOVED)) return;
        SharedPreferences remote = c.getSharedPreferences(Tuning.PREFS, Context.MODE_PRIVATE);
        boolean moved = remote.getBoolean(Tuning.SETUP_DONE, false) || remote.getBoolean("tutorialSeen", false)
                || oldCoreInstalled(c);
        link.edit().putBoolean(KEY_MOVED, moved).apply();
    }

    static boolean oldCoreInstalled(Context c) {
        try {
            c.getPackageManager().getPackageInfo(OLD_CORE_PACKAGE, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    /** The system's uninstall dialog for the old app; its app info page if that fails. */
    static void uninstallOldCore(Activity a) {
        Uri pkg = Uri.parse("package:" + OLD_CORE_PACKAGE);
        try {
            a.startActivity(new Intent(Intent.ACTION_DELETE, pkg));
        } catch (RuntimeException e) {
            try {
                a.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg));
            } catch (RuntimeException ignored) {
            }
        }
    }

    /** The one-time card about the old app is due now (it is then marked as shown). */
    static boolean oldCoreNoticeDue(Context c) {
        return once(c, KEY_OLD_CORE_SHOWN);
    }

    /** The one-time "pair the TV" notice of the remote is due now (it is then marked as shown). */
    static boolean pairNoticeDue(Context c) {
        return once(c, KEY_PAIR_SHOWN);
    }

    private static boolean once(Context c, String key) {
        SharedPreferences p = linkPrefs(c);
        if (p.getBoolean(key, false)) return false;
        p.edit().putBoolean(key, true).apply();
        return true;
    }
}
