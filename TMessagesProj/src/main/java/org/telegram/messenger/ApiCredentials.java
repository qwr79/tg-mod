package org.telegram.messenger;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * [mod] Runtime api_id/api_hash entered by the user on first launch.
 * The real api_hash is never packaged in the APK or injected by CI;
 * it lives only in this app's private SharedPreferences.
 */
public class ApiCredentials {

    private static final String PREFS = "apiCredentials";
    private static final String KEY_API_ID = "api_id";
    private static final String KEY_API_HASH = "api_hash";
    public static final int DEFAULT_API_ID = 33994260;

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static boolean isValidHash(String hash) {
        return hash != null && hash.matches("[0-9a-fA-F]{32}") && !hash.matches("0{32}"); // [mod] all-zero is the packaged dummy, never a real hash
    }

    public static boolean isConfigured(Context context) {
        if (context == null) {
            return false;
        }
        SharedPreferences p = prefs(context);
        return p.getInt(KEY_API_ID, 0) > 0 && isValidHash(p.getString(KEY_API_HASH, null));
    }

    public static int getApiId(Context context) {
        int id = prefs(context).getInt(KEY_API_ID, 0);
        return id > 0 ? id : DEFAULT_API_ID;
    }

    public static String getApiHash(Context context) {
        String hash = prefs(context).getString(KEY_API_HASH, null);
        return isValidHash(hash) ? hash.toLowerCase() : null;
    }

    public static void save(Context context, int apiId, String apiHash) {
        prefs(context).edit()
                .putInt(KEY_API_ID, apiId)
                .putString(KEY_API_HASH, apiHash.trim().toLowerCase())
                .commit();
        apply(context);
    }

    /** Assign stored credentials to BuildVars. Call early, before ConnectionsManager init. */
    public static boolean apply(Context context) {
        if (!isConfigured(context)) {
            return false;
        }
        BuildVars.APP_ID = getApiId(context);
        BuildVars.APP_HASH = getApiHash(context);
        return true;
    }
}
