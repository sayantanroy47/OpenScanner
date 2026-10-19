// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.testdpc;

import android.app.admin.DeviceAdminReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * The device administrator. Becoming the device owner (`dpm set-device-owner`) names this receiver, and the platform then lets
 * {@link ConfigActivity} write the restrictions of other apps.
 */
public class AdminReceiver extends DeviceAdminReceiver {
    /** The component the platform and the `dpm` tool name this administrator by. */
    static ComponentName component(Context context) {
        return new ComponentName(context, AdminReceiver.class);
    }

    @Override
    public void onEnabled(Context context, Intent intent) {
        Log.i(ConfigActivity.TAG, "device admin enabled");
    }

    @Override
    public void onDisabled(Context context, Intent intent) {
        Log.i(ConfigActivity.TAG, "device admin disabled");
    }
}
