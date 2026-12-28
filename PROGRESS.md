# Telegram Pro 修改进度（第二阶段：补丁 + 构建流水线）

日期：2026-12-27
基础：官方 Telegram Android 13.4.6，源码在 `Telegram/`（浅克隆，子模块未拉）。
显示名：**Telegram Pro**（用户定名）；包名 debug 后缀 `.beta`，与官方共存。
api_id：33994260 已写入 `BuildVars.java`；api_hash 是占位符 `REPLACE_WITH_API_HASH`，
构建时由 CI Secret 注入，未写入任何文件。
**状态：补丁已写完，未编译验证（本机无 Java/SDK），未登录账号，未 push。**

## 补丁清单（改动文件 / 原理）

所有补丁处都有 `// [mod]` 注释，可 `grep -rn "\[mod\]"` 定位、逐个回退。

### 1. 账号上限 16
- `messenger/UserConfig.java`：`MAX_ACCOUNT_DEFAULT_COUNT`/`MAX_ACCOUNT_COUNT` 3/4 → 16，
  `getMaxAccountCount()` 直接返回 16（非 Premium 也不扣减）。
- per-account 数组都按常量定长、数据库按 `account<N>/` 分目录，自动扩容。
- 未验证：16 号全登录的内存/连接、切换 UI 滚动、通知 ID、小组件。

### 2. 解除禁止保存/转发（本地保存/复制）
- `messenger/MessagesController.java`：`isChatNoForwards` / `isUserNoForwards(UserFull)`
  中央判定直接返回 false（覆盖私聊/群/频道大部分 UI 检查和截图限制）。
- `messenger/MessagesStorage.java` `putMessagesInternal`：入站消息入库前剥离
  `message.noforwards = false`，覆盖散落的消息级检查（含 FileLoader 存相册）。
- 边界：本地保存/复制/截图可以；官方转发接口仍会被服务器拒绝（按约定不做下载重传转发）。

### 3. 下载加速（Premium 档参数）
- `messenger/FileLoadOperation.java`：`updateParams` 恒用 512KB chunk + 8 并发请求；
  `updateDownloadByteBudget` 恒用 8 条下载连接 + 16MB 在途预算（官方非 Premium 是
  2 连接/2MB）。不超过 8 连接（native 池和数组按 8 定长）。
- 边界：服务器对非 Premium 限速封顶，效果锯齿式提速；流式播放/预加载分支未动。

### 4. 显示下载速度
- `ui/Cells/ChatMessageCell.java`：`onProgressDownload` 里用 ≥500ms 采样做指数滑动平均，
  进度文字后拼 `· X MB/s`；窄气泡退化为百分比+速度。
- 未做：PhotoViewer 里的下载进度不显示速度；上传速度不显示。

### 5. 闪照/TTL 永久观看（含语音/圆视频、加密私聊限时媒体）
- `putMessagesInternal` 入站剥离：`media.ttl_seconds = 0`（图片/视频/语音/圆视频的
  view-once 与限时）、`message.ttl = 0` + `destroyTime = 0`（加密私聊自毁计时）。
  出站消息不动，自己发闪照仍正常。
- `MessagesStorage.emptyMessagesMedia` 改为 no-op（`BuildVars.MOD_ANTI_DELETE` 开关）：
  这是 view-once 销毁的最终路径，兜底保护补丁前入库的消息和旧的待删任务。
- `ui/ChatActivity.java` / `ui/PhotoViewer.java`：去掉加密私聊/noforwards 的
  FLAG_SECURE（可截图；PhotoViewer 只保留付费媒体的 FLAG_SECURE）。
- 边界：只能保已下载到本地的；没点开没下载就被服务器过期的救不回。对方仍可能看到
  已查看回执；加密私聊截图仍可能触发系统截图检测给对方发通知（未改这条）。
  语音/圆视频与图片走同一 ttl_seconds 剥离，理论覆盖，未实测。

### 6. 防撤回（含加密私聊）— 已实现，未实测
标记持久化：`TLRPC.Message.deletedByPeer`（custom 字段）经
`MessageCustomParamsHelper` FLAG_17 存入 `custom_params`（messages_v2 + messages_topics），
`MessageObject.deletedByPeer` 构造时同步，`ChatMessageCell` 在时间前显示「已撤回 ·」。

普通私聊/群/频道：
- `MessagesController` 删除 update 的 UI 段：内存中入站消息只标记不移除，
  只对自己发的（其他设备删的）发 `messagesDeleted` 通知移除；
  通知栏里的该消息通知仍撤掉；发 `updateInterfaces` 刷新标记。
- `MessagesStorage.processPeerDeletedMessages(key, mids, deleteFiles)`（新增）：
  按 `messages_v2.out` 分区——入站（out=0 且非收藏夹）保留并写标记，
  自己发的和查不到的走原 `markMessagesAsDeletedInternal` 真删。
  update 路径和 push 删除路径（`deleteMessagesByPush`）都改走它。
- 自己在本机手动删、清空聊天、定时/快捷回复删除：走原路径，仍然有效。

加密私聊（secret chats）：
- 对方删除走解密后的 `TL_decryptedMessageActionDeleteMessages`（random_ids）→
  `SecretChatHelper.pendingEncMessagesToDelete` → `processPendingEncMessages`：
  内存中入站消息改为标记 `deletedByPeer`（自己发的仍隐藏）。
