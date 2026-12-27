package org.telegram.ui;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** [mod] Platform views only. No account, Telegram theme or network initialization. */
public final class CrashReportActivity extends Activity {
    static final String REPORT = "report";

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        int pad = Math.round(20 * getResources().getDisplayMetrics().density);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("上次运行时应用意外退出");
        title.setTextSize(21);
        root.addView(title);

        String report = getIntent().getStringExtra(REPORT);
        if (report == null || report.isEmpty()) {
            report = "未取得崩溃记录。";
        }

        TextView details = new TextView(this);
        details.setText("可以截图发给维护者。此记录仅在本机显示，不会自动上传。\n\n"
                + report);
        details.setTextIsSelectable(true);
        details.setPadding(0, pad, 0, pad);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(details);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        Button retry = new Button(this);
        retry.setText("重新打开应用");
        retry.setOnClickListener(v -> {
            startActivity(new Intent(this, LaunchActivity.class));
            finish();
        });
        root.addView(retry);
        setContentView(root);
    }
}
