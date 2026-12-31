package nl.daan.zendureplanner;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

/**
 * Start de aansturing automatisch na een reboot van de telefoon, alleen
 * als de aansturing aan stond (control_enabled). De service logt de
 * startreden en stuurt eerst 0 W.
 */
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context ctx, Intent intent) {
        if (intent == null || !Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction()))
            return;
        SharedPreferences prefs = AppLog.prefs(ctx);
        if (!prefs.getBoolean("control_enabled", false)) return;
        try {
            ControlService.start(ctx, "reboot van de telefoon");
        } catch (Exception e) {
            AppLog.appendEvent(ctx, "INFO",
                    "starten na reboot mislukt: " + e.getMessage());
        }
    }
}