- `MessagesStorage.markMessagesAsDeletedByRandoms` 改为 LEFT JOIN 查 `out` 分区：
  入站保留+写标记，自己发的/查不到的走原删除（UI 通知、未读、删库、更新会话）。
- 对方 `FlushHistory`（清空加密私聊历史）：改为忽略，本地副本保留
  （`MOD_ANTI_DELETE` 开关控制）。自己主动删加密聊天/丢弃聊天不受影响。
- 加密私聊限时媒体/自毁：入站 ttl 已剥离（见第 5 条），`createTaskForSecretChat`
  查 `ttl > 0` 才会建自毁任务，剥离后不会建；自己发的自毁消息保持官方行为。

已知边界/卡点（诚实标注）：
- 只能保本地已收到并入库的消息；离线期间发了又删、从未加载的历史救不回。
- 媒体没下载完就被撤回：消息行保留，但文件引用可能失效，只剩缩略图/空壳
  （未做收到时预下载媒体）。
- 频道管理员自己发的帖子在其他设备删除：靠 `out` 区分，预期 out=1 真删，未实测。
- 频道 `updateChannelAvailableMessages`（历史下限）和普通聊天清空历史
  （clearHistory）未拦截，仍会删本地。
- 消息被编辑后重新入库可能覆盖 custom_params，标记可能丢失，未实测。
- 未读计数：保留消息不走删库的未读扣减，未读数保持，是否符合预期需实测。
- push 删除路径的内存 UI 仍先隐藏（存储层保留，重新进入聊天可见标记），未做 UI 分区。

### 7. 应用名与图标
- `res/values/strings.xml`：AppName/AppNameBeta → `Telegram Pro`
  （其他语言的 strings 未改，英文名在各语言下基本通用；如需全语言再批量改）。
- 图标：自绘蓝色渐变圆/圆角方 + 白色纸飞机（多边形手绘，非官方素材 1:1 复制），
  右下橙色 `PRO` 角标区分；自适应图标前景同样加 PRO 角标，背景改深一点的蓝色，
  去掉了 monochrome 纸飞机层。各密度 `ic_launcher*` / `icon_foreground*` 已替换。
  旧的备用图标（icon_2~icon_6 等应用内可选图标）未动，默认图标已区分。

### 8. 其他
- `BuildVars`：APP_ID=33994260，APP_HASH 占位符；`SUPPORTS_PASSKEYS/FPNV` 关
  （官方注释：只在官方 app id 上可用）；新增运行时开关 `MOD_ANTI_DELETE`。
- `TMessagesProj_App/build.gradle`：afat flavor 只编 `arm64-v8a`
  （构建插件写死了 flavor 名，不能随便加新 flavor）。

## 构建流水线

- workflow：`telegram-mod/.github/workflows/build.yml`，已同步一份到
  `Telegram/.github/workflows/build.yml`（push 源码仓库时直接生效）。
  内容：checkout 带子模块浅拉、JDK 17、sdkmanager 装 SDK36/build-tools 36.0.0/
  NDK 27.2.12479018/CMake 3.22.1、Gradle 缓存、Secret 注入 api_hash 和 keystore、
  `./gradlew :TMessagesProj_App:assembleAfatDebug`、APK artifact（保留 14 天）。
- 需要的 Secrets：`TG_API_HASH`（必填）、`KEYSTORE_BASE64`/`KEYSTORE_PASSWORD`/
  `KEY_ALIAS`/`KEY_PASSWORD`（强烈建议；不填则用仓库 dummy keystore 只能首测，
  换签名重装会丢本地防撤回数据。keystore 生成命令写在 workflow 注释里，
  生成后务必备份）。
- 本地编译评估：需装 JDK17 + SDK36 + NDK + CMake（数 GB）并拉 28 个子模块；
  本机约 7.8GB 内存，`gradle.properties` 默认 `-Xmx8g` 已超整机，NDK 并行编译
  ffmpeg/boringssl/webrtc 极易 OOM。降配尝试法：`-Xmx3g`、
  `org.gradle.parallel=false`、`--max-workers=2`、加 swap，只编 arm64 debug，
  预计数小时且仍可能中途失败。不推荐，Actions（4 核/16GB）是主路线。
- 推送：google-services.json 是仓库 dummy，FCM 推送大概率不正常（后台通知延迟）。
  要正常推送需自己的 Firebase 项目；先无推送试用也可以。

## 还缺什么（下一步前置）

1. GitHub 仓库 + 登录授权：用谁的账号、私有还是公开（公开则补丁代码公开，
   机密绝不能提交；私有有 Actions 免费额度）。本机 gh 未登录，未 push。
2. api_hash：由用户安全填入仓库 Secret `TG_API_HASH`（不发聊天明文）。
3. 固定签名 keystore：生成一次、备份、填入 Secrets（或先 dummy 首测）。
4. 测试小号（先别登主号）+ 配合发送/撤回/闪照的另一个号；测 16 账号需多个号。

## 实机测试清单（出包后逐项过）

- [ ] 装机（与官方共存）、小号登录、收发消息、通知是否到达
- [ ] 防撤回：私聊/群/频道对方撤回文字/图片/文件 → 保留+「已撤回」标记；
      重启 App 后标记还在；自己在另一设备删自己的 → 正常消失；
      本机手动删保留消息 → 能删掉
- [ ] 加密私聊：对方撤回文字/媒体 → 保留+标记；对方清空历史 → 本地还在；
      限时媒体到期后仍可看/保存；截图是否通知对方
