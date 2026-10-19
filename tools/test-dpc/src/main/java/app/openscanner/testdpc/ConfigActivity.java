// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.testdpc;

import android.app.Activity;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;

/**
 * Writes one app's managed configuration, then finishes without showing anything (M7 phase 7.6, D13).
 *
 * Each start replaces the whole set: a key that is not passed is cleared, so a run states the complete configuration it tests. The
 * extras are the restriction keys of `app_restrictions.xml`:
 *
 * <ul>
 *   <li>{@code --esa allowed_destinations folder,email} (a string array, comma-separated)</li>
 *   <li>{@code --ez disable_cloud true}, {@code disable_ai}, {@code force_app_lock}, {@code force_secure_screen},
 *       {@code disable_wifi_transfer}, {@code allow_audit_export} (booleans)</li>
 *   <li>{@code --es default_email_recipient you@example.org} (a string)</li>
 *   <li>{@code --es target app.openscanner.debug}: the package the restrictions are written for (required)</li>
 *   <li>{@code --ez clear true}: writes an empty set, which removes every restriction</li>
 * </ul>
 *
 * The outcome is one line under the tag {@code TestDpc}. A caller that is not the device owner gets a {@link SecurityException}, which
 * is logged rather than thrown, so the command line shows the reason.
 */
public class ConfigActivity extends Activity {
    static final String TAG = "TestDpc";

    private static final String[] BOOLEAN_KEYS = {
        "disable_cloud",
        "disable_ai",
        "force_app_lock",
        "force_secure_screen",
        "disable_wifi_transfer",
        "allow_audit_export",
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent intent = getIntent();
        String target = intent.getStringExtra("target");
        if (target == null || target.isEmpty()) {
            Log.e(TAG, "no target package: pass --es target app.openscanner.debug");
            finish();
            return;
        }

        DevicePolicyManager dpm = getSystemService(DevicePolicyManager.class);
        ComponentName admin = AdminReceiver.component(this);
        Bundle restrictions = intent.getBooleanExtra("clear", false) ? new Bundle() : restrictionsFrom(intent);

        try {
            dpm.setApplicationRestrictions(admin, target, restrictions);
            Log.i(TAG, "restrictions for " + target + ": " + describe(restrictions));
        } catch (SecurityException e) {
            Log.e(TAG, "not the device owner, so the restrictions were not written: " + e.getMessage());
        }
        finish();
    }

    /** The bundle for the extras on [intent]. Only the keys the caller passed are set. */
    static Bundle restrictionsFrom(Intent intent) {
        Bundle restrictions = new Bundle();
        String[] allowed = intent.getStringArrayExtra("allowed_destinations");
        if (allowed != null) {
            restrictions.putStringArray("allowed_destinations", allowed);
        }
        for (String key : BOOLEAN_KEYS) {
            if (intent.hasExtra(key)) {
                restrictions.putBoolean(key, intent.getBooleanExtra(key, false));
            }
        }
        String email = intent.getStringExtra("default_email_recipient");
        if (email != null) {
            restrictions.putString("default_email_recipient", email);
        }
        return restrictions;
    }

    /** The keys of [restrictions] with their values, for the log line. */
    static String describe(Bundle restrictions) {
        if (restrictions.isEmpty()) {
            return "(none)";
        }
        StringBuilder out = new StringBuilder();
        for (String key : restrictions.keySet()) {
            if (out.length() > 0) {
                out.append(", ");
            }
            Object value = restrictions.get(key);
            out.append(key).append('=');
            if (value instanceof String[]) {
                out.append(String.join("|", (String[]) value));
            } else {
                out.append(value);
            }
        }
        return out.toString();
    }
}
