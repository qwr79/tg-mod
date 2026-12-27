package org.telegram.ui;

import android.app.Activity;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Process;
import android.text.InputType;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.telegram.messenger.ApiCredentials;

/**
 * [mod] First-launch screen: the user enters their own api_id/api_hash here.
 * Nothing is packaged in the APK; credentials are stored locally only.
 * Shown before the login flow whenever no valid hash is stored.
 */
public class ApiHashActivity extends Activity {

    private EditText apiIdField;
    private EditText apiHashField;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        boolean alreadyConfigured = ApiCredentials.isConfigured(this);
        int density = (int) getResources().getDisplayMetrics().density;
        int pad = 24 * density;

        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root);

        TextView title = new TextView(this);
        title.setText("填写 API 凭据");
        title.setTextSize(24);
        title.setTextColor(Color.BLACK);
        root.addView(title, matchWrap());

        TextView desc = new TextView(this);
        desc.setText(alreadyConfigured
                ? "修改 api_id / api_hash 后应用会重启。注意：已有账号会话与原来的 api_id 绑定，"
                + "改了之后需要清除应用数据、重新登录，否则可能登录异常。"
                : "首次使用需要填写你自己的 Telegram API 凭据，填完才能进入登录。\n\n"
                + "api_hash 只保存在本机，不会打包进安装包，也不会上传。\n"
                + "可在 my.telegram.org/apps 查看你的 api_id 和 api_hash。");
        desc.setTextSize(15);
        desc.setPadding(0, 12 * density, 0, 20 * density);
        root.addView(desc, matchWrap());

        TextView idLabel = new TextView(this);
        idLabel.setText("api_id");
        idLabel.setTextSize(14);
        root.addView(idLabel, matchWrap());

        apiIdField = new EditText(this);
        apiIdField.setInputType(InputType.TYPE_CLASS_NUMBER);
        apiIdField.setText(String.valueOf(ApiCredentials.getApiId(this)));
        apiIdField.setSingleLine(true);
        root.addView(apiIdField, matchWrap());

        TextView hashLabel = new TextView(this);
        hashLabel.setText("api_hash（32 位十六进制）");
        hashLabel.setTextSize(14);
        hashLabel.setPadding(0, 16 * density, 0, 0);
        root.addView(hashLabel, matchWrap());

        apiHashField = new EditText(this);
        apiHashField.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        apiHashField.setHint("例如 0123456789abcdef0123456789abcdef");
        String savedHash = ApiCredentials.getApiHash(this);
        if (savedHash != null) {
            apiHashField.setText(savedHash);
        }
        apiHashField.setSingleLine(true);
        root.addView(apiHashField, matchWrap());

        Button save = new Button(this);
        save.setText("保存并重启");
        save.setOnClickListener(v -> onSave());
        LinearLayout.LayoutParams saveParams = matchWrap();
        saveParams.topMargin = 24 * density;
        root.addView(save, saveParams);

        setContentView(scroll);
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private void onSave() {
        String idText = apiIdField.getText().toString().trim();
        String hash = apiHashField.getText().toString().trim();
        int apiId;
        try {
            apiId = Integer.parseInt(idText);
            if (apiId <= 0) {
                throw new NumberFormatException();
            }
        } catch (NumberFormatException e) {
            Toast.makeText(this, "api_id 必须是正整数", Toast.LENGTH_LONG).show();
            return;
        }
        if (!ApiCredentials.isValidHash(hash)) {
            Toast.makeText(this, "api_hash 必须是 32 位十六进制字符", Toast.LENGTH_LONG).show();
            return;
        }
        ApiCredentials.save(this, apiId, hash);
        restartProcess();
    }

    private void restartProcess() {
        Intent intent = new Intent(this, LaunchActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        PendingIntent pending = PendingIntent.getActivity(
                this, 0, intent,
                PendingIntent.FLAG_CANCEL_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        AlarmManager alarm = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
        if (alarm != null) {
            // [mod] exact alarm when permitted: plain set() can be deferred by
            // aggressive OEM power saving, leaving the app closed after save.
            long at = System.currentTimeMillis() + 200;
            try {
                if (android.os.Build.VERSION.SDK_INT >= 31 && alarm.canScheduleExactAlarms()) {
                    alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending);
                } else if (android.os.Build.VERSION.SDK_INT >= 23) {
                    alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending);
                } else {
                    alarm.set(AlarmManager.RTC, at, pending);
                }
            } catch (SecurityException e) {
                alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending);
            }
        } else {
            startActivity(intent);
        }
        finishAffinity();
        Process.killProcess(Process.myPid());
        System.exit(0);
    }

    @Override
    public void onBackPressed() {
        // [mod] No valid hash, no login: back only exits the app.
        if (ApiCredentials.isConfigured(this)) {
            super.onBackPressed();
        } else {
            finishAffinity();
        }
    }
}