- [ ] 闪照：普通私聊 view-once 照片/视频/语音/圆视频 → 反复看、可保存到相册；
      限时（10 秒）媒体到期后仍在
- [ ] 禁止保存的群/频道/私聊：保存图片/视频/文件、复制文字、截图
- [ ] 下载大文件：速度显示是否出现且合理；与官方版同文件对比耗时（非 Premium）
- [ ] 加账号到第 5 个、第 16 个：切换、通知、重启、内存占用
- [ ] 未读数、会话列表最后一条在对方撤回后是否正常

## 第三阶段构建记录（2026-12-27）

- 公开 fork：https://github.com/qwr79/tg-mod （官方 DrKLO/Telegram 的 fork，
  只推补丁提交，未改可见性，未设置任何 Secrets）。
- 设计变更（用户要求）：api_hash 不打包进 APK、不走 GitHub Secret 注入。
  改为首次启动在登录前弹出填写页 `ApiHashActivity`：api_id 可编辑（默认
  33994260），api_hash 校验 32 位十六进制，存入私有 SharedPreferences
  （`apiCredentials`），保存后重启进程进登录；没填不许进登录
  （`LaunchActivity` 拦截 + `postInitApplication` 守卫，ConnectionsManager
  初始化前在 `ApplicationLoader.onCreate` 读出赋值 `BuildVars.APP_ID/APP_HASH`）。
  BuildVars 里是全零 dummy hash，workflow 已去掉 TG_API_HASH 注入。
  改 hash 的入口：暂未加设置页入口；需要改时清除应用数据后重新填写
  （已有会话与 api_id 绑定，本来就要清数据重新登录，填写页文案已提示）。
- 第 1 轮构建（补丁版，dummy hash）：run 52023752671
  https://github.com/qwr79/tg-mod/actions/runs/52023752671
  结果 success，耗时 56m37s，无编译错误需修。
- 第 2 轮构建（带填写页）：run 52030091178，见下方最终记录。
- 第 2 轮构建结果：success，耗时 45m6s，run
  https://github.com/qwr79/tg-mod/actions/runs/52030091178
  artifact `telegram-pro-arm64-debug` 约 73 MB（73,040,855 bytes）。
  本地下载 artifact 时被出站权限审批拦住（productionresultssa32.blob.core.windows.net
  待用户批准），APK 尚未落到本地核对包名；批准后可
  `gh run download 52030091178 -R qwr79/tg-mod -n telegram-pro-arm64-debug`
  下载到 `telegram-mod/` 再用 aapt/unzip 核对（预期包名 org.telegram.messenger.beta）。
  两轮均无编译错误需修。APK 内只有全零 dummy hash，首次启动填真 hash 后才能登录。

## 2026-12-27 包名 .pro + 13 条真 bug 修复 + 缓存提速

- 包名：debug applicationIdSuffix `.beta` -> `.pro`（org.telegram.messenger.pro），
  与已装 11.9.1 beta 版共存；google-services dummy、BuildVars.isBetaApp、workflow 文案同步，
  provider authority 用 ${applicationId} 自动跟随。提交 6c940fc，run 52070245127 成功 1h6m22s，
  APK apk/TelegramPro-13.4.6-arm64-pro.apk（76,951,071 bytes，lib/arm64-v8a 4 个 .so）。
- REVIEW.md 13 条真 bug 全修（误报未动），与缓存改造同轮推送构建，细节见最终报告。
- 缓存：ccache-action（2G，key 含 CMakeLists/.gitmodules）+ CMake compiler launcher
  （仅 CI 环境变量开启）+ Gradle --build-cache（build-cache 目录在已缓存的 ~/.gradle/caches 内）
  + cache key 补 gradle.properties/settings.gradle + keystore secrets 一致性校验。
  未缓存 .cxx 中间产物：ninja 按 mtime 判断，恢复后源码时间更新会全量重编，且体积大易脏。
- 修复+缓存轮：提交 5102657，run 52078980545 成功 43m38s（ccache 冷缓存首轮：
  6515 次编译调用 0 命中，填充 1.3GB/2G；下一轮原生编译应大部命中，
  但 -flto=full 链接和 Java/dex 不走 ccache，预期明显缩短但不会到几分钟）。
  新 APK apk/TelegramPro-13.4.6-arm64-pro-fixed.apk（76,951,985 bytes）。

## 2026-12-27 改 release 包构建（用户反馈 debug 包卡）

- 原因：此前一直是 assembleAfatDebug（debuggable/jniDebuggable、DEBUG_VERSION=true、
  无 R8、native 未优化），运行明显卡顿。
- 改动（提交 4fc5cf9）：TMessagesProj_App release buildType 加 applicationIdSuffix ".pro"
  （包名保持 org.telegram.messenger.pro）；workflow 两份同步改 assembleAfatRelease，
  artifact 改名 telegram-pro-arm64-release，路径 afat/release。功能代码未动，无需 R8 keep 规则
  （ApiHashActivity 在 manifest 声明、补丁无反射/类名依赖，官方 proguard-rules.pro 已覆盖）。
- 库 release：DEBUG_VERSION/DEBUG_PRIVATE_VERSION=false，manifest 用 config/release 版；
  isBetaApp 按包名判定仍为 true。versionCode 与 afat debug 相同（插件按 flavor 加位），
  signingConfig debug/release 同指 dummy release.keystore，同包名同签名同版本，
  release 包可覆盖安装 debug 包保留数据（登录态/api_hash/防撤回本地数据都在应用私有目录）。
