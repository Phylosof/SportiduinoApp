package org.sportiduino.app;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.nfc.NfcAdapter;
import android.nfc.cardemulation.CardEmulation;
import android.os.Build;
import android.util.Log;

/**
 * Turns on and off the mode when the phone acts as a card for a base station
 */
public class PhoneCardMode {
    private static final String TAG = "PhoneCardMode";
    private static final int ANDROID_15 = 35;
    // NfcAdapter constants added in Android 15
    private static final int FLAG_READER_DISABLE = 0;
    private static final int FLAG_LISTEN_NFC_PASSIVE_A = 1;

    public static boolean isSupported(Context context) {
        return NfcAdapter.getDefaultAdapter(context) != null
                && context.getPackageManager().hasSystemFeature(PackageManager.FEATURE_NFC_HOST_CARD_EMULATION);
    }

    /** The activity should be resumed */
    public static void enable(Activity activity) {
        NfcAdapter adapter = NfcAdapter.getDefaultAdapter(activity);
        try {
            CardEmulation.getInstance(adapter).setPreferredService(activity,
                    new ComponentName(activity, StationApduService.class));
        } catch (RuntimeException e) {
            Log.e(TAG, "setPreferredService failed", e);
        }
        if (Build.VERSION.SDK_INT >= ANDROID_15) {
            // Phone's own field shouldn't disturb the station
            try {
                NfcAdapter.class.getMethod("setDiscoveryTechnology", Activity.class, int.class, int.class)
                        .invoke(adapter, activity, FLAG_READER_DISABLE, FLAG_LISTEN_NFC_PASSIVE_A);
            } catch (Exception e) {
                Log.e(TAG, "setDiscoveryTechnology failed", e);
            }
        }
    }

    public static void disable(Activity activity) {
        NfcAdapter adapter = NfcAdapter.getDefaultAdapter(activity);
        try {
            CardEmulation.getInstance(adapter).unsetPreferredService(activity);
        } catch (RuntimeException e) {
            Log.e(TAG, "unsetPreferredService failed", e);
        }
        if (Build.VERSION.SDK_INT >= ANDROID_15) {
            try {
                NfcAdapter.class.getMethod("resetDiscoveryTechnology", Activity.class).invoke(adapter, activity);
            } catch (Exception e) {
                Log.e(TAG, "resetDiscoveryTechnology failed", e);
            }
        }
    }
}
