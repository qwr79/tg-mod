# 协作分工（所有 AI 助手必读）

仓库：qwr79/tg-mod，Telegram Pro（官方 Telegram Android 13.4.6 补丁版）。
先读 PROGRESS.md 了解现状，PATCH_PLAN.md 是补丁计划，REVIEW.md 是审查报告。

## 角色分工

- **力工（Muse）**：总负责人。唯一能推送 master、合并 PR、触发正式打包、
  下载和交付 APK 的人。所有改动合并前由力工过 diff。
- **DeepSeek**（经力工派活，aider 工具）：改代码主力，包括防撤回、闪照永久观看、
  解除禁止保存/转发这三块的维护。只在 `deepseek/*` 分支上改，
  不推 master、不合并、不自己触发打包；改完由力工核对后合并打包。
- **GPT / Codex**：只做三块之外的功能和界面改动，只在 `gpt/*` 分支上改并开 PR，
  不推 master、不自己合并。不要修改或删除防撤回、闪照、禁止保存相关代码。

## 硬规则

1. master 只能由力工推送。其他助手一律走自己的分支 + PR。
2. 同一时间只跑一轮正式打包，避免 Actions 并行抢缓存和冲突。
3. 不要把 api_hash、keystore 密码、任何 Secret 写进仓库。
   api_hash 由用户首次打开 app 时自己填写，不要改这个机制。
4. 包名保持 org.telegram.messenger.pro，签名配置不要改，
   保证新包能覆盖安装、保留数据。
5. 打包走 GitHub Actions（.github/workflows/build.yml，release、arm64），
   保留 ccache 和 Gradle build cache，不要动缓存 key 构成。
6. 改动前先看 PROGRESS.md 和最近提交，确认没有别人在做同一件事，
   已经有人做了就不要重复提交。
