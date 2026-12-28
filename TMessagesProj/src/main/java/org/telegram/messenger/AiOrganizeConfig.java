package org.telegram.messenger;

// [mod] New file: stores AI organize settings in SharedPreferences "aiOrganize".
import android.content.Context;
import android.content.SharedPreferences;

public class AiOrganizeConfig {

    private static final String PREFS_NAME = "aiOrganize";
    private static final String KEY_BASE_URL = "baseUrl";
    private static final String KEY_API_KEY = "apiKey";
    private static final String KEY_MODEL = "model";
    private static final String KEY_CATEGORIES = "categories";

    private static final String DEFAULT_BASE_URL = "https://jiuguan.eu.cc/v1";
    private static final String DEFAULT_MODEL = "deepseek-v4.1-flash-1214";
    private static final String DEFAULT_API_KEY = "";
    private static final String DEFAULT_CATEGORIES = "";

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public static String getBaseUrl(Context context) {
        return prefs(context).getString(KEY_BASE_URL, DEFAULT_BASE_URL);
    }

    // [mod] API key is never logged anywhere.
    public static String getApiKey(Context context) {
        return prefs(context).getString(KEY_API_KEY, DEFAULT_API_KEY);
    }

    public static String getModel(Context context) {
        return prefs(context).getString(KEY_MODEL, DEFAULT_MODEL);
    }

    public static String getCategories(Context context) {
        return prefs(context).getString(KEY_CATEGORIES, DEFAULT_CATEGORIES);
    }

    public static void save(Context context, String baseUrl, String apiKey, String model) {
        save(context, baseUrl, apiKey, model, null);
    }

    public static void save(Context context, String baseUrl, String apiKey, String model, String categories) {
        SharedPreferences.Editor editor = prefs(context).edit();
        if (baseUrl != null) {
            editor.putString(KEY_BASE_URL, baseUrl);
        }
        if (apiKey != null) {
            editor.putString(KEY_API_KEY, apiKey);
        }
        if (model != null) {
            editor.putString(KEY_MODEL, model);
        }
        if (categories != null) {
            editor.putString(KEY_CATEGORIES, categories);
        }
        editor.apply();
    }

    public static boolean isConfigured(Context context) {
        String key = getApiKey(context);
        return key != null && !key.trim().isEmpty();
    }
}
