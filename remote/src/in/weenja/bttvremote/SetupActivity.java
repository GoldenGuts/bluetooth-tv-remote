package in.weenja.bttvremote;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Vibrator;
import android.view.View;
import android.widget.TextView;
import android.window.OnBackInvokedDispatcher;

import in.weenja.bttvremote.common.Cards;
import in.weenja.bttvremote.common.Protocol;
import in.weenja.bttvremote.tv.LgLink;
import in.weenja.bttvremote.tv.LgSetup;

/**
 * First start: asks which TV and which box, then shows only the steps for those devices, with a check mark
 * as each one works. Then the short tutorial. Settings and ••• can run it again.
 *
 * LG and other TVs: Bluetooth (this app is the TV's Bluetooth keyboard). Android TV or Google TV sets: Wi-Fi (their
 * Bluetooth accessory list hides a phone). Android TV and Kodi boxes: Wi-Fi. An LG TV can also use Wi-Fi (the TV's own
 * remote API, tv.LgLink): the page after the TV asks which link.
 */
public class SetupActivity extends Activity {

    static final int TV_LG = 0, TV_ANDROID = 1, TV_OTHER = 2;
    static final int BOX_NONE = 0, BOX_ANDROID = 1, BOX_KODI = 2;
    private static final int PAGE_TV = 0, PAGE_BOX = 1, PAGE_CONNECT = 2, PAGE_LINK = 3;

    private SharedPreferences prefs;
    private Haptics haptics;
    private CoreClient core;
    private BoxSetup boxSetup;
    private LgSetup lgSetup;

    private int page = PAGE_TV;
    private int tv = -1, box = -1;
    /** LG TV: Tuning.LINK_LG_WIFI or LINK_BLUETOOTH. */
    private int link = Tuning.LINK_LG_WIFI;

    // the LG Wi-Fi step of the connect page
    private TextView lgValue;
    private String lgResult;
    private boolean lgOk;

