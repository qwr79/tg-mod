package org.telegram.ui;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.collection.LongSparseArray;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.AiClient;
import org.telegram.messenger.AiOrganizeConfig;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.MessagesStorage;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;
import org.telegram.tlgen.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class AiOrganizeActivity extends Activity {

    // [mod] pending summary payload shared with other screens
    public static volatile String pendingSummaryTitle;
    public static volatile String pendingSummaryText;

    private int account;
    private String mode;

    private EditText baseUrlEdit;
    private EditText apiKeyEdit;
    private EditText modelEdit;
    private EditText categoriesEdit;

    private Button startButton;
    private TextView statusText;
    private TextView previewText;
    private LinearLayout previewContainer;
    private Button confirmButton;
    private Button cancelButton;

    private final Map<String, List<Long>> pendingCategories = new LinkedHashMap<>();
    private final Map<Long, String> pendingTitles = new HashMap<>();
    private final Set<Long> pendingAssigned = new HashSet<>();
    private final Set<String> allowedCategories = new HashSet<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            Intent intent = getIntent();
            mode = intent != null ? intent.getStringExtra("mode") : null;
            if (mode == null) {
                mode = "organize";
            }
            account = intent != null ? intent.getIntExtra("account", UserConfig.selectedAccount) : UserConfig.selectedAccount;

            LinearLayout root = new LinearLayout(this);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setBackgroundColor(Color.WHITE);
            root.setPadding(dp(16), dp(16), dp(16), dp(16));

            ScrollView scrollView = new ScrollView(this);
            scrollView.setBackgroundColor(Color.WHITE);
            scrollView.addView(root, new ScrollView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            // [mod] title
            TextView title = new TextView(this);
            title.setText("AI 整理群组");
            title.setTextColor(Color.BLACK);
            title.setTextSize(20);
            root.addView(title);

            // [mod] description
            TextView desc = new TextView(this);
            desc.setText("会发送群名与部分消息文本到所填接口，key只存本机。");
            desc.setTextColor(Color.BLACK);
            desc.setTextSize(13);
            desc.setPadding(0, dp(8), 0, dp(8));
            root.addView(desc);

            // [mod] settings section
            baseUrlEdit = addEditText(root, "baseUrl", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
            apiKeyEdit = addEditText(root, "apiKey", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            modelEdit = addEditText(root, "model", InputType.TYPE_CLASS_TEXT);
            categoriesEdit = addEditText(root, "自定义类别，逗号分隔，可空", InputType.TYPE_CLASS_TEXT);

            baseUrlEdit.setText(AiOrganizeConfig.getBaseUrl(this));
            apiKeyEdit.setText(AiOrganizeConfig.getApiKey(this));
            modelEdit.setText(AiOrganizeConfig.getModel(this));
            categoriesEdit.setText(AiOrganizeConfig.getCategories(this));

            Button saveButton = addButton(root, "保存设置");
            saveButton.setOnClickListener(v -> {
                saveSettings();
                Toast.makeText(this, "设置已保存", Toast.LENGTH_SHORT).show();
            });

            statusText = new TextView(this);
            statusText.setTextColor(Color.BLACK);
            statusText.setTextSize(14);
            statusText.setPadding(0, dp(8), 0, dp(8));
            root.addView(statusText);

            if ("summary".equals(mode)) {
                buildSummaryUi(root);
            } else {
                buildOrganizeUi(root);
            }

            setContentView(scrollView);
        } catch (Throwable t) {
            Toast.makeText(this, "初始化失败: " + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    // [mod] organize UI
    private void buildOrganizeUi(LinearLayout root) {
        startButton = addButton(root, "开始 AI 分类");
        startButton.setOnClickListener(v -> startOrganize());

        previewText = new TextView(this);
        previewText.setTextColor(Color.BLACK);
        previewText.setTextSize(14);
        previewText.setPadding(0, dp(8), 0, dp(8));
        root.addView(previewText);

        // [mod] 可调预览容器
        previewContainer = new LinearLayout(this);
        previewContainer.setOrientation(LinearLayout.VERTICAL);
        root.addView(previewContainer);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);

        confirmButton = new Button(this);
        confirmButton.setText("确认");
        confirmButton.setVisibility(View.GONE);
        confirmButton.setOnClickListener(v -> confirmCategories());
        buttons.addView(confirmButton);

        cancelButton = new Button(this);
        cancelButton.setText("取消");
        cancelButton.setVisibility(View.GONE);
        cancelButton.setOnClickListener(v -> {
            pendingCategories.clear();
            pendingTitles.clear();
            previewText.setText("");
            if (previewContainer != null) {
                previewContainer.removeAllViews();
            }
            confirmButton.setVisibility(View.GONE);
            cancelButton.setVisibility(View.GONE);
        });
        buttons.addView(cancelButton);

        root.addView(buttons);
    }

    // [mod] summary UI
    private void buildSummaryUi(LinearLayout root) {
        TextView titleView = new TextView(this);
        titleView.setText(pendingSummaryTitle != null ? pendingSummaryTitle : "");
        titleView.setTextColor(Color.BLACK);
        titleView.setTextSize(16);
        titleView.setPadding(0, dp(8), 0, dp(8));
        root.addView(titleView);

        startButton = addButton(root, "开始 AI 总结");
        startButton.setOnClickListener(v -> startSummary());

        previewText = new TextView(this);
        previewText.setTextColor(Color.BLACK);
        previewText.setTextSize(14);
        previewText.setTextIsSelectable(true);
        previewText.setPadding(0, dp(8), 0, dp(8));
        root.addView(previewText);

        Button copyButton = addButton(root, "复制总结");
        copyButton.setOnClickListener(v -> {
            try {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("summary", previewText.getText()));
                    Toast.makeText(this, "已复制", Toast.LENGTH_SHORT).show();
                }
            } catch (Throwable t) {
                Toast.makeText(this, "复制失败: " + t.getMessage(), Toast.LENGTH_LONG).show();
            }
        });

        // [mod] auto summarize on entry
        startSummary();
    }

    private void saveSettings() {
        try {
            String base = baseUrlEdit.getText().toString().trim();
            String key = apiKeyEdit.getText().toString().trim();
            String model = modelEdit.getText().toString().trim();
            String categories = categoriesEdit.getText().toString().trim();
            AiOrganizeConfig.save(this, base, key, model, categories);
        } catch (Throwable t) {
            Toast.makeText(this, "保存失败: " + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    // [mod] organize flow
    private void startOrganize() {
        try {
            saveSettings();
            if (!AiOrganizeConfig.isConfigured(this)) {
                statusText.setText("请先填写 apiKey 等设置");
                return;
            }

            pendingCategories.clear();
            pendingTitles.clear();
            previewText.setText("");
            if (previewContainer != null) {
                previewContainer.removeAllViews();
            }
            confirmButton.setVisibility(View.GONE);
            cancelButton.setVisibility(View.GONE);

            MessagesController mc = MessagesController.getInstance(account);
            LongSparseArray<TLGen_Dialog> dialogs = mc.dialogs_dict;
            if (dialogs == null) {
                statusText.setText("没有可整理的群组");
                return;
            }

            final List<Long> collectedIds = new ArrayList<>();
            final Map<Long, String> collectedTypes = new HashMap<>();
            final Map<Long, String> collectedTitles = new HashMap<>();

            int size = dialogs.size();
            for (int i = 0; i < size && collectedIds.size() < 200; i++) {
                TLGen_Dialog dialog = dialogs.valueAt(i);
                if (dialog == null) continue;
                long dialogId = dialog.id;
                if (dialogId >= 0) continue;
                long chatId = -dialogId;
                TLGen_Chat chat = mc.getChat(chatId);
                if (chat == null) continue;
                String title = chat.title;
                if (TextUtils.isEmpty(title)) continue;

                String type = chat.megagroup ? "群组" : "频道";
                collectedIds.add(dialogId);
                collectedTypes.put(dialogId, type);
                collectedTitles.put(dialogId, title);
                pendingTitles.put(dialogId, title);
            }

            if (collectedIds.isEmpty()) {
                statusText.setText("没有可整理的群组");
                return;
            }

            startButton.setEnabled(false);
            startButton.setText("AI 分类中…");
            statusText.setText("读取最近消息中…");

            // [mod] 读取每群最近消息后再分类
            MessagesStorage.getInstance(account).getRecentDialogTexts(
                    new ArrayList<>(collectedIds), 5, 80, textsMap -> {
                        runOnUiThread(() -> {
                            try {
                                runOrganizeBatches(collectedIds, collectedTypes, collectedTitles, textsMap);
                            } catch (Throwable t) {
                                startButton.setEnabled(true);
                                startButton.setText("开始 AI 分类");
                                statusText.setText("异常: " + t.getMessage());
                            }
                        });
                    });
        } catch (Throwable t) {
            startButton.setEnabled(true);
            startButton.setText("开始 AI 分类");
            statusText.setText("异常: " + t.getMessage());
        }
    }

    // [mod] 分批串行分类
    private void runOrganizeBatches(List<Long> collectedIds, Map<Long, String> collectedTypes,
                                    Map<Long, String> collectedTitles,
                                    Map<Long, ArrayList<String>> textsMap) {
        final int batchSize = 50;
        final int totalBatches = (collectedIds.size() + batchSize - 1) / batchSize;

        pendingCategories.clear();
        pendingAssigned.clear();
        pendingTitles.clear();
        for (Long id : collectedIds) {
            String t = collectedTitles.get(id);
            pendingTitles.put(id, t != null ? t : String.valueOf(id));
        }

        // [mod] 解析允许类别集合
        allowedCategories.clear();
        String rawCats = categoriesEdit.getText().toString().trim();
        if (!TextUtils.isEmpty(rawCats)) {
            String[] parts = rawCats.split("[,，]");
            for (String p : parts) {
                String c = p.trim();
                if (c.length() > 12) c = c.substring(0, 12);
                if (!TextUtils.isEmpty(c)) allowedCategories.add(c);
            }
        }

        final Set<Long> validIds = new HashSet<>(collectedIds);
        runOrganizeBatch(0, totalBatches, batchSize, collectedIds, collectedTypes,
                collectedTitles, textsMap, validIds);
    }

    private void runOrganizeBatch(final int batchIndex, final int totalBatches, final int batchSize,
                                  final List<Long> collectedIds, final Map<Long, String> collectedTypes,
                                  final Map<Long, String> collectedTitles,
                                  final Map<Long, ArrayList<String>> textsMap,
                                  final Set<Long> validIds) {
        if (batchIndex >= totalBatches) {
            finishOrganize();
            return;
        }

        int startIdx = batchIndex * batchSize;
        int endIdx = Math.min(startIdx + batchSize, collectedIds.size());

        StringBuilder list = new StringBuilder();
        for (int i = startIdx; i < endIdx; i++) {
            Long id = collectedIds.get(i);
            String type = collectedTypes.get(id);
            String title = collectedTitles.get(id);
            if (title != null && title.length() > 60) {
                title = title.substring(0, 60);
            }
            StringBuilder msgs = new StringBuilder();
            ArrayList<String> list0 = textsMap != null ? textsMap.get(id) : null;
            if (list0 != null) {
                for (int k = 0; k < list0.size(); k++) {
                    if (k > 0) msgs.append(" / ");
                    String m = list0.get(k);
                    if (m == null) m = "";
                    m = m.replace("\n", " ").replace("\r", " ");
                    msgs.append(m);
                }
            }
            String msgsStr = msgs.toString();
            if (msgsStr.length() > 240) {
                msgsStr = msgsStr.substring(0, 240);
            }
            list.append(id).append('|').append(type).append('|')
                    .append(title != null ? title : "").append('|').append(msgsStr).append('\n');
        }

        String system = "你是一个群组分类助手，只返回 JSON 数组，不要任何解释。";
        StringBuilder user = new StringBuilder();
        user.append("请把以下群组按用途主题细分类，返回 JSON 数组: [{\"category\":\"类别名\",\"ids\":[...]}]。\n");
        user.append("要求：最多12类；同名或近义类别合并；不要硬塞无关群进大类，拿不准放\"其他\"；每个id最多出现一次，尽量全覆盖。\n");
        user.append("参考示例（按实际调整）：助力通知、角色卡、资源分享、成人交流、科技资讯、游戏、学习、闲聊、工具机器人、新闻频道。\n");
        if (!allowedCategories.isEmpty()) {
            user.append("只能使用以下类别: ");
            int n = 0;
            for (String c : allowedCategories) {
                if (n > 0) user.append('、');
                user.append(c);
                n++;
            }
            user.append("，其他类别一律归入\"其他\"。\n");
        }
        // [mod] 跨批复用已用类别
        if (!pendingCategories.isEmpty()) {
            user.append("已用类别: ");
            int n = 0;
            for (String c : pendingCategories.keySet()) {
                if (TextUtils.isEmpty(c)) continue;
                if (n > 0) user.append('、');
                user.append(c);
                n++;
            }
            user.append("。请优先复用这些类别名，总类别数(含已用)不超过12类。\n");
        }
        user.append("每行格式: id|类型|标题|最近消息\n").append(list);

        statusText.setText("第" + (batchIndex + 1) + "/" + totalBatches + "批分类中…");

        AiClient.chat(this, system, user.toString(), new AiClient.Callback() {
            @Override
            public void onSuccess(String result) {
                if (isFinishing()) return;
                runOnUiThread(() -> {
                    try {
                        parseOrganizeResult(result, validIds, false);
                        runOrganizeBatch(batchIndex + 1, totalBatches, batchSize, collectedIds,
                                collectedTypes, collectedTitles, textsMap, validIds);
                    } catch (Throwable t) {
                        startButton.setEnabled(true);
                        startButton.setText("开始 AI 分类");
                        statusText.setText("解析失败: " + t.getMessage());
                    }
                });
            }

            @Override
            public void onError(String error) {
                if (isFinishing()) return;
                runOnUiThread(() -> {
                    startButton.setEnabled(true);
                    startButton.setText("开始 AI 分类");
                    statusText.setText("AI 分类失败(已完成" + batchIndex + "/" + totalBatches + "批): " + error);
                });
            }
        });
    }

    // [mod] 全部分批完成：未分配的归入其他并展示预览
    private void finishOrganize() {
        startButton.setEnabled(true);
        startButton.setText("开始 AI 分类");

        List<Long> unassigned = new ArrayList<>();
        for (Long id : pendingTitles.keySet()) {
            if (!pendingAssigned.contains(id)) {
                unassigned.add(id);
            }
        }
        if (!unassigned.isEmpty()) {
            List<Long> other = pendingCategories.get("其他");
            if (other == null) {
                other = new ArrayList<>();
                pendingCategories.put("其他", other);
            }
            for (Long id : unassigned) {
                if (pendingAssigned.contains(id)) continue;
                pendingAssigned.add(id);
                other.add(id);
            }
        }

        renderPreview();
        confirmButton.setVisibility(View.VISIBLE);
        cancelButton.setVisibility(View.VISIBLE);
        statusText.setText("分类预览，确认后生效");
    }

    // [mod] 可调预览渲染
    private void renderPreview() {
        if (previewContainer == null) return;
        previewContainer.removeAllViews();
        for (Map.Entry<String, List<Long>> entry : pendingCategories.entrySet()) {
            String category = entry.getKey();
            List<Long> ids = entry.getValue();
            TextView header = new TextView(this);
            header.setText("【" + category + "】(" + (ids != null ? ids.size() : 0) + ")");
            header.setTextColor(Color.BLACK);
            header.setTextSize(14);
            header.setPadding(0, dp(6), 0, dp(2));
            previewContainer.addView(header);

            if (ids == null) continue;
            for (final Long id : ids) {
                if (id == null) continue;
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);

                TextView nameView = new TextView(this);
                String t = pendingTitles.get(id);
                nameView.setText(t != null ? t : String.valueOf(id));
                nameView.setTextColor(Color.BLACK);
                nameView.setTextSize(13);
                nameView.setLayoutParams(new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                row.addView(nameView);

                Button categoryBtn = new Button(this);
                categoryBtn.setText(category);
                categoryBtn.setAllCaps(false);
                categoryBtn.setOnClickListener(v -> showCategoryPicker(id, category));
                row.addView(categoryBtn);

                previewContainer.addView(row);
            }
        }
    }

    // [mod] 类别选择弹窗
    private void showCategoryPicker(final Long id, final String currentCategory) {
        final List<String> options = new ArrayList<>(pendingCategories.keySet());
        if (!options.contains("其他")) {
            options.add("其他");
        }
        final String removeOption = "移出";
        final List<String> allOptions = new ArrayList<>(options);
        allOptions.add(removeOption);

        final String[] items = allOptions.toArray(new String[0]);
        new android.app.AlertDialog.Builder(this)
                .setTitle("选择类别")
                .setItems(items, (dialog, which) -> {
                    String chosen = items[which];
                    // [mod] 从原类别移除
                    for (Map.Entry<String, List<Long>> e : pendingCategories.entrySet()) {
                        if (e.getValue() != null) {
                            e.getValue().remove(id);
                        }
                    }
                    if (!removeOption.equals(chosen)) {
                        List<Long> target = pendingCategories.get(chosen);
                        if (target == null) {
                            target = new ArrayList<>();
                            pendingCategories.put(chosen, target);
                        }
                        if (!target.contains(id)) {
                            target.add(id);
                        }
                    }
                    renderPreview();
                })
                .show();
    }

    // [mod] tolerant JSON parsing, 支持跨批合并
    private void parseOrganizeResult(String result, Set<Long> validIds, boolean clearBefore) {
        try {
            if (clearBefore) {
                pendingCategories.clear();
                pendingAssigned.clear();
            }
            if (result == null) {
                return;
            }
            int start = result.indexOf('[');
            int end = result.lastIndexOf(']');
            if (start < 0 || end < 0 || end <= start) {
                return;
            }
            String json = result.substring(start, end + 1);
            JSONArray array = new JSONArray(json);

            for (int i = 0; i < array.length(); i++) {
                JSONObject obj = array.optJSONObject(i);
                if (obj == null) continue;
                String category = obj.optString("category", "").trim();
                if (category.length() > 12) {
                    category = category.substring(0, 12);
                }
                if (TextUtils.isEmpty(category)) {
                    category = "其他";
                }
                // [mod] 不在允许集合的类别归入其他
                if (!allowedCategories.isEmpty() && !allowedCategories.contains(category)) {
                    category = "其他";
                }

                JSONArray ids = obj.optJSONArray("ids");
                if (ids == null) continue;

                List<Long> list = pendingCategories.get(category);
                if (list == null) {
                    list = new ArrayList<>();
                    pendingCategories.put(category, list);
                }

                for (int j = 0; j < ids.length(); j++) {
                    long id = ids.optLong(j, 0);
                    if (id == 0) continue;
                    if (!validIds.contains(id)) continue;
                    if (pendingAssigned.contains(id)) continue;
                    pendingAssigned.add(id);
                    list.add(id);
                }
            }
        } catch (Throwable t) {
            // [mod] 单批解析失败忽略，继续后续批次
        }
    }

    // [mod] apply categories
    private void confirmCategories() {
        try {
            MessagesController mc = MessagesController.getInstance(account);
            MessagesStorage storage = MessagesStorage.getInstance(account);
            NotificationCenter nc = NotificationCenter.getInstance(account);

            int success = 0;
            int failed = 0;

            for (Map.Entry<String, List<Long>> entry : pendingCategories.entrySet()) {
                List<Long> ids = entry.getValue();
                // [mod] 空类别不建文件夹
                if (ids == null || ids.isEmpty()) continue;
                String name = entry.getKey();
                try {
                    applyOneCategory(mc, storage, nc, name, ids);
                    success++;
                } catch (Throwable t) {
                    failed++;
                }
            }

            confirmButton.setVisibility(View.GONE);
            cancelButton.setVisibility(View.GONE);
            statusText.setText("完成: 成功 " + success + " 类，失败 " + failed
                    + " 类。同名文件夹已更新为本次结果，本次未出现的旧类别文件夹不会自动删除，可在文件夹设置手动删除。");
            Toast.makeText(this, "完成: 成功 " + success + "，失败 " + failed, Toast.LENGTH_SHORT).show();
        } catch (Throwable t) {
            Toast.makeText(this, "应用失败: " + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void applyOneCategory(MessagesController mc, MessagesStorage storage, NotificationCenter nc,
                                  String name, List<Long> ids) {
        MessagesController.DialogFilter filter = null;
        ArrayList<MessagesController.DialogFilter> filters = mc.getDialogFilters();
        if (filters != null) {
            for (MessagesController.DialogFilter f : filters) {
                if (f != null && f.id != 0 && name.equals(f.name)) {
                    filter = f;
                    break;
                }
            }
        }

        boolean isNew = false;
        if (filter == null) {
            isNew = true;
            filter = new MessagesController.DialogFilter();
            // [mod] find free id starting from 2
            int freeId = 2;
            while (mc.dialogFiltersById != null && mc.dialogFiltersById.get(freeId) != null) {
                freeId++;
            }
            filter.id = freeId;
            filter.name = name;
            filter.flags = 0;
            filter.pendingUnreadCount = -1;
            filter.unreadCount = -1;
            filter.alwaysShow = new ArrayList<>();
        }

        // [mod] 替换：清空后只放本次 ids（去重）
        if (filter.alwaysShow == null) {
            filter.alwaysShow = new ArrayList<>();
        }
        filter.alwaysShow.clear();
        Set<Long> seen = new HashSet<>();
        for (Long id : ids) {
            if (id == null || seen.contains(id)) continue;
            seen.add(id);
            filter.alwaysShow.add(id);
        }

        // [mod] save to server
        TLMethod_messages_updateDialogFilter req = new TLMethod_messages_updateDialogFilter();
        req.id = filter.id;
        TLGen_DialogFilter_dialogFilter tlFilter = new TLGen_DialogFilter_dialogFilter();
        tlFilter.id = filter.id;
        tlFilter.title = new TLRPC.TL_textWithEntities();
        tlFilter.title.text = filter.name;
        tlFilter.title.entities = new ArrayList<>();
        tlFilter.include_peers = new ArrayList<>();
        for (Long id : filter.alwaysShow) {
            TLGen_InputPeer peer = mc.getInputPeer(id);
            if (peer != null) {
                tlFilter.include_peers.add(peer);
            }
        }
        req.filter = tlFilter;

        ConnectionsManager.getInstance(account).sendRequest(req, (response, error) -> {
            // [mod] ignore callback result per spec
        });

        if (isNew) {
            mc.addFilter(filter, false);
        }
        mc.onFilterUpdate(filter);

        storage.saveDialogFilter(filter, false, true);
        nc.postNotificationName(NotificationCenter.dialogFiltersUpdated);
    }

    // [mod] summary flow
    private void startSummary() {
        try {
            saveSettings();
            if (!AiOrganizeConfig.isConfigured(this)) {
                statusText.setText("请先填写 apiKey 等设置");
                return;
            }
            String text = pendingSummaryText;
            if (TextUtils.isEmpty(text)) {
                statusText.setText("没有可总结的消息");
                return;
            }

            String system = "你是一个中文总结助手，用中文分点总结。";
            String user = "请总结以下内容，包含主要话题、重要信息、待办/链接，分点列出：\n" + text;

            startButton.setEnabled(false);
            startButton.setText("AI 总结中…");

            AiClient.chat(this, system, user, new AiClient.Callback() {
                @Override
                public void onSuccess(String result) {
                    if (isFinishing()) return;
                    runOnUiThread(() -> {
                        startButton.setEnabled(true);
                        startButton.setText("开始 AI 总结");
                        previewText.setText(result != null ? result : "");
                        statusText.setText("总结完成");
                    });
                }

                @Override
                public void onError(String error) {
                    if (isFinishing()) return;
                    runOnUiThread(() -> {
                        startButton.setEnabled(true);
                        startButton.setText("开始 AI 总结");
                        statusText.setText("AI 总结失败: " + error);
                    });
                }
            });
        } catch (Throwable t) {
            startButton.setEnabled(true);
            startButton.setText("开始 AI 总结");
            statusText.setText("异常: " + t.getMessage());
        }
    }

    // [mod] helpers
    private EditText addEditText(LinearLayout parent, String hint, int inputType) {
        EditText edit = new EditText(this);
        edit.setHint(hint);
        edit.setTextColor(Color.BLACK);
        edit.setHintTextColor(Color.GRAY);
        edit.setInputType(inputType);
        parent.addView(edit);
        return edit;
    }

    private Button addButton(LinearLayout parent, String text) {
        Button button = new Button(this);
        button.setText(text);
        button.setAllCaps(false);
        parent.addView(button);
        return button;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