- 构建：run 52088807394 成功 1h12m15s。ccache 0 命中（6515 次全 miss）：release native
  编译参数与 debug 不同，debug 缓存用不上；缓存已满 2.0/2.0GB、cleanups 47，
  下一轮 release 应有命中但 debug/release 条目互相挤占，建议后续把 max-size 提到 4G。
- APK：apk/TelegramPro-13.4.6-arm64-pro-release.apk，45,512,503 bytes（debug 修复版
  76,951,985，R8+shrinkResources 后小约 41%），lib/arm64-v8a 4 个 .so，
  manifest 包名 org.telegram.messenger.pro、无 debuggable，
  sha256 4fca69b87981010b72a19b48f746f5402538886231e64b3f44de7da69c4a6fec。
  仍是 dummy keystore 首测包，实机流畅度待用户覆盖安装验证。
- 后续优化（GPT 评论分析，提交 f5bfc45，[skip ci] 未触发构建）：库模块此前无
  abiFilters，CMake 白编 armeabi-v7a/x86/x86_64 约 44 分钟；已给 TMessagesProj
  defaultConfig 加 ndk abiFilters arm64-v8a（tmessages.49+twidget 一并），
  ccache max-size 2G->4G。下次计划内打包实测只剩 arm64 CMake 任务、命中率与总时长。
  已在 4fc5cf9 评论下回复 GPT（commitcomment-217407340）。
  签名证书 SHA-256 指纹 a08d7dc3...29ab，debug/release 一致。

## 2026-12-27 启动优化合并打包（PR #1，GPT）

- 用户批准合并 PR #1（gpt/startup-opt，审查通过：loadConfig 全保留、网络广播挡重型
  单例仅 FileLoader 残留、当前账号必初始化、0 号槽逻辑等价、后台预热线程安全、
  无范围外改动、未动防撤回/闪照/禁止保存、未改包名签名）。
  合并方式 merge commit 0a0ca1f（保留 GPT 提交 5f33668），master 含 f5bfc45
  abiFilters arm64 + ccache 4G。
- 构建：合并推送自动触发 run 52102534821，成功，总时长 21m45s
  （上轮 release 1h12m15s，省约 50 分钟）；Gradle BUILD SUCCESSFUL in 17m15s，
  366 tasks 中 176 from cache。CMake 只剩 arm64（编译调用 1630 次，约为四架构
  6515 的四分之一，日志无 armeabi-v7a/x86 任务）。
- ccache 本轮仍 0/1630 命中：缓存已恢复（1.86GB），但 abiFilters 改动改变了
  native 编译命令/路径，旧条目对不上；本轮新条目已保存（2.2/4.0GB），
  下一轮同配置应开始命中，待实测。
- APK：apk/TelegramPro-13.4.6-arm64-pro-startup.apk，45,515,004 bytes，
  包名 org.telegram.messenger.pro，lib/arm64-v8a 4 个 .so，
  签名证书指纹 a08d7dc3...29ab 与现版一致，可覆盖安装保留数据，
  sha256 c555bb174f46cd022ff3a19b79e21485ef3800f94852a932af4ef5cc15efe7ef。
- 待真机验证：冷启动速度、切号（后台预热未完成时）、通知冷启到非当前账号、
  首帧后延后任务是否二次卡顿。

## 2026-12-27 启动优化版闪退（待 GPT 修复）

- 用户覆盖安装启动优化版（run 52102534821）后一打开闪退；上一版 release
  （run 52088807394）能正常打开。暂无 logcat 堆栈。
- 已审查 PR #1 diff，最可能原因：后台 globalQueue 线程构造次要账号
  MessagesController/ConnectionsManager（历史主线程构造，含 UI 注册/同步通知/
  native_init；构造器尾部 UI lambda 调 getMessagesController() 时单例尚未发布，
  UI 可能堵构造锁）；其次首帧任务队列无异常隔离，任一延后任务抛异常即崩。
  getInstanceIfCreated 空指针、getDialogs 改动已排除/低概率。
- 已在 PR #1 评论报告 GPT 并要求修复 PR（issuecomment-8119838311，署名力工）：
  次要账号改主线程分帧预热或证明后台构造安全、首帧任务异常隔离。
  未推 master、未触发打包、未改 GPT 代码。
- 用户回滚建议：覆盖装回上一版 release APK
  （apk/TelegramPro-13.4.6-arm64-pro-release.apk，同包名同签名同 versionCode，
  数据保留），不要卸载、不要清数据。

## 2026-12-27 启动闪退修复合并打包（PR #2，GPT）

- PR #1 启动优化版单账号打开闪退，用户回滚上一版 release 正常（数据保留）。
  根因未真正定位（无堆栈证据），GPT PR #2 gpt/startup-recovery 按回退处理：
  撤掉首帧延后/后台预热/Premium 回调延后/getDialogs 优化，恢复旧初始化顺序；
  保留跳过空槽（needsStartup=0号/选中/已登录，loadConfig 全槽位保留，
  当前账号必初始化，网络广播 ConnectionsManager 改 getInstanceIfCreated，
  FileLoader 仍遍历全槽位为性能残留）；新增异常记录机制：崩溃时只存异常类名+
  最多 32 帧类名/方法名/行号到应用私有免备份目录，不吞异常、不存消息内容、
  本地显示不上传，下次启动先显示错误页。审查通过，用户 20:17 CST 批准合并打包。
