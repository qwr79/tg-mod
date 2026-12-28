package org.telegram.messenger;

// [mod] New file: OpenAI-compatible chat completions client using HttpURLConnection + org.json.
import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

public class AiClient {

    private static final int CONNECT_TIMEOUT_MS = 15000;
    private static final int READ_TIMEOUT_MS = 90000;

    public interface Callback {
        void onSuccess(String content);
        void onError(String error);
    }

    private static void postToMain(Callback callback, boolean success, String text) {
        if (callback == null) {
            return;
        }
        Handler handler = new Handler(Looper.getMainLooper());
        handler.post(() -> {
            if (success) {
                callback.onSuccess(text);
            } else {
                callback.onError(text);
            }
        });
    }

    // [mod] Never include the API key in any error message or log.
    private static String truncate(String s, int maxLen) {
        if (s == null) {
            return "";
        }
        return s.length() <= maxLen ? s : s.substring(0, maxLen);
    }

    private static String readAll(InputStream stream) throws Exception {
        if (stream == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line).append('\n');
            }
        }
        return sb.toString();
    }

    public static void chat(Context context, String system, String user, Callback callback) {
        if (context == null) {
            postToMain(callback, false, "上下文为空");
            return;
        }
        final Context appContext = context.getApplicationContext();

        final String apiKey = AiOrganizeConfig.getApiKey(appContext);
        if (apiKey == null || apiKey.trim().isEmpty()) {
            postToMain(callback, false, "未填写API Key");
            return;
        }

        final String baseUrl = AiOrganizeConfig.getBaseUrl(appContext);
        final String model = AiOrganizeConfig.getModel(appContext);

        new Thread(() -> {
            HttpURLConnection connection = null;
            try {
                String url = baseUrl == null ? "" : baseUrl.trim();
                while (url.endsWith("/")) {
                    url = url.substring(0, url.length() - 1);
                }
                if (!url.endsWith("/chat/completions")) {
                    url = url + "/chat/completions";
                }

                JSONArray messages = new JSONArray();
                JSONObject sysMsg = new JSONObject();
                sysMsg.put("role", "system");
                sysMsg.put("content", system == null ? "" : system);
                messages.put(sysMsg);

                JSONObject userMsg = new JSONObject();
                userMsg.put("role", "user");
                userMsg.put("content", user == null ? "" : user);
                messages.put(userMsg);

                JSONObject body = new JSONObject();
                body.put("model", model == null ? "" : model);
                body.put("messages", messages);
                body.put("temperature", 0.3);

                byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);

                connection = (HttpURLConnection) new URL(url).openConnection();
                connection.setRequestMethod("POST");
                connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
                connection.setReadTimeout(READ_TIMEOUT_MS);
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                connection.setRequestProperty("Authorization", "Bearer " + apiKey);

                try (OutputStream os = connection.getOutputStream()) {
                    os.write(payload);
                    os.flush();
                }

                int status = connection.getResponseCode();
                InputStream responseStream = status >= 200 && status < 300
                        ? connection.getInputStream()
                        : connection.getErrorStream();
                String responseText = readAll(responseStream);

                if (status != HttpURLConnection.HTTP_OK) {
                    postToMain(callback, false,
                            "请求失败，状态码：" + status + "，响应：" + truncate(responseText, 200));
                    return;
                }

                JSONObject json = new JSONObject(responseText);
                JSONArray choices = json.optJSONArray("choices");
                if (choices == null || choices.length() == 0) {
                    postToMain(callback, false, "响应缺少choices");
                    return;
                }
                JSONObject first = choices.optJSONObject(0);
                JSONObject message = first == null ? null : first.optJSONObject("message");
                String content = message == null ? null : message.optString("content", null);
                if (content == null) {
                    postToMain(callback, false, "响应缺少content");
                    return;
                }
                postToMain(callback, true, content);
            } catch (Exception e) {
                String msg = e.getMessage();
                postToMain(callback, false,
                        "请求异常：" + (msg == null ? e.getClass().getSimpleName() : truncate(msg, 200)));
            } finally {
                if (connection != null) {
                    connection.disconnect();
                }
            }
        }).start();
    }
}
