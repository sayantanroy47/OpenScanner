// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.testdpc;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;

/**
 * Writes every automation reply and event OpenScanner sends this package to the log, so a test can see them (M7 7.5). OpenScanner
 * sends them to named packages only, and a package with no receiver leaves no trace, so `reply_package` and the event packages need
 * one that listens. Name this package (`app.openscanner.testdpc`) in either, then read `adb logcat -s OsAutomationEcho`.
 *
 * The extras are logged by name; a document's text, when the person allowed it, is logged by length only.
 */
public class AutomationEchoReceiver extends BroadcastReceiver {
    private static final String TAG = "OsAutomationEcho";

    @Override
    public void onReceive(Context context, Intent intent) {
        StringBuilder line = new StringBuilder(String.valueOf(intent.getAction()));
        Bundle extras = intent.getExtras();
        if (extras != null) {
            for (String key : extras.keySet()) {
                Object value = extras.get(key);
                line.append(' ').append(key).append('=');
                if ("text".equals(key) && value instanceof String) {
                    line.append('<').append(((String) value).length()).append(" chars>");
                } else {
                    line.append(value);
                }
            }
        }
        if (intent.getClipData() != null) line.append(" grant=").append(intent.getClipData().getItemAt(0).getUri());
        Log.i(TAG, line.toString());
    }
}
