package in.weenja.bttvremote.ble;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.Log;

import in.weenja.bttvremote.RemoteActivity;
import in.weenja.bttvremote.common.Protocol;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * The Bluetooth link: owns the one GATT server of the app (a Bluetooth LE keyboard for the TV). The server must
 * live as long as the process: a second server gets new attribute handles, and the LG TV does not discover them
 * again. So an app update (a new process) can need a new pairing on an LG TV.
 *
 * Advertising (so the TV can connect) runs only while the remote or a pairing screen is open, or for a while
 * after a key from a shortcut, and stops when the TV connects. The connected link stays.
 *
 * The TV that subscribes to the keys is remembered (address, name): it gets the keys, also after a reconnect.
 * The screens talk to it through CoreClient (Messenger, same process); the service is not exported.
 */
public class LinkService extends Service {

    /** The link's own preferences: Settings → Reset does not touch them, and the boot start has them. */
    public static final String PREFS = "link";
    /** Address of the remembered (paired) TV: it gets the keys when more than one device is connected. */
    public static final String KEY_TV_ADDRESS = "tvAddress";
    /** Name of the remembered TV, for "Paired: <name>". */
    public static final String KEY_TV_NAME = "tvName";
    /** Test feature: the phone volume keys go to the TV while the screen is off. */
    public static final String KEY_SCREEN_OFF_VOLUME = "screenOffVolume";
    /** HID handle when the remembered TV last subscribed. Another handle now = the pairing is stale. */
    static final String KEY_PAIRED_HANDLE = "pairedHandle";
    /** Address of a TV the person forgot: ignored until it pairs anew (a new bond) or is chosen by hand. */
    static final String KEY_FORGOTTEN = "forgotten";
    static final String KEY_TV = "tvType";
    /** Start intent extras: advertise for one window, as after a key; then send this action or text (shortcuts). */
    static final String EXTRA_WAKE = "wake";
    static final String EXTRA_ACTION = "action";
    static final String EXTRA_TEXT = "text";

    private static final String CHANNEL = "link";
    private static final int NOTIFICATION = 1;
    private static final long SCREEN_OFF_VOLUME_WINDOW_MS = 10 * 60 * 1000;

    /** Lives with the process, not with the service object. Never create a second one. */
    private static BleHid ble;
    private static LinkService instance;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Messenger> clients = new ArrayList<>();
    private final ArrayDeque<String> log = new ArrayDeque<>();
    private final SimpleDateFormat time = new SimpleDateFormat("HH:mm:ss", Locale.US);

    private SharedPreferences prefs;
    private KeyQueue queue;
    private VolumeSession volume;
    private boolean foreground;
    private int hidHandle = -1;
    private long lastActionAt;

    /** A pairing screen is open: advertise without a time limit, and a new TV may replace the remembered one. */
    private boolean pairScreen;
    private boolean remoteOnScreen;
    /** Ends of the advertising windows (elapsedRealtime): the remote on screen, a key from another path. */
    private long remoteUntil, keyUntil;
    private boolean hadHost;
    /** A device bonds with the phone right now. */
    private boolean bonding;

    static LinkService instance() {
        return instance;
    }