- 合并：merge commit ba5890c（保留 GPT 提交 9f71e94），合并推送自动触发打包。
- 构建：run 52107260283 成功，总时长 25m13s（job 25m10s；上轮 PR #1 为 21m45s，
  本轮 Java 改动多、runner 波动）。Gradle BUILD SUCCESSFUL in 20m58s，
  366 tasks 中 170 from cache。CMake 只剩 arm64（buildCMakeRelWithDebInfo[arm64-v8a]
  唯一，native 编译调用 1630 次）。
- ccache 本轮仍 0/1630 命中：缓存已恢复（上轮保存的 2.2GB 条目，key 相同），
  但全部 miss，缓存涨到 2.4/4.0GB。疑似 ccache 默认 compiler_check=mtime，
  每轮新装 NDK 的 clang mtime 变化导致全部失效；后续可试
  CCACHE_COMPILERCHECK=content 或 %compiler% -v，待下次改 workflow 时验证，
  本轮未改构建配置。
- APK：apk/TelegramPro-13.4.6-arm64-pro-recovery.apk，45,512,039 bytes，
  包名 org.telegram.messenger.pro，versionName 13.4.6，lib/arm64-v8a 4 个 .so，
  签名证书指纹 a08d7dc3...29ab 与 release/startup 版完全一致（CERT.RSA 提取比对），
  可覆盖安装保留数据，sha256 b77be2cdab3abf851db64ba0623ff9cda1bc21723452809c6bf50ab966a93f91。
- 待真机验证：单账号冷启动 3 次、切号、通知冷启、网络切换；
  若仍闪退先截图错误页（堆栈为 R8 混淆名，需对照 mapping）再回滚上一版 release。

## 2026-12-27 PR #2 修复版仍闪退（无错误页）

- 用户覆盖安装 recovery 版后单账号打开仍闪退，无任何错误页提示；
  已回滚上一版 release 正常。
- 缩小范围：ba5890c 与 f5bfc45 diff 只剩 7 文件（needsStartup 跳过空槽、
  getInstanceIfCreated、异常记录+错误页、LaunchActivity 提前跳转）；
  三版 APK 原生 .so 哈希完全一致，abiFilters/native 库排除。
- 无提示推断：崩溃不在 Java 未捕获异常路径（native/ANR/OOM/StackOverflow），
  或发生在 StartupCrashReport.install 之前，或 previous==null 未安装。
  最可疑保留改动仍是跳过空槽（空槽控制器不预初始化被启动路径假设）。
- 已在 PR #2 评论通知 GPT（署名力工）：优先完全回退 f5bfc45 初始化逻辑、
  只保留异常记录做二分，并把处理器注册提前到 onCreate 最开头、
  previous==null 也安装。等 GPT 新 PR，审查后用户批准再合并打包。

## 2026-12-27 启动基线定位版合并打包（PR #3，GPT）

- PR #2 recovery 版单账号仍闪退且无错误页，用户回滚上一版 release 正常。
  GPT PR #3 gpt/startup-baseline 做二分定位：完整恢复 f5bfc45 初始化逻辑
  （跳过空槽 needsStartup、getInstanceIfCreated 撤净，16 槽位全量初始化），
  异常记录注册提前到 ApplicationLoader.onCreate 首句且 previous==null 也安装；
  新增系统退出记录只读 reason/进程名/时间/状态码，不读 description/trace，
  本地显示不上传。审查通过，用户 20:56 CST 批准合并打包。
- 合并：merge commit 2f65f5d（保留 GPT 提交 991225c），合并推送自动触发打包，
  未重复触发。
- 构建：run 52111858090 成功，总时长约 25m40s（job 25m37s）。
  Gradle BUILD SUCCESSFUL in 22m5s，366 tasks 中 170 from cache。
  CMake 只剩 arm64（buildCMakeRelWithDebInfo[arm64-v8a] 唯一，
  native 编译调用 1630 次，无 armeabi-v7a/x86/x86_64 任务）。
- ccache 本轮仍 0/1630 命中：缓存恢复成功，日志确认 compiler_check=mtime，
  workflow 未含 CCACHE_COMPILERCHECK=content，本轮按计划不改配置只记录；
  缓存涨到 2.6/4.0GB。后续改 workflow 时试 content 校验再实测。
- APK：apk/TelegramPro-13.4.6-arm64-pro-baseline.apk，45,511,389 bytes，
  包名 org.telegram.messenger.pro，lib/arm64-v8a 4 个 .so，
  签名证书指纹 a08d7dc3...29ab 与 release/recovery 版完全一致，
  可覆盖安装保留数据，
  sha256 b7922d52a8f733122d6808a0dff10237bab1e1e8417a30b52d5a7257947098da。
- 原生槽位冲突待独立修复：Java MAX_ACCOUNT_COUNT=16，但原生层上限 5
  （Defines.h），第 5 个以上账号共用同一原生连接实例且有越界风险；
  修复前用户不要登录第 6 个以上账号。此风险正常版亦存在，
  不解释 PR #1/#2 单账号闪退，但多账号启动优化前须先修原生层。
