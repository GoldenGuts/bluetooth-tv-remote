package in.weenja.bttvremote.tv;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.List;

import in.weenja.bttvremote.common.Cards;

/**
 * Finding and pairing an LG TV over Wi-Fi, for the setup and for Settings: a search of the Wi-Fi (SSDP) or a typed
 * address, then the prompt on the TV. The pairing (client key, MAC address, name) is saved in the files dir; the
 * caller saves the address and plays the vibration. The only Android part of the tv package.
 */
public final class LgSetup {

    public interface Listener {
        /** On the main thread: paired (ok) with the TV at host, or not; message says what happened. */
        void done(boolean ok, String host, String message);
    }

    /** Wake-on-LAN needs a TV setting. Its name and place differ by model and year. */
    public static final String TURN_ON_NOTE = "To turn the TV on from the phone, turn on \"Turn on via Wi-Fi\" on the "
            + "TV. It is under \"TV On With Mobile\" (or \"Mobile TV On\" on older models), in All Settings → "
            + "General → Devices or in All Settings → Connection.";

    private static final long PAIR_TIMEOUT_MS = 120_000;

    private final Activity activity;
    private final File dir;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LgFinder finder = new LgFinder();
    private WifiManager.MulticastLock multicast;
    private LgLink pairing;
    private AlertDialog pairDialog;
    /** The link is up: the pairing only waits for the TV's name and MAC address now. */
    private boolean readingDetails;
    /** The address saved before this pairing: another TV must not keep the old TV's MAC address and name. */
    private String previousHost = "";

    public LgSetup(Activity activity, Listener listener) {
        this.activity = activity;
        this.dir = dir(activity);
        this.listener = listener;
    }

    /** Where LgLink keeps the pairing. */
    public static File dir(Context context) {
        return new File(context.getFilesDir(), LgLink.DIR);
    }

    public void cancel() {
        finder.cancel();
        releaseMulticast();
        stopPairing();
    }

    // ---- finding ----

    /** Searches the Wi-Fi and lists the LG TVs that answer; a tap pairs. One TV only: it pairs at once. */
    public void find(String currentHost) {
        previousHost = currentHost == null ? "" : currentHost;
        Cards ui = new Cards(activity);
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(ui.dp(20), ui.dp(8), ui.dp(20), ui.dp(8));
        TextView status = ui.label("Searching your Wi-Fi for LG TVs…", 15, Cards.SUBTEXT);
        status.setPadding(0, ui.dp(8), 0, ui.dp(12));
        list.addView(status);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(list);
        AlertDialog[] dialog = new AlertDialog[1];
        dialog[0] = new AlertDialog.Builder(activity, Cards.DIALOG_THEME)
                .setTitle("Find the LG TV")
                .setView(scroll)
                .setPositiveButton("Type the address", (d, w) -> {
                    stopSearch();
                    askAddress();
                })
                .setNegativeButton("Cancel", (d, w) -> stopSearch())
                .setOnCancelListener(d -> stopSearch())
                .show();
        if (!onWifi()) {
            status.setText("The phone is not on Wi-Fi. Connect it to the same Wi-Fi as the TV.");
            return;
        }
        acquireMulticast();
        finder.scan(new LgFinder.Listener() {
            @Override
            public void found(LgFinder.Found f) {
                main.post(() -> {
                    TextView row = ui.label(f.label(), 17, Cards.TEXT);
                    row.setPadding(0, ui.dp(14), 0, ui.dp(14));
                    row.setBackground(ui.pressable(ui.rounded(0, 12)));
                    row.setOnClickListener(v -> {
                        stopSearch();
                        dialog[0].dismiss();
                        pair(f.host);
                    });
                    list.addView(row);
                });
            }

            @Override
            public void done(List<LgFinder.Found> all) {
                main.post(() -> {
                    releaseMulticast();
                    if (!dialog[0].isShowing()) return;
                    if (all.size() == 1) {   // the usual case: no choice to make
                        dialog[0].dismiss();
                        pair(all.get(0).host);
                        return;
                    }
                    status.setText(all.isEmpty()
                            ? "No LG TV answered. Check that the TV is on and on the same Wi-Fi as the phone. "
                            + "Some routers block the search: then type the TV's address."
                            : "Tap your TV.");
                });
            }
        });
    }

    private void stopSearch() {
        finder.cancel();
        releaseMulticast();
    }