    // the connect page
    private TextView permValue, pairValue, boxValue;
    private String boxResult;
    private boolean boxOk;
    /** null until the first link status: the check mark vibrates only when the TV connects on this page. */
    private Boolean wasPaired;
    /** The Bluetooth step shows the row to uninstall the old app. */
    private boolean oldCoreRow;
    private static final int PERMISSION_REQUEST = 1;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences(Tuning.PREFS, MODE_PRIVATE);
        haptics = new Haptics(getSystemService(Vibrator.class));
        core = new CoreClient(this, (s, f, d) -> updateCore());
        boxSetup = new BoxSetup(this, prefs, haptics, this::boxDone);
        lgSetup = new LgSetup(this, this::lgDone);
        if (state != null) {
            page = state.getInt("page");
            tv = state.getInt("tv", -1);
            box = state.getInt("box", -1);
            link = state.getInt("link", Tuning.LINK_LG_WIFI);
        }
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, () -> {
            if (page == PAGE_TV) finish();
            else show(previousPage());
        });
        show(page);
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("page", page);
        out.putInt("tv", tv);
        out.putInt("box", box);
        out.putInt("link", link);
    }

    /** Back: TV ← LG link ← box ← connect (an Android TV set skips the box page). */
    private int previousPage() {
        if (page == PAGE_BOX) return tv == TV_LG ? PAGE_LINK : PAGE_TV;
        if (page == PAGE_CONNECT) return tv == TV_ANDROID ? PAGE_TV : PAGE_BOX;
        return PAGE_TV;
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (page == PAGE_CONNECT && bluetoothTv()) {
            // Back from the uninstall dialog: the old app's row goes
            if (oldCoreRow != CoreClient.oldCoreInstalled(this)) show(PAGE_CONNECT);
            core.pairScreen(true);   // the link advertises: the TV can find the phone while this page is open
            core.bind();
            core.startCore();
            updateCore();
        }
    }

    @Override
    protected void onPause() {
        core.pairScreen(false);
        super.onPause();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        core.startCore();   // with the permission, the link can start and advertise
        updateCore();
    }

    @Override
    protected void onDestroy() {
        core.unbind();
        boxSetup.cancel();
        lgSetup.cancel();
        super.onDestroy();
    }

    private boolean bluetoothTv() {
        return (tv == TV_LG && link == Tuning.LINK_BLUETOOTH) || tv == TV_OTHER;
    }

    /** An LG TV over Wi-Fi (its own remote API): no Bluetooth pairing. */
    private boolean lgWifi() {
        return tv == TV_LG && link == Tuning.LINK_LG_WIFI;
    }

    private boolean wifiDevice() {
        return tv == TV_ANDROID || box == BOX_ANDROID || box == BOX_KODI;
    }

    private void show(int p) {
        page = p;
        Cards ui = new Cards(this);
        switch (p) {
            case PAGE_TV:
                ui.title("Set up", "Which TV do you have?");
                ui.group(null);
                ui.link("LG TV", "webOS · connects over Wi-Fi or Bluetooth", () -> pickTv(TV_LG));
                ui.link("Android TV or Google TV", "Sony, TCL, Philips, Hisense… · connects over Wi-Fi",
                        () -> pickTv(TV_ANDROID));
                ui.link("Another TV", "Samsung, Fire TV, others · Bluetooth keyboard (not tested)",
                        () -> pickTv(TV_OTHER));
                ui.group(null);
                ui.link("Skip the setup", "Settings can do it later", this::finishSetup);
                break;
            case PAGE_BOX:
                ui.title("Set up", "Do you watch through a box on the TV?");
                ui.group(null);
                ui.link("No, only the TV", null, () -> pickBox(BOX_NONE));
                ui.link("Android TV or Google TV box", "Shield, Chromecast with Google TV, Ugoos…",
                        () -> pickBox(BOX_ANDROID));
                ui.link("Kodi box", "CoreELEC, LibreELEC, OSMC", () -> pickBox(BOX_KODI));
                break;
            case PAGE_LINK:
                ui.title("Set up", "How should the phone reach the LG TV?");
                ui.group(null);
                ui.link("Wi-Fi (recommended)", "No re-pairing after updates, and the phone can turn the TV on",
                        () -> pickLink(Tuning.LINK_LG_WIFI));
                ui.link("Bluetooth", "Works without Wi-Fi", () -> pickLink(Tuning.LINK_BLUETOOTH));
                break;
            default:
                buildConnect(ui);
        }
        setContentView(ui.scroll());
        getWindow().setStatusBarColor(Cards.BACKGROUND);
        getWindow().setNavigationBarColor(Cards.BACKGROUND);
        core.pairScreen(p == PAGE_CONNECT && bluetoothTv());   // advertise only on the Bluetooth step
        if (p == PAGE_CONNECT && bluetoothTv()) {
            core.bind();
            updateCore();
        }
    }

    private void pickTv(int t) {
        tv = t;
        if (t == TV_ANDROID) {
            box = BOX_NONE;   // one Wi-Fi link: the TV is the box
            show(PAGE_CONNECT);
        } else if (t == TV_LG) {
            show(PAGE_LINK);
        } else {
            show(PAGE_BOX);
        }
    }

    private void pickLink(int l) {
        link = l;
        show(PAGE_BOX);
    }

    private void pickBox(int b) {
        box = b;
        show(PAGE_CONNECT);
    }

    // ---- connect ----

    private void buildConnect(Cards ui) {
        ui.title("Connect", "Two minutes. Each step gets a check mark when it works.");
        int step = 1;
        permValue = pairValue = boxValue = null;
        lgValue = null;
        if (lgWifi()) {
            String saved = prefs.getString(Tuning.TV_HOST, "");
            if (lgResult == null && !saved.isEmpty() && LgLink.paired(LgSetup.dir(this))) {   // set up again
                String name = LgLink.savedName(LgSetup.dir(this));
                lgOk = true;
                lgResult = "Paired: " + (name.isEmpty() ? "LG TV" : name) + " (" + saved + ")";
            }
            ui.group(step++ + " · The LG TV, over Wi-Fi");
            lgValue = ui.row("Find and pair the TV", "Turn the TV on. The phone searches your Wi-Fi, then the TV "
                    + "asks to allow this phone: press OK on the TV remote.");
            ((View) lgValue.getParent().getParent()).setOnClickListener(
                    v -> lgSetup.find(prefs.getString(Tuning.TV_HOST, "")));
            lgValue.setText(lgOk ? "✓" : "Search");
            if (lgResult != null) {
                TextView result = ui.label(lgResult, 14, lgOk ? Cards.ACCENT : Cards.DANGER);
                result.setPadding(ui.dp(20), ui.dp(10), ui.dp(20), 0);
                ui.page.addView(result);
            }
            TextView note = ui.label(LgSetup.TURN_ON_NOTE, 13, Cards.SUBTEXT);
            note.setPadding(ui.dp(20), ui.dp(10), ui.dp(20), 0);
            ui.page.addView(note);
        }
        if (bluetoothTv()) {
            ui.group(step++ + " · The TV, over Bluetooth");
            oldCoreRow = CoreClient.oldCoreInstalled(this);
            if (oldCoreRow) {
                TextView old = ui.row(CoreClient.OLD_CORE_TITLE, CoreClient.OLD_CORE_TEXT);
                old.setText("Uninstall");
                old.setTextColor(Cards.DANGER);
                ((View) old.getParent().getParent()).setOnClickListener(v -> CoreClient.uninstallOldCore(this));
            }
            permValue = ui.row("Allow Bluetooth", "The phone acts as the TV's Bluetooth keyboard. Android asks once.");
            ((View) permValue.getParent().getParent()).setOnClickListener(v -> requestBluetooth());
            pairValue = ui.row("Pair the TV with this phone", BluetoothActivity.pairSteps(this, tv == TV_LG)
                    + " Keep this page open while the TV searches.");
            ((View) pairValue.getParent().getParent()).setOnClickListener(v -> {
                if (CoreClient.hasPermissions(this)) openBluetoothLink();
                else requestBluetooth();
            });
            ui.link("Paired before, or not in the TV's list?", "Steps to pair again, link state and log",
                    this::openBluetoothLink);
        }
        if (wifiDevice()) {
            String what = tv == TV_ANDROID ? "The TV" : box == BOX_KODI ? "The Kodi box" : "The box";
            ui.group(step + " · " + what + ", over Wi-Fi");
            boxValue = ui.row(tv == TV_ANDROID ? "Find the TV" : "Find the box",
                    "Turn it on. The phone searches your Wi-Fi."
                            + (box == BOX_KODI ? " No pairing for Kodi." : " Then type the code it shows."));
            ((View) boxValue.getParent().getParent()).setOnClickListener(v -> boxSetup.find());
            boxValue.setText(boxOk ? "✓" : "Search");
            if (boxResult != null) {
                TextView result = ui.label(boxResult, 14, boxOk ? Cards.ACCENT : Cards.DANGER);
                result.setPadding(ui.dp(20), ui.dp(10), ui.dp(20), 0);
                ui.page.addView(result);
            }
        }
        ui.group(null);
        ui.link("Next: learn 5 gestures", "About a minute. Nothing goes to the TV.", this::next);
    }

    /** Asked here, with the reason on the row, never before the person chose a Bluetooth TV. */
    private void requestBluetooth() {
        if (CoreClient.hasPermissions(this)) return;
        CoreClient.askBluetooth(this, PERMISSION_REQUEST);
    }

    private void openBluetoothLink() {
        startActivity(new Intent(this, BluetoothActivity.class)
                .putExtra(BluetoothActivity.PAIR_AGAIN, (core.flags & Protocol.FLAG_STALE) != 0));
    }

    /** The live state of the Bluetooth step: allowed, waiting for the TV, pairing, connected with its name. */
    private void updateCore() {
        if (page != PAGE_CONNECT || permValue == null) return;
        boolean allowed = CoreClient.hasPermissions(this);
        permValue.setText(allowed ? "✓" : "Allow");
        boolean stale = (core.flags & Protocol.FLAG_STALE) != 0;
        boolean paired = core.state == Protocol.STATE_CONNECTED && !stale;
        if (wasPaired != null && paired && !wasPaired) haptics.play(Haptics.Pattern.READY);
        if (core.state != Protocol.STATE_OFF || core.data.containsKey("log")) wasPaired = paired;
        String host = core.data.getString("host");
        String off = CoreClient.offReason(this);
        pairValue.setText(!allowed ? ""
                : paired ? "✓ " + (host != null ? host : "Connected")
                : stale ? "Pair again"
                : off != null ? off
                : (core.flags & Protocol.FLAG_BONDING) != 0 ? "Pairing…"
                : (core.flags & Protocol.FLAG_ADVERTISING) != 0 ? "Waiting…" : "Starting…");
        pairValue.setTextColor(stale || (allowed && off != null) ? Cards.DANGER : Cards.ACCENT);
    }

    private void boxDone(boolean ok, String message) {
        boxOk = ok;
        boxResult = ok ? message : message + " · tap Find to try again";
        if (page == PAGE_CONNECT) show(PAGE_CONNECT);
    }

    /** The LG TV accepted this phone (the pairing is saved in files/lg): remember its address. */
    private void lgDone(boolean ok, String host, String message) {
        lgOk = ok;
        lgResult = ok ? message : message + " · tap Search to try again";
        if (ok) prefs.edit().putString(Tuning.TV_HOST, host).putInt(Tuning.TV_LINK, Tuning.LINK_LG_WIFI).apply();
        haptics.play(ok ? Haptics.Pattern.READY : Haptics.Pattern.ERROR);
        if (page == PAGE_CONNECT) show(PAGE_CONNECT);
    }

    /** Saves the choices; the remote reads them on resume. */
    private void apply() {
        SharedPreferences.Editor e = prefs.edit();
        e.putInt(Tuning.TV_TYPE, tv == TV_LG ? Protocol.TV_LG : Protocol.TV_ANDROID);
        e.putInt(Tuning.TV_WIFI, tv == TV_ANDROID ? 1 : 0);
        e.putInt(Tuning.TV_LINK, lgWifi() ? Tuning.LINK_LG_WIFI : Tuning.LINK_BLUETOOTH);
        if (wifiDevice()) {
            e.putInt(Tuning.TARGET, 1);
        } else {
            e.putInt(Tuning.TARGET, 0);
        }
        e.apply();
    }

    private void next() {
        apply();
        finishSetup();
        startActivity(new Intent(this, TutorialActivity.class));
    }

    private void finishSetup() {
        prefs.edit().putBoolean(Tuning.SETUP_DONE, true).putBoolean("tutorialSeen", true).apply();
        finish();
    }
}