- 待真机验证：单账号冷启动 3 次、网络切换；若仍闪退，
  再次打开截图错误页（Java 堆栈为 R8 混淆名，或系统退出 reason/状态码）
  再回滚上一版 release。若不崩，问题在跳过空槽/广播时序，
  后续启动优化换窄范围方案。

## 2026-12-27 PR #3 定位版真机错误页（新证据，待 GPT 判断）

- 用户覆盖安装定位版（2f65f5d，run 52111858090）后打开出现错误页截图：
  「上次运行时应用意外退出」「Android 系统记录：应用崩溃，未取得 Java 堆栈」，
  底部「重新打开应用」。不确定是首次打开显示的记录，还是定位版崩后重开显示；
  待用户确认点「重新打开应用」能否正常进入。
- 文案映射核对（StartupCrashReport.lastExit）：该句只对应
  ApplicationExitInfo.REASON_CRASH（主进程 Java 未捕获异常）；native 崩溃显示
  「原生代码崩溃，状态码 X」，ANR 显示「应用无响应（ANR）」，低内存/信号杀等
  其他 reason 不显示。故不是 native 信号、ANR 或系统杀进程。
- 无堆栈含义：take() 先读本地 last-java-crash，有文件显示堆栈不查系统记录；
  显示系统记录说明处理器未成功落盘。可能：崩溃在 install() 完成前
  （Provider/Application 静态初始化/attachBaseContext）、写文件失败被吞
  （OOM/StackOverflow）、install 提前返回 pending 为空、或三方库替换默认
  异常处理器未链式调用（仓库内仅 BuildVars 静态块一处且链式、仅 LOGS_ENABLED）。
- 时间过滤：lastExit 要求 exit 时间晚于 lastUpdateTime，覆盖安装刷新
  lastUpdateTime，上一版 recovery 崩溃应被过滤；记录大概率为定位版安装后
  主进程崩溃，不排除安装后后台主进程启动先崩、用户首次打开即见错误页。
- 机制缺陷：系统退出记录无已读标记，checked 只防同进程重复跳转；退出错误页
  后冷启动会重复显示同一条记录，直到更新退出记录覆盖，易误判为每次都崩。
  点「重新打开应用」走同进程 checked=true 可正常进入（待用户验证）。
- 若定位版仍崩，嫌疑排序：异常记录机制本身/take 跳转路径 > 前两版数据状态
  （回滚正常版能用，概率低）> 原生槽位反复 init（正常版同样全槽位初始化）。
- 已在 PR #3 评论报告 GPT（issuecomment-8121464106，署名力工），附上述分析，
  要求判断并提下一步修复 PR（gpt 分支，不推 master 不自合并不打包）；
  特别问：status/description/trace 的隐私边界内可用信息、启动阶段打点定位、
  系统退出已读水位、处理器落盘可靠性与 install 提前。

## 2026-12-27 DeepSeek 启动闪退修复（用户改交 DS，力工审查打包）

- 用户 21:30 CST 决定改交 DeepSeek，GPT 已在 PR #3 评论告知不用再提修复 PR
  （issuecomment-8121540392），无 GPT 新 PR。
- DeepSeek 结论：根因未确凿。PR #1 无异常记录也闪退、PR #2/#3 有记录仍闪退，
  三版差异交集为空，静态定位证据不足；本轮交付可诊断机制。
- 第一轮 aider 因整文件重写 LaunchActivity（9574 行）被力工中止（未落盘）；
  第二轮只改 StartupCrashReport/ApplicationLoader/CrashReportActivity 三文件
  （提交 31fbd4e），审查发现 writeUTF 调在 FileOutputStream 上的编译错误，
  退回 DS 修复（a8c44e5：DataOutputStream 包裹、帧上限 7000 保阶段名）；
  LaunchActivity 阶段打点由力工审查时最小补上（6a8e860，4 行）。
- 修复内容：异常记录注册提前到 attachBaseContext（super 之后），全程
  try/catch(Throwable) 兜底；install 先读上次进程 startup-stage 存
  previousStage 再覆盖；崩溃报告附当前 lastStage，tmp+fsync+rename 原子
  落盘，失败降级只写异常类名纯文本；系统退出记录加 shown-exit 已读水位
  （同时间戳只显示一次），文案附 previousStage；阶段打点覆盖
  attachBaseContext/app_onCreate_begin/end/postInitApplication_begin/end/
  launchActivity_onCreate/redirect/setContentView/first_frame。
  未动防撤回/闪照/禁止保存、包名、签名、构建配置，隐私边界不变。
- 合并：deepseek/startup-fix 合入 master（ff2fc55）。首轮构建 run
  52117773829 失败 15m39s：lambda 捕获非 effectively final 的 report
  编译错误，力工修 finalReport（cb8ab3b）后重跑。
- 构建：run 52119703012 成功，总时长 21m24s，Gradle BUILD SUCCESSFUL
  in 17m10s，366 tasks 中 170 from cache；CMake 只剩 arm64
  （buildCMakeRelWithDebInfo[arm64-v8a]，1630 次编译调用）；
  ccache 仍 0/1630 命中，缓存 3.1/4.0GB（compiler_check=mtime 问题未改）。
- APK：apk/TelegramPro-13.4.6-arm64-pro-dsfix.apk，45,515,663 bytes，
  包名 org.telegram.messenger.pro，lib/arm64-v8a 4 个 .so，
  签名证书指纹 a08d7dc3...29ab 与现版一致，可覆盖安装保留数据，
  sha256 7dffe76a4bed6deffc88b64ed885dade7c863ee1cf56668dc932962538d7a49b。