    /** The phone is on Wi-Fi (or Ethernet): the TV can only be on the local network. */
    private boolean onWifi() {
        ConnectivityManager cm = activity.getSystemService(ConnectivityManager.class);
        Network n = cm != null ? cm.getActiveNetwork() : null;
        NetworkCapabilities caps = n != null ? cm.getNetworkCapabilities(n) : null;
        return caps != null && (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET));
    }

    /** Some phones drop SSDP traffic without it; the answers come back fine. */
    private void acquireMulticast() {
        releaseMulticast();
        try {
            WifiManager wm = activity.getApplicationContext().getSystemService(WifiManager.class);
            if (wm == null) return;
            multicast = wm.createMulticastLock("bttvremote:lg-search");
            multicast.setReferenceCounted(false);
            multicast.acquire();
        } catch (RuntimeException e) {
            multicast = null;   // no permission: search without it
        }
    }

    private void releaseMulticast() {
        if (multicast == null) return;
        try {
            if (multicast.isHeld()) multicast.release();
        } catch (RuntimeException ignored) {
        }
        multicast = null;
    }

    public void askAddress() {
        EditText field = new EditText(activity);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        field.setText(previousHost);
        field.setHint("192.168.1.20");
        field.setSingleLine();
        int pad = Math.round(16 * activity.getResources().getDisplayMetrics().density);
        field.setPadding(pad, pad, pad, pad);
        new AlertDialog.Builder(activity, Cards.DIALOG_THEME)
                .setTitle("TV address")
                .setMessage("The IP address of the TV. On the TV: All Settings → General (or Connection) → Network → "
                        + "your Wi-Fi or wired connection.")
                .setView(field)
                .setPositiveButton("Connect", (d, w) -> {
                    String host = field.getText().toString().trim();
                    if (!host.isEmpty()) probe(host);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    /** A typed address: the TV's remote-app ports must answer (3001, or 3000 on older firmware). */
    private void probe(String host) {
        AlertDialog wait = new AlertDialog.Builder(activity, Cards.DIALOG_THEME)
                .setTitle("Connecting")
                .setMessage("Looking for an LG TV at " + host + "…")
                .setCancelable(false)
                .show();
        Thread t = new Thread(() -> {
            boolean lg = LgLink.at(host);
            main.post(() -> {
                wait.dismiss();
                if (activity.isFinishing()) return;
                if (lg) pair(host);
                else listener.done(false, host, "No LG TV answers at " + host + " (ports 3000 and 3001). "
                        + "Check that the TV is on and on the same Wi-Fi.");
            });
        }, "lg-probe");
        t.setDaemon(true);
        t.start();
    }

    // ---- pairing ----

    /** Connects to the TV: it shows a prompt the first time, and OK on the TV remote allows this phone. */
    public void pair(String host) {
        stopPairing();
        readingDetails = false;
        if (!host.equals(previousHost)) {
            // Maybe another TV: the client key stays (the same TV at a new address needs no new prompt; another
            // TV just shows its prompt), but the MAC address and the name must come from the new TV.
            LgStore s = new LgStore(dir);
            s.put(LgStore.MACS, null);
            s.put(LgStore.NAME, null);
        }
        pairDialog = new AlertDialog.Builder(activity, Cards.DIALOG_THEME)
                .setTitle("Connecting")
                .setMessage("Connecting to the TV at " + host + "…")
                .setNegativeButton("Cancel", (d, w) -> stopPairing())
                .setCancelable(false)
                .show();
        LgLink[] link = new LgLink[1];
        link[0] = new LgLink(dir, main::post, (state, detail) -> pairStatus(link[0], host, state, detail));
        pairing = link[0];
        link[0].start(host);
        main.postDelayed(pairTimeout, PAIR_TIMEOUT_MS);
    }

    private final Runnable pairTimeout = () -> {
        if (pairing == null) return;
        String host = pairing.host();
        finish(false, host, "The TV did not answer in time. Try again with the TV on.");
    };

    private void pairStatus(LgLink link, String host, int state, String detail) {
        if (link != pairing || readingDetails) return;
        switch (state) {
            case LgLink.PAIRING:
                if (pairDialog != null) {
                    pairDialog.setTitle("Accept on the TV");
                    pairDialog.setMessage("The TV asks whether to allow this phone. Press OK on the TV remote.");
                }
                break;
            case LgLink.CONNECTED:
                readingDetails = true;   // further states of this link do not matter
                main.removeCallbacks(pairTimeout);
                if (pairDialog != null) pairDialog.setMessage("Paired. Reading the TV's name…");
                awaitDetails(link, host, 0);
                break;
            case LgLink.WAITING:
                finish(false, host, "No link to the TV: " + detail);
                break;
            default:
                break;
        }
    }

    /** The name and the MAC address come just after the link is up: wait a moment for them (Wake-on-LAN needs the MAC). */
    private void awaitDetails(LgLink link, String host, int tries) {
        if (link != pairing) return;   // cancelled
        boolean known = !LgLink.savedMacs(dir).isEmpty() && !LgLink.savedName(dir).isEmpty();
        if (!known && tries < 15) {
            main.postDelayed(() -> awaitDetails(link, host, tries + 1), 200);
            return;
        }
        stopPairing();
        String name = LgLink.savedName(dir);
        if (name.isEmpty()) name = "LG TV";
        String message = "Paired: " + name + " (" + host + ")";
        if (LgLink.savedMacs(dir).isEmpty()) {
            message += ". The TV did not tell its MAC address, so the phone cannot turn it on yet: pair again later.";
        }
        listener.done(true, host, message);
    }

    private void finish(boolean ok, String host, String message) {
        stopPairing();
        listener.done(ok, host, message);
    }

    private void stopPairing() {
        main.removeCallbacks(pairTimeout);
        if (pairing != null) {
            pairing.stop();
            pairing = null;
        }
        dismissPairDialog();
    }

    private void dismissPairDialog() {
        if (pairDialog != null) {
            if (pairDialog.isShowing() && !activity.isFinishing()) pairDialog.dismiss();
            pairDialog = null;
        }
    }
}
