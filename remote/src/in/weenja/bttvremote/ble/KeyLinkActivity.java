package in.weenja.bttvremote.ble;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.VibrationEffect;
import android.os.Vibrator;

import in.weenja.bttvremote.common.Protocol;

/**
 * No UI. Deep link bttvremote://key/<action>, for example bttvremote://key/home, or bttvremote://type/<text>.
 * For Good Lock RegiStar back tap, side key shortcuts, or any launcher shortcut.
 * Without a TV link the phone advertises for a while; the key waits for the TV (KeyQueue.HOST_WAIT_MS).
 * Its own task (taskAffinity ""), so a shortcut never brings the remote to the front.
 */
public class KeyLinkActivity extends Activity {

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Uri uri = getIntent().getData();
        Vibrator vibrator = getSystemService(Vibrator.class);
        // bttvremote://type/<text> types the text (for tests and automation apps).
        String text = uri != null && "type".equals(uri.getHost()) && uri.getPath() != null && uri.getPath().length() > 1
                ? uri.getPath().substring(1) : null;
        int action = text == null && uri != null ? Protocol.action(uri.getLastPathSegment()) : 0;
        LinkService link = LinkService.instance();
        if (text == null && action == 0) {
            vibrator.vibrate(VibrationEffect.createOneShot(300, 120));
        } else if (link != null) {
            link.wakeLink();
            if (text != null) {
                link.type(text, null);
                vibrator.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK));
            } else {
                link.action(action, ok -> vibrator.vibrate(ok
                        ? VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK)
                        : VibrationEffect.createOneShot(300, 120)));
            }
        } else if (LinkService.hasPermissions(this)) {
            // The link is not running yet (first key after an update): start it; it sends the key when it is up.
            Intent start = new Intent(this, LinkService.class).putExtra(LinkService.EXTRA_WAKE, true);
            if (text != null) start.putExtra(LinkService.EXTRA_TEXT, text);
            else start.putExtra(LinkService.EXTRA_ACTION, action);
            try {
                startForegroundService(start);
                vibrator.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK));
            } catch (RuntimeException e) {
                vibrator.vibrate(VibrationEffect.createOneShot(300, 120));
            }
        } else {
            vibrator.vibrate(VibrationEffect.createOneShot(300, 120));
        }
        finish();
        overridePendingTransition(0, 0);
    }
}