    public static boolean hasPermissions(Context c) {
        return c.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
                && c.checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE) == PackageManager.PERMISSION_GRANTED;
    }

    /**
     * The TV takes its keys over Bluetooth, so the link should run. False for an Android TV set over Wi-Fi and for an
     * LG TV over Wi-Fi. Reads the remote's own prefs ("remote": Tuning.TV_WIFI, TV_LINK, TV_TYPE; keep in step).
     */
    public static boolean wanted(Context c) {
        SharedPreferences p = c.getSharedPreferences("remote", MODE_PRIVATE);
        if (p.getInt("tvWifi", 0) == 1) return false;
        return !(p.getInt("tvLink", 0) == 1 && p.getInt("tvType", Protocol.TV_LG) == Protocol.TV_LG);
    }

    /** Name of the remembered TV, or null when no TV is paired with this app. */
    public static String pairedName(Context c) {
        SharedPreferences p = c.getSharedPreferences(PREFS, MODE_PRIVATE);
        if (!p.contains(KEY_TV_ADDRESS)) return null;
        return p.getString(KEY_TV_NAME, p.getString(KEY_TV_ADDRESS, null));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        queue = new KeyQueue(main, (id, data) -> {
            try {
                return ble != null ? ble.send(id, data) : BleHid.NO_HOST;
            } catch (SecurityException e) {
                return BleHid.NO_HOST;
            }
        });
        volume = new VolumeSession(this, (action, result) -> {
            wakeLink();
            action(action, result);
        });
        IntentFilter filter = new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        registerReceiver(systemReceiver, filter);
        startBle();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        goForeground();
        if (intent != null) {
            if (intent.getBooleanExtra(EXTRA_WAKE, false)) wakeLink();
            int action = intent.getIntExtra(EXTRA_ACTION, 0);
            if (action != 0) action(action, null);
            String text = intent.getStringExtra(EXTRA_TEXT);
            if (text != null && !text.isEmpty()) type(text, null);
        }
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return messenger.getBinder();
    }

    @Override
    public void onDestroy() {
        // The server stays open on purpose (see the class comment). Only the service object goes away.
        main.removeCallbacks(advertiseCheck);
        main.removeCallbacks(pushLater);
        if (ble != null) ble.setAdvertising(false);   // nothing would stop it later
        unregisterReceiver(systemReceiver);
        volume.release();
        instance = null;
        super.onDestroy();
    }

    // ---- actions ----

    /** Sends one logical action. result may be null. */
    void action(int action, KeyQueue.Result result) {
        Profile.Key key = Profile.forAction(action, prefs.getInt(KEY_TV, Protocol.TV_LG));
        if (key == null) {
            if (result != null) result.done(false);
            return;
        }
        lastActionAt = SystemClock.elapsedRealtime();
        queue.key(key, result);
    }

    void type(String text, KeyQueue.Result result) {
        boolean all = true;
        for (int i = 0; i < text.length(); i++) {
            Profile.Key key = Profile.forChar(text.charAt(i));
            if (key == null) {
                all = false;
                continue;
            }
            boolean last = i == text.length() - 1;
            queue.key(key, last && result != null ? ok -> result.done(ok) : null);
        }
        if (!all) log("Some characters have no key and were skipped");
    }

    // ---- advertising ----

    /** A key from another path (deep link, volume keys) while no TV is connected: advertise for a while. */
    void wakeLink() {
        wake(false);
    }

    /** A key from the remote extends its window; without the remote on screen it opens a key window. */
    private void wake(boolean fromRemote) {
        if (ble == null || ble.host() != null) return;
        long end = SystemClock.elapsedRealtime() + Protocol.ADVERTISE_MS;
        if (fromRemote && remoteOnScreen) remoteUntil = end;
        else keyUntil = end;
        updateAdvertising();
    }

    private void updateAdvertising() {
        main.removeCallbacks(advertiseCheck);
        long now = SystemClock.elapsedRealtime();
        long until = Math.max(remoteUntil, keyUntil);
        boolean want = ble != null && ble.isStarted() && ble.host() == null && (pairScreen || until > now);
        if (want && until > now) main.postDelayed(advertiseCheck, until - now);
        if (ble != null) ble.setAdvertising(want);
        queue.setHold(want);
    }

    private final Runnable advertiseCheck = () -> {
        if (ble != null && ble.host() == null && !pairScreen) {
            log("No TV link in " + Protocol.ADVERTISE_MS / 1000 + " s: idle");
        }
        updateAdvertising();
    };

    // ---- the remembered TV ----

    /** Keys go to this connected device, and it becomes the remembered TV. */
    void selectHost(BluetoothDevice device) {
        boolean same = device.getAddress().equals(prefs.getString(KEY_TV_ADDRESS, null));
        SharedPreferences.Editor e = prefs.edit()
                .putString(KEY_TV_ADDRESS, device.getAddress())
                .putString(KEY_TV_NAME, name(device))
                .remove(KEY_FORGOTTEN);
        if (!same) e.remove(KEY_PAIRED_HANDLE);   // unknown until it subscribes
        e.apply();
        log("Keys go to " + name(device));
        if (ble != null) {
            ble.setIgnored(null);
            ble.select(device);
        }
        pushStatus();
    }

    /**
     * Forget the remembered TV. It stays ignored until it pairs anew, so a still-bonded TV that reconnects is not
     * remembered again at once. To remove it for good, the person also unpairs it in the phone's Bluetooth settings.
     */
    void forget() {
        String old = prefs.getString(KEY_TV_ADDRESS, null);
        prefs.edit().remove(KEY_TV_ADDRESS).remove(KEY_TV_NAME).remove(KEY_PAIRED_HANDLE)
                .putString(KEY_FORGOTTEN, old).apply();
        log("Forgot the TV");
        if (ble != null) {
            ble.setPreferred(null);
            ble.setIgnored(old);
            try {
                ble.disconnectHost();
            } catch (SecurityException ignored) {
            }
        }
        updateAdvertising();
        pushStatus();
    }

    /**
     * A device subscribed to the keys: it found the services with the current handles, so it is paired and works.
     * The first one is remembered as the TV; on a pairing screen a new one replaces it.
     */
    private void subscribed(BluetoothDevice device) {
        String remembered = prefs.getString(KEY_TV_ADDRESS, null);
        String address = device.getAddress();
        if (address.equals(prefs.getString(KEY_FORGOTTEN, null))) {
            log(name(device) + " was forgotten: pair it again (or choose it under Keys go to)");
        } else if (remembered == null || (pairScreen && !remembered.equals(address))) {
            prefs.edit().putString(KEY_TV_ADDRESS, address).putString(KEY_TV_NAME, name(device))
                    .putInt(KEY_PAIRED_HANDLE, hidHandle).apply();
            log("Paired: " + name(device));
            if (ble != null) {
                ble.setPreferred(address);
                if (!device.equals(ble.host())) ble.select(device);
            }
        } else if (remembered.equals(address)) {
            prefs.edit().putInt(KEY_PAIRED_HANDLE, hidHandle).putString(KEY_TV_NAME, name(device)).apply();
        }
        pushStatus();
    }

    // ---- state ----

    private void startBle() {
        BluetoothAdapter adapter = getSystemService(BluetoothManager.class).getAdapter();
        if (!hasPermissions(this)) {
            log("No Bluetooth permission: allow it in Settings → TV → Bluetooth link");
            return;
        }
        if (adapter == null || !adapter.isEnabled()) {
            log("Bluetooth is off");
            return;
        }
        try {
            if (ble == null) {
                ble = new BleHid(getApplicationContext(), Profile.DESCRIPTOR, bleListener);
            }
            ble.setPreferred(prefs.getString(KEY_TV_ADDRESS, null));
            ble.setIgnored(prefs.getString(KEY_FORGOTTEN, null));
            ble.start();   // a no-op if the server is open
        } catch (SecurityException e) {
            log("BLE: " + e.getMessage());
        }
        updateAdvertising();
        pushStatus();
    }

    /** The listener outlives this service object, so it reaches the service through instance. */
    private static final BleHid.Listener bleListener = new BleHid.Listener() {
        @Override
        public void log(String line) {
            LinkService s = instance;
            if (s != null) s.main.post(() -> s.log(line));
        }

        @Override
        public void hostChanged(BluetoothDevice host) {
            LinkService s = instance;
            if (s == null) return;
            s.main.post(() -> {
                s.log(host != null ? "Host: " + s.name(host) : "Host disconnected");
                if (host == null) {
                    s.queue.clear();
                    // The TV went away while the remote is on screen: advertise again, one more window
                    if (s.remoteOnScreen) s.remoteUntil = SystemClock.elapsedRealtime() + Protocol.ADVERTISE_MS;
                } else {
                    s.remoteUntil = 0;
                    s.keyUntil = 0;
                    if (!s.hadHost) s.queue.hostConnected();   // keys that waited for the TV go now
                }
                s.hadHost = host != null;
                s.updateAdvertising();   // stops it when the TV is connected
                s.pushStatus();
            });
        }

        @Override
        public void notificationSent() {
            LinkService s = instance;
            if (s != null) s.queue.notificationSent();
        }

        @Override
        public void hidHandle(int handle) {
            LinkService s = instance;
            if (s == null) return;
            s.main.post(() -> {
                s.hidHandle = handle;
                int paired = s.prefs.getInt(KEY_PAIRED_HANDLE, -1);
                s.log("HID handle " + handle + (paired < 0 ? " (no pairing yet)"
                        : paired == handle ? " (same as at pairing)" : " (pairing had " + paired + ": STALE)"));
                s.pushStatus();
            });
        }

        @Override
        public void subscribed(BluetoothDevice device) {
            LinkService s = instance;
            if (s != null) s.main.post(() -> s.subscribed(device));
        }

        @Override
        public void advertising(boolean on) {
            LinkService s = instance;
            if (s != null) s.main.post(s::pushStatus);
        }

        @Override
        public void bondState(BluetoothDevice device, int state) {
            LinkService s = instance;
            if (s == null) return;
            s.main.post(() -> {
                s.bonding = state == BluetoothDevice.BOND_BONDING;
                // A forgotten TV that pairs anew is welcome again
                if (state == BluetoothDevice.BOND_BONDED
                        && device.getAddress().equals(s.prefs.getString(KEY_FORGOTTEN, null))) {
                    s.prefs.edit().remove(KEY_FORGOTTEN).apply();
                    if (ble != null) ble.setIgnored(null);
                }
                s.pushStatus();
            });
        }
    };

    private boolean isStale() {
        int paired = prefs.getInt(KEY_PAIRED_HANDLE, -1);
        return paired >= 0 && hidHandle >= 0 && paired != hidHandle;
    }

    int state() {
        if (ble == null || !ble.isStarted()) return Protocol.STATE_OFF;
        return ble.host() != null ? Protocol.STATE_CONNECTED : Protocol.STATE_WAITING;
    }

    String statusLine() {
        int s = state();
        String tv = prefs.getString(KEY_TV_NAME, null);
        String line = s == Protocol.STATE_CONNECTED ? "Connected: " + hostName()
                : s == Protocol.STATE_WAITING ? (isAdvertising() ? "Waiting for " + (tv != null ? tv : "the TV")
                        : "Idle: the link starts with the remote")
                : hasPermissions(this) ? "Bluetooth is off" : "Bluetooth is not allowed";
        return line + (isStale() ? " (pairing is stale: pair again)" : "");
    }

    /** The phone advertises: the TV can connect now. */
    boolean isAdvertising() {
        return ble != null && ble.isAdvertising();
    }

    /** The TV that gets the keys, or null. */
    String hostName() {
        return ble != null && ble.host() != null ? name(ble.host()) : null;
    }

    String logText() {
        return String.join("\n", log);
    }

    void pushStatus() {
        main.removeCallbacks(pushLater);
        int flags = (foreground ? Protocol.FLAG_FOREGROUND : 0) | (isStale() ? Protocol.FLAG_STALE : 0)
                | (isAdvertising() ? Protocol.FLAG_ADVERTISING : 0) | (bonding ? Protocol.FLAG_BONDING : 0);
        BluetoothDevice host = ble != null ? ble.host() : null;
        for (int i = clients.size() - 1; i >= 0; i--) {
            Message m = Message.obtain(null, Protocol.MSG_STATUS, state(), flags);
            Bundle data = new Bundle();
            if (host != null) {
                data.putString("host", name(host));
                data.putString("address", host.getAddress());
            }
            data.putString("log", logText());
            m.setData(data);
            try {
                clients.get(i).send(m);
            } catch (RemoteException e) {
                clients.remove(i);
            }
        }
        if (foreground) getSystemService(NotificationManager.class).notify(NOTIFICATION, notification());
    }

    /** New log lines reach the open screens a moment later, a few lines at once. */
    private final Runnable pushLater = this::pushStatus;

    void log(String line) {
        Log.i("TvLink", line);
        if (log.size() == 40) log.removeFirst();
        log.addLast(time.format(new Date()) + " " + line);
        if (!clients.isEmpty()) {
            main.removeCallbacks(pushLater);
            main.postDelayed(pushLater, 300);
        }
    }

    String name(BluetoothDevice device) {
        try {
            String n = device.getName();
            return n != null ? n : device.getAddress();
        } catch (SecurityException e) {
            return device.getAddress();
        }
    }

    private BluetoothDevice connectedDevice(String address) {
        if (ble == null || address == null) return null;
        try {
            for (BluetoothDevice d : ble.connected()) if (d.getAddress().equals(address)) return d;
        } catch (SecurityException ignored) {
        }
        return null;
    }

    // ---- foreground ----

    private void goForeground() {
        if (foreground) return;
        if (!hasPermissions(this)) {
            // Callers check the permissions first: a connectedDevice service may not run in the foreground without them.
            log("Cannot run in the foreground without Bluetooth permission");
            stopSelf();
            return;
        }
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "TV link", NotificationManager.IMPORTANCE_LOW));
        try {
            startForeground(NOTIFICATION, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            foreground = true;
        } catch (RuntimeException e) {
            log("Foreground start failed: " + e.getMessage());
        }
        startBle();
        pushStatus();
    }

    private Notification notification() {
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, RemoteActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentTitle("TV link")
                .setContentText(statusLine())
                .setContentIntent(open)
                .setOngoing(true)
                .build();
    }

    // ---- system events ----

    private final BroadcastReceiver systemReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String a = intent.getAction();
            if (BluetoothAdapter.ACTION_STATE_CHANGED.equals(a)) {
                int state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR);
                if (state == BluetoothAdapter.STATE_ON) {
                    log("Bluetooth on: new GATT server (new handles; the TV may need a new pairing)");
                    startBle();
                } else if (state == BluetoothAdapter.STATE_TURNING_OFF || state == BluetoothAdapter.STATE_OFF) {
                    if (ble != null) {
                        ble.stop();
                        ble = null;
                        hidHandle = -1;
                    }
                    queue.clear();
                    hadHost = false;
                    bonding = false;
                    updateAdvertising();
                    pushStatus();
                }
            } else if (Intent.ACTION_SCREEN_OFF.equals(a)) {
                boolean recent = SystemClock.elapsedRealtime() - lastActionAt < SCREEN_OFF_VOLUME_WINDOW_MS;
                if (recent && lastActionAt > 0 && prefs.getBoolean(KEY_SCREEN_OFF_VOLUME, false)) {
                    volume.setActive(true);
                    log("Screen off: volume keys go to the TV");
                }
            } else if (Intent.ACTION_SCREEN_ON.equals(a)) {
                volume.setActive(false);
            }
        }
    };

    // ---- messages from the screens ----

    private final Messenger messenger = new Messenger(new Handler(Looper.getMainLooper()) {
        @Override
        public void handleMessage(Message msg) {
            Messenger reply = msg.replyTo;
            int token = msg.arg2;
            switch (msg.what) {
                case Protocol.MSG_REGISTER:
                    if (reply != null && !clients.contains(reply)) clients.add(reply);
                    pushStatus();
                    break;
                case Protocol.MSG_UNREGISTER:
                    clients.remove(reply);
                    break;
                case Protocol.MSG_ADVERTISE:
                    remoteOnScreen = msg.arg1 == 1;
                    remoteUntil = remoteOnScreen ? SystemClock.elapsedRealtime() + Protocol.ADVERTISE_MS : 0;
                    updateAdvertising();
                    break;
                case Protocol.MSG_PAIR_SCREEN:
                    pairScreen = msg.arg1 == 1;
                    updateAdvertising();
                    pushStatus();
                    break;
                case Protocol.MSG_FORGET:
                    forget();
                    break;
                case Protocol.MSG_SELECT_HOST:
                    BluetoothDevice device = connectedDevice(msg.getData().getString("address"));
                    if (device != null) selectHost(device);
                    break;
                case Protocol.MSG_ACTION:
                    wake(true);
                    action(msg.arg1, token == 0 || reply == null ? null : ok -> result(reply, token, ok));
                    break;
                case Protocol.MSG_TEXT:
                    String text = msg.getData().getString("text", "");
                    log("Text: " + text.length() + " characters");
                    wake(true);
                    type(text, token == 0 || reply == null ? null : ok -> result(reply, token, ok));
                    break;
                case Protocol.MSG_SET_TV:
                    prefs.edit().putInt(KEY_TV, msg.arg1).apply();
                    break;
                case Protocol.MSG_KEY:
                    byte[] press = msg.getData().getByteArray("press");
                    if (press == null || (msg.arg1 != Profile.ID_KEYBOARD && msg.arg1 != Profile.ID_CONSUMER)) {
                        if (token != 0 && reply != null) result(reply, token, false);
                        break;
                    }
                    lastActionAt = SystemClock.elapsedRealtime();
                    wake(true);
                    queue.key(new Profile.Key(msg.arg1, press),
                            token == 0 || reply == null ? null : ok -> result(reply, token, ok));
                    break;
                default:
                    super.handleMessage(msg);
            }
        }
    });

    private static void result(Messenger reply, int token, boolean ok) {
        try {
            reply.send(Message.obtain(null, Protocol.MSG_RESULT, token, ok ? 1 : 0));
        } catch (RemoteException ignored) {
        }
    }
}
