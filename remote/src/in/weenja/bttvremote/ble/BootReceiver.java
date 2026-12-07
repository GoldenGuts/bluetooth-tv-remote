package in.weenja.bttvremote.ble;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Starts the Bluetooth link after a phone restart and after an app update (which ends the process), so shortcut
 * keys and the volume keys work before the remote opens. Both broadcasts may start a connectedDevice service.
 * The link stays idle (no advertising) until the remote opens or a key comes.
 */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        String a = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(a) && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)) return;
        if (!LinkService.hasPermissions(context) || !LinkService.wanted(context)) return;
        try {
            context.startForegroundService(new Intent(context, LinkService.class));
        } catch (RuntimeException ignored) {
        }
    }
}
