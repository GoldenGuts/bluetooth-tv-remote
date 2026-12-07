package in.weenja.bttvremote;

import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.PowerManager;
import android.os.Vibrator;
import android.provider.Settings;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import in.weenja.bttvremote.Haptics.Pattern;
import in.weenja.bttvremote.ble.LinkService;
import in.weenja.bttvremote.common.Cards;
import in.weenja.bttvremote.common.Protocol;

import java.util.ArrayList;
import java.util.List;

/**
 * The Bluetooth link to the TV (Settings → TV, ••• → Bluetooth link, the setup). Allow Bluetooth, pair the TV with
 * the steps for its type and a live state, the remembered TV with Pair again and Forget, a guide when the pairing is
 * stale, the link state and the connection log. While it is open the phone advertises without a time limit, so the
 * TV can find it.
 */
public class BluetoothActivity extends Activity {

    /** Intent extra: open with the pair-again steps. */
    static final String PAIR_AGAIN = "pairAgain";
    private static final int PERMISSION_REQUEST = 1;

    private SharedPreferences prefs;
    private CoreClient core;
    private Haptics haptics;
    private boolean pairAgain;
    /** What the page shows; it is built again only when this changes. */
    private String shape;
    /** null until the first status. */
    private Boolean wasConnected;

    private ScrollView scroll;
    private TextView status, pairValue, pairDetail, linkValue, hostValue, batteryValue, log;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setShowWhenLocked(true);
        prefs = getSharedPreferences(Tuning.PREFS, MODE_PRIVATE);
        haptics = new Haptics(getSystemService(Vibrator.class));
        haptics.strength = Tuning.app(prefs, Tuning.HAPTICS_ON) == 0 ? 0f : Tuning.app(prefs, Tuning.HAPTIC_STRENGTH) / 100f;
        core = new CoreClient(this, (s, f, d) -> refresh());
        pairAgain = state != null ? state.getBoolean(PAIR_AGAIN) : getIntent().getBooleanExtra(PAIR_AGAIN, false);
        refresh();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putBoolean(PAIR_AGAIN, pairAgain);
    }

    @Override
    protected void onResume() {
        super.onResume();
        core.setTv(prefs.getInt(Tuning.TV_TYPE, Protocol.TV_LG));
        core.pairScreen(true);   // the TV can find the phone while this screen is open
        core.bind();
        core.startCore();
        refresh();
    }

    @Override
    protected void onPause() {
        core.pairScreen(false);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        core.unbind();
        super.onDestroy();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        core.startCore();
        refresh();
    }

    // ---- steps per TV ----

    /** The phone's name as the TV lists it (the adverts carry it). */
    static String phoneName(Context c) {
        String phone = Settings.Global.getString(c.getContentResolver(), Settings.Global.DEVICE_NAME);
        return phone == null || phone.isEmpty() ? android.os.Build.MODEL : phone;
    }

    /** Where the TV pairs with a Bluetooth keyboard. lg: LG webOS; else Android TV, Google TV and others. */
    static String pairSteps(Context c, boolean lg) {
        String choose = " Choose \"" + phoneName(c) + "\" and accept the number on the TV and on the phone.";
        if (lg) {
            return "On the TV: Settings → All Settings → General → External Devices → Connect Bluetooth Controller "
                    + "(2026 TVs: System → Devices)." + choose;
        }
        return "On the TV: Settings → Remotes & Accessories → Add accessory (Android TV, Google TV). Other TVs: "
                + "their Bluetooth settings (often Bluetooth devices or Input devices)." + choose;
    }

    private static String removeStep(boolean lg) {
        if (lg) {
            return "open the same list (Settings → All Settings → General → External Devices → Connect Bluetooth "
                    + "Controller), choose this phone and remove or disconnect it.";
        }
        return "Settings → Remotes & Accessories (or the Bluetooth settings), choose this phone and unpair it.";
    }

    private boolean lg() {
        return prefs.getInt(Tuning.TV_TYPE, Protocol.TV_LG) == Protocol.TV_LG;
    }

    // ---- state ----

    private boolean stale() {
        return (core.flags & Protocol.FLAG_STALE) != 0;
    }

    private void refresh() {
        boolean perms = CoreClient.hasPermissions(this);
        boolean on = CoreClient.bluetoothOn(this);
        boolean oldCore = CoreClient.oldCoreInstalled(this);
        String paired = core.pairedName();
        boolean stale = stale();

        boolean connected = core.state == Protocol.STATE_CONNECTED && !stale;
        if (wasConnected != null && connected && !wasConnected) {
            haptics.play(Pattern.READY);
            pairAgain = false;   // done: the steps can go
        }
        if (core.state != Protocol.STATE_OFF || core.data.containsKey("log")) wasConnected = connected;

        String now = perms + "|" + on + "|" + oldCore + "|" + paired + "|" + stale + "|" + pairAgain + "|" + lg();
        if (!now.equals(shape)) {
            shape = now;
            build(perms, on, oldCore, paired, stale);
        }
        update(paired);
    }

    private void update(String paired) {
        int state = core.state;
        boolean stale = stale();
        boolean connected = state == Protocol.STATE_CONNECTED && !stale;
        boolean advertising = (core.flags & Protocol.FLAG_ADVERTISING) != 0;
        boolean bonding = (core.flags & Protocol.FLAG_BONDING) != 0;
        String host = core.data.getString("host");
        String off = CoreClient.offReason(this);

        status.setText(off != null ? off
                : stale ? "The pairing is stale: pair again (steps below)"
                : connected ? "Connected to " + host + " ✓"
                : bonding ? "Pairing… accept the number on the TV and on the phone"
                : advertising ? "Waiting for the TV · the phone is visible while this screen is open"
                : core.data.containsKey("log") ? "Not visible to the TV yet · see the connection log" : "Starting…");
        status.setTextColor(connected ? Cards.ACCENT : stale || off != null ? Cards.DANGER : Cards.SUBTEXT);

        if (paired != null) {
            pairValue.setText(connected ? "✓" : "");
            pairDetail.setText(off != null ? off
                    : stale ? "Pairing is stale: the TV does not find the keys. Pair again"
                    : connected ? "Connected"
                    : bonding ? "Pairing…"
                    : advertising ? "Not connected · waiting for the TV. Is it on?"
                    : "Not connected · the remote looks for it when it opens");
        } else {
            pairValue.setText(off != null ? "" : connected ? "✓ " + host : bonding ? "Pairing…"
                    : advertising ? "Waiting…" : "");
        }

        linkValue.setText(off != null ? "Off" : connected ? "Connected" : stale ? "Stale"
                : advertising ? "Visible to the TV" : state == Protocol.STATE_WAITING ? "Idle" : "Off");
        hostValue.setText(host != null ? host : "None");
        boolean unrestricted = getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName());
        batteryValue.setText(unrestricted ? "Allowed ✓" : "Restricted");
        batteryValue.setTextColor(unrestricted ? Cards.ACCENT : Cards.DANGER);
        String text = core.data.getString("log", "");
        log.setText(text.isEmpty() ? "No events yet" : text);
    }

    // ---- ui ----

    private void build(boolean perms, boolean on, boolean oldCore, String paired, boolean stale) {
        int y = scroll != null ? scroll.getScrollY() : 0;
        boolean lg = lg();
        boolean moved = CoreClient.movedFromCore(this);
        Cards ui = new Cards(this);
        status = ui.title("Bluetooth link", "");
        status.setTextSize(15);

        if (oldCore) {
            ui.group(null);
            TextView v = ui.row(CoreClient.OLD_CORE_TITLE, CoreClient.OLD_CORE_TEXT);
            v.setText("Uninstall");
            v.setTextColor(Cards.DANGER);
            row(v).setOnClickListener(x -> CoreClient.uninstallOldCore(this));
        }

        if (!perms) {
            ui.group(null);
            TextView v = ui.row("Allow Bluetooth", "The phone acts as the TV's Bluetooth keyboard. Android asks once.");
            v.setText("Allow");
            row(v).setOnClickListener(x -> CoreClient.askBluetooth(this, PERMISSION_REQUEST));
        } else if (!on) {
            ui.group(null);
            TextView v = ui.row("Turn on Bluetooth", "The TV link needs it");
            v.setText("Open");
            row(v).setOnClickListener(x -> openBluetoothSettings());
        }

        if (paired != null) {
            ui.group("TV");
            pairValue = ui.row("Paired: " + paired, " ");
            pairDetail = detail(pairValue);
            ui.link("Pair again", "If the keys stop working, or for another TV", () -> {
                pairAgain = true;
                refresh();
                scrollToGuide();
            });
            LinearLayout forget = ui.rowBox();
            LinearLayout texts = ui.texts("Forget this TV", "Keys stop going to it");
            ((TextView) texts.getChildAt(0)).setTextColor(Cards.DANGER);
            forget.addView(texts);
            forget.setOnClickListener(x -> confirmForget(paired));
        } else {
            ui.group("Pair the TV");
            if (moved) {
                note(ui, "Since version 1.3 the Bluetooth link is part of this app, so the TV must pair once more. "
                        + "If the TV still lists this phone, remove it there first: the steps are below.");
            }
            pairValue = ui.row("Pair the TV with this phone", pairSteps(this, lg)
                    + " Keep this screen open: the TV finds the phone only now.");
            pairDetail = null;
            if (!perms) row(pairValue).setOnClickListener(x -> CoreClient.askBluetooth(this, PERMISSION_REQUEST));
            ui.link("Paired before, or not in the TV's list?", "Remove the old pairing, then pair again", () -> {
                pairAgain = true;
                refresh();
                scrollToGuide();
            });
        }

        guideIndex = -1;
        // After the update to 1.3 the TV may still list the phone from the old pairing: show the steps at once
        if (pairAgain || stale || (paired == null && moved)) {
            guideIndex = ui.page.getChildCount();
            ui.group(stale ? "The pairing is stale: pair again" : "Pair again");
            String text = (stale ? "The TV remembers where the keys were, and they moved (the app was updated or "
                    + "restarted). The TV must pair again.\n\n" : "")
                    + "1. On the TV: " + removeStep(lg) + "\n\n"
                    + "2. On the phone: Bluetooth settings (below), tap the TV and choose Unpair or Forget.\n\n"
                    + "3. " + pairSteps(this, lg) + "\n\n"
                    + "Keep this screen open until it shows Connected ✓.";
            note(ui, text);
            ui.link("Phone Bluetooth settings", "Step 2: forget the TV on the phone", this::openBluetoothSettings);
        }

        ui.group("Link");
        linkValue = ui.row("State", "The TV can connect while the remote or this screen is open");
        hostValue = ui.row("Keys go to", "Choose, if the keys go nowhere");
        row(hostValue).setOnClickListener(x -> chooseHost());
        batteryValue = ui.row("Background use", "Allowed keeps the link alive");
        row(batteryValue).setOnClickListener(x -> allowBackground());
        SharedPreferences link = CoreClient.linkPrefs(this);
        Switch volume = ui.switchRow("Volume keys with the screen off", "Test feature: may not work on every phone");
        volume.setChecked(link.getBoolean(LinkService.KEY_SCREEN_OFF_VOLUME, false));
        volume.setOnCheckedChangeListener((b, v) -> link.edit().putBoolean(LinkService.KEY_SCREEN_OFF_VOLUME, v).apply());

        ui.group("Test keys");
        ui.pills(new String[]{"◀", "▲", "▼", "▶"}, new Runnable[]{
                () -> test(Protocol.LEFT), () -> test(Protocol.UP), () -> test(Protocol.DOWN), () -> test(Protocol.RIGHT)});
        ui.pills(new String[]{"OK", "Back", "Home"}, new Runnable[]{
                () -> test(Protocol.OK), () -> test(Protocol.BACK), () -> test(Protocol.HOME)});

        ui.group("Connection log");
        LinearLayout box = ui.rowBox();
        box.setBackground(null);
        log = ui.label("", 11, Cards.SUBTEXT);
        log.setTypeface(Typeface.MONOSPACE);
        log.setTextIsSelectable(true);
        box.addView(log);

        scroll = ui.scroll();
        setContentView(scroll);
        getWindow().setStatusBarColor(Cards.BACKGROUND);
        getWindow().setNavigationBarColor(Cards.BACKGROUND);
        if (y > 0) scroll.post(() -> scroll.scrollTo(0, y));
    }

    /** Index of the guide's heading in the page, or -1. */
    private int guideIndex = -1;

    private void scrollToGuide() {
        if (guideIndex < 0) return;
        scroll.postDelayed(() -> {   // after the new page has its layout
            View heading = ((LinearLayout) scroll.getChildAt(0)).getChildAt(guideIndex);
            if (heading != null) scroll.smoothScrollTo(0, heading.getTop());
        }, 150);
    }

    private void note(Cards ui, String text) {
        LinearLayout box = ui.rowBox();
        box.setBackground(null);
        box.addView(ui.label(text, 14, Cards.TEXT));
    }

    /** The row of a value from Cards.row. */
    private static View row(TextView value) {
        return (View) value.getParent().getParent();
    }

    /** The detail line of a Cards.row (its second text). */
    private static TextView detail(TextView value) {
        LinearLayout texts = (LinearLayout) ((LinearLayout) value.getParent()).getChildAt(0);
        return (TextView) texts.getChildAt(1);
    }

    private void test(int action) {
        core.send(action, ok -> haptics.play(ok ? Pattern.CLICK : Pattern.ERROR));
    }

    private void confirmForget(String name) {
        new AlertDialog.Builder(this, Cards.DIALOG_THEME)
                .setTitle("Forget " + name + "?")
                .setMessage("Keys stop going to this TV, and the phone ignores it from now on. To remove it "
                        + "completely, also unpair it in the phone's Bluetooth settings and remove the phone on the "
                        + "TV. To use it again: pair it anew here (\"Paired before?\" has the steps).")
                .setPositiveButton("Forget", (d, w) -> {
                    pairAgain = false;
                    core.forget();
                })
                .setNeutralButton("Bluetooth settings", (d, w) -> openBluetoothSettings())
                .setNegativeButton("Cancel", null)
                .show();
    }

    /** All Bluetooth LE devices connected to the phone: the TV is one of them. */
    private void chooseHost() {
        List<BluetoothDevice> devices = new ArrayList<>();
        List<String> names = new ArrayList<>();
        try {
            devices.addAll(getSystemService(BluetoothManager.class).getConnectedDevices(BluetoothProfile.GATT_SERVER));
            for (BluetoothDevice d : devices) {
                String n = d.getName();
                names.add((n != null ? n : "Unnamed") + "\n" + d.getAddress());
            }
        } catch (SecurityException e) {
            devices.clear();
            names.clear();
        }
        new AlertDialog.Builder(this, Cards.DIALOG_THEME)
                .setTitle(names.isEmpty() ? "No Bluetooth LE device is connected" : "Send keys to")
                .setItems(names.toArray(new String[0]), (d, i) -> core.select(devices.get(i).getAddress()))
                .setNegativeButton("Close", null)
                .show();
    }

    private void openBluetoothSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS));
        } catch (RuntimeException ignored) {
        }
    }

    private void allowBackground() {
        // The list of apps; the direct request needs a permission that Google Play restricts.
        try {
            startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        } catch (RuntimeException ignored) {
        }
    }
}