- 待真机验证：单账号冷启动；若仍闪退，再次打开截图错误页——应显示
  Java 堆栈（类名/方法名/行号，R8 混淆名）或系统记录，及
  「最后到达阶段」；同一条退出记录不应重复显示。

## 2026-12-27 dsfix 错误页堆栈 + DeepSeek ICCE 诊断增强（dsfix2）

- 用户装 dsfix 后错误页截图：IncompatibleClassChangeError，5 帧
  （Handler.handleCallback/dispatchMessage/Looper.loopOnce/loop/wj3.run L87），
  无「最后到达阶段」行。dsfix format() 必带阶段行、旧版 PR#2/#3 format()
  无阶段行，故该报告大概率是旧版遗留 last-java-crash 被 dsfix 首次 take()
  读出，dsfix 本体是否仍崩未知；点「重新打开应用」结果待确认。
- 取证：run 52119703012 无 mapping artifact（此前 workflow 未上传）。
  dex 解析确认 wj3 = DispatchQueue2（Thread 子类，handler/lock/pending/
  latch/priority 字段，run 调 Looper.loop），崩溃在某 DispatchQueue2 队列
  线程执行 Runnable 时，应用帧被 R8 内联进 Handler.handleCallback；
  能用版 release 的 wj3 同样是 DispatchQueue2。androguard 扫描 dsfix 与
  能用版全部 dex：无 invokeinterface 调类/invokevirtual 调接口不一致；
  R8/proguard/gradle 配置与 f5bfc45 零差异。根因未确凿：旧版 format()
  丢弃异常 message（ICCE message 通常写明期望接口/类与实际类型）与
  线程名（区分哪个队列），关键证据缺失。
- DeepSeek（deepseek/icce-fix）：第一轮 aider 整文件输出流停滞被力工终止
  （未落盘）；第二轮提交 d13990a：报告记录线程名、完整 cause 链
  （外层到内层最多 6 层）、每层 message 脱敏（去 /storage/ /data/ 等
  路径片段，限长 500）+ 最多 16 帧，总长 clamp 8000，阶段行保留。
  第三轮 proguard/workflow 编辑未落盘，力工审查时最小补上（e8b3e3a）：
  proguard 定向 keep StartupCrashReport/CrashReportActivity（不 keep
  DispatchQueue/DispatchQueue2，避免掩盖根因）；workflow 上传 mapping
  artifact（仓库公开，mapping 公开可接受，仅混淆映射无密钥）。
  审查通过，未动防撤回/闪照/禁止保存、包名、签名。
- 合并 master d8eec22，构建 run 52127675233 成功，总时长约 26m35s
  （Gradle 21m36s，366 tasks 170 from cache；ccache 仍 0/1630）。
  mapping 上传路径写错（afat/release 不存在，warn 未阻断），已改
  outputs/mapping/**/mapping.txt glob，[skip ci] 推送，下轮构建生效。
- APK：apk/TelegramPro-13.4.6-arm64-pro-dsfix2.apk，45,515,361 bytes，
  包名 org.telegram.messenger.pro，lib/arm64-v8a 4 个 .so，签名证书
  SHA-256 指纹 a08d7dc3...29ab 与能用版一致，StartupCrashReport 已按
  keep 规则未混淆，sha256 a02f4c4e8e439e4de02691136e861e0eeb635ccf8a5a53f63a7839eb39939dae。
- 待真机验证：覆盖安装冷启动；若错误页再现，截图须含线程名、ICCE
  message、cause 链与最后到达阶段——据此定位具体类/方法与队列；
  若能正常进入，说明 dsfix 本体可能本就没崩（旧报告误报）。

## 2026-12-27 dsfix2 原生 SIGSEGV + DeepSeek 原生 16 槽修复（dsfix3）

- 用户装 dsfix2 后错误页：Android 系统记录原生代码崩溃状态码 11
  （SIGSEGV），最后到达阶段 launchActivity_first_frame。首帧后原生段错误，
  与已知原生槽位冲突吻合：Java 16 槽全槽位初始化，原生上限 5，
  4-15 槽映射同一 instance4，init 无防护反复 pthread_create 网络线程 +
  loadConfig 覆盖，多线程同时 select 同一实例竞态；jniEnv 仅 5 项而
  回调按原始编号访问越界。能用版同样全槽位初始化却正常，属竞态概率差异，
  根因判断为该冲突（证据链完整，真机验证待 dsfix3）。
- DeepSeek（deepseek/native16-fix，diff 格式）：Defines.h 原生
  MAX_ACCOUNT_COUNT 5->16（jniEnv 随宏扩容）；getInstance 0-15 每槽
  独立 static 实例；init 加 initialized 标志 + mutex 幂等防护，重复
  init 直接返回，不再重复建线程/loadConfig。力工审查补越界钳制
  （<0->0，>=16->15，default 与 case15 共用 instance15，避免 DS 原稿
  default 另建同号实例），并顺手 workflow 加 CCACHE_COMPILERCHECK=content
  （构建配置改动已申报）。未动防撤回/闪照/禁止保存、包名、签名。
- 合并 master 00d62ae，构建 run 52133713886 成功，总时长 32m14s
  （原生头文件改动触发较多重编译）；ccache 仍 0/1630 命中（改校验模式
  本轮旧条目失效，下轮验证），缓存 3.5/4.0GB。mapping artifact 本轮
  确认上传（telegram-pro-mapping 18,674,129 bytes）。
- APK：apk/TelegramPro-13.4.6-arm64-pro-dsfix3.apk，45,515,530 bytes，
  包名 org.telegram.messenger.pro，仅 arm64 4 个 .so，签名证书
  SHA-256 指纹 a08d7dc3...29ab 与现版一致，
  sha256 96f2475d10a71809e00c717ac9a1dd8d6fce8e81d65ea11bb4f9b7e23d14ee75。
- 待真机验证：覆盖安装单账号连续冷启动 3 次、切网络/VPN、切号；
  若仍闪退截图错误页（阶段+状态码）；正常后可逐步登录多账号验证
  16 槽（原生已扩容，仍建议小号先行）。

## 2026-12-28 dsfix3 真机验证通过
- 用户 2026-12-28 00:42 CST 确认 dsfix3（原生 MAX_ACCOUNT_COUNT 5→16、每槽独立实例、init 幂等防护）覆盖安装后不再闪退。根因确认：原生槽位冲突竞态 SIGSEGV。
- 后续待办：启动优化窄范围重引入（跳过空槽需在原生修复后重新评估）、六功能真机测试、固定签名 keystore+Secrets、ccache content 校验命中验证。

## 2026-12-29 AI 整理群组 + 官方图标/名称（aiorganize）
- 用户指令：AI 整理群组两个都要（自动分类进文件夹 + AI 总结群聊），DeepSeek 写力工审查打包；图标恢复官方原版去 PRO 角标，应用名改回 Telegram（包名 org.telegram.messenger.pro 不变）。
- DeepSeek（deepseek/ai-organize）：第一轮三文件流式停滞终止，拆小后落盘 AiOrganizeConfig（aiOrganize 私有 prefs，默认 base https://jiuguan.eu.cc/v1、model deepseek-v4.1-flash-1214，key 只存本机不打印）+ AiClient（HttpURLConnection OpenAI 兼容，超时15/90s，错误不含 key）+ AiOrganizeActivity 557 行（设置区、分类预览确认后建/更新 DialogFilter 并同步服务器、总结可复制）。审查修 import/签名、DialogFilter 类型；力工挂入口：manifest 注册、设置页「AI 整理群组」、群聊菜单「AI 总结」（最近100条文本上限12000字）。
- 图标 38 文件 + strings AppName/AppNameBeta=Telegram 一并合并（66af7a8），未 revert。
- 合并 master a23cf9c，构建 run 52352303525 成功 11m31s（明显快于此前 21-32m，缓存生效迹象），mapping artifact 已上传。
- APK：apk/TelegramPro-13.4.6-arm64-pro-aiorganize.apk，45,595,006 bytes，仅 arm64 4 个 .so，签名证书 SHA-256 a08d7dc3...29ab 与 dsfix3 一致可覆盖安装，sha256 51e32623f017c5a61872cec4fbc419479e25019251c9d42faba15f9e424531f1。
- 待真机验证：填 key、分类预览确认建文件夹、群聊 AI 总结、无 key/网络失败提示、桌面图标与名称变官方版（可能需重启桌面刷新）。

## 2026-12-29 AI 分类改进（aiorganize2）
- 用户反馈首版分类不好/类别不够细：截图「角色卡AI软件」混入 Muse 助力通知、muse助力群、禁忌之匣、LSP、糖心评论区、Aurora、浅秋分享社、科技圈 Lynx 等无关群。根因：只发群名+类型、最多8类。
- DeepSeek（deepseek/ai-organize2，四小步）+力工审查补清空旧预览：AiOrganizeConfig 加 categories 自定义类别配置；MessagesStorage 新增 getRecentDialogTexts 只读批量取每群最近文本（storageQueue 内查 messages_v2，单群异常隔离，UI 线程回调）；分类带每群最近5条文本（每条截80字、每群总长截240、只发文本），每批50群串行请求，status 显示批次，单批失败停止提示已完成批数，单批解析失败忽略后未分配统一归「其他」；提示词最多12类、按用途主题细分、近义合并、不硬塞大类、拿不准放其他，跨批提示已用类别优先复用且总数≤12；自定义类别输入框（逗号分隔，存本机），填了只能用这些+其他，不在集合的归其他；预览可调（每群类别按钮弹窗改类别/移出，空类别保留供选择）；确认按调整结果应用，同名文件夹 alwaysShow 替换为本次结果（清旧错分），空类别不建，本次未出现的旧类别文件夹不自动删除、状态文案提示手动删。key 只存本机不进日志。未动防撤回/闪照/禁止保存、包名、签名、原生修复、图标改名。
- 合并 master 7624e78，构建 run 52360985313 成功 11m49s。
- APK：apk/TelegramPro-13.4.6-arm64-pro-aiorganize2.apk，45,602,428 bytes，包名 org.telegram.messenger.pro，仅 arm64 4 个 .so，签名证书 SHA-256 a08d7dc3...29ab 与 aiorganize 版一致可覆盖安装，sha256 1bcbaaa6009ca72a97342673b706ed61a189070d27351f4a0daa6ae2f21788e1。
- 待真机验证：重新分类看类别细度与准确率、预览改类别/移出、自定义类别、确认后同名文件夹替换清错分、旧类别文件夹手动删除提示。
