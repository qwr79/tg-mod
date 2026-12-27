# Telegram Android 官方源码自用修改 — 第一阶段摸底与补丁计划

日期：2026-12-27
阶段：只摸底、写计划。未改任何源码，未打包，未登录任何账号，未记录 api_hash。

## 0. 已确认的输入

- 基础：官方 Telegram Android 源码从零改，不以 AyuGram/exteraGram 为底（可参考其公开实现思路）。
- api_id：`33994260`。api_hash 到构建阶段由用户安全提供，不进聊天、不进仓库、不写进本文件。
- “全部群组个人群组信息下载”已确认指：解除禁止保存/转发限制（私聊/群/频道媒体都能下载保存），**不是**批量下载整个群历史媒体。
- 功能清单：①防撤回 ②闪照（TTL/view-once）永久观看/保存 ③解除禁止保存/转发 ④显示下载速度 ⑤账号上限 16 个 ⑥下载加速。

## 1. 源码状态

- 位置：`~/workspace/telegram-mod/Telegram`
- 来源：`https://github.com/DrKLO/Telegram`，`git clone --depth 1`
- 版本：13.4.6 (7421)，提交 `4a0740dc2a41e53bbb563eee9dafdcf3999bb8d7`（2026-12-08）
- 体积：约 543 MB（浅克隆，**未拉子模块**）
- `.gitmodules` 共 28 个子模块（ffmpeg、boringssl、libvpx、dav1d、td、tgcalls、media 等），当前目录为空。构建前必须 `git submodule update --init --recursive --depth=1`（README 要求 `--recursive --shallow-submodules` 克隆），预计再增加数百 MB 到 1 GB 以上。

> 安全提示：克隆下来的代码在系统检查中被标记为“执行风险”内容。本阶段只做了纯文本阅读（grep/读文件），没有运行其中任何代码。**下一阶段真正编译（运行 Gradle/CMake/NDK 构建脚本）等于执行这份第三方代码，需要用户明确点头后才能做。**

## 2. 构建要求（出处）

| 项 | 要求 | 出处 |
|---|---|---|
| JDK | 17（source/targetCompatibility VERSION_17） | `TMessagesProj/build.gradle:152-153`、`TMessagesProj_App/build.gradle` compileOptions |
| Android Studio（官方建议） | 2025.1.4 | `README.md` Compilation Guide |
| compileSdk / targetSdk | 36 / 36，minSdk 23 | `TMessagesProj/build.gradle:130,159`；`TMessagesProj_App/build.gradle` defaultConfig |
| buildTools | 36.0.0 | `TMessagesProj/build.gradle:131` |
| NDK | 27.2.12479018 | `TMessagesProj/build.gradle:132`、README、Dockerfile |
| CMake | 3.22.1，`jni/CMakeLists.txt`，targets `tmessages.49`、`twidget` | `TMessagesProj/build.gradle` externalNativeBuild |
| Gradle | 9.9.2 | `gradle/wrapper/gradle-wrapper.properties` distributionUrl |
| Android Gradle Plugin | 9.5.2 | 根 `build.gradle:9` |
| Kotlin 插件 | 2.2.10 | 根 `build.gradle:13` |
| Gradle 内存 | `-Xmx8g -XX:MaxMetaspaceSize=1g`，parallel 开 | `gradle.properties:23` |
| api_id/hash 填写处 | `TMessagesProj/src/main/java/org/telegram/messenger/BuildVars.java:29-30`（仓库里是官方占位值，构建时替换为 33994260 + 用户提供的 hash） | BuildVars.java、README |
| 签名 | `TMessagesProj_App/build.gradle` signingConfigs 指向 `TMessagesProj/config/release.keystore` + gradle.properties 里的密码项；仓库自带的是 dummy keystore（README 明说），自用也应换自己的 | TMessagesProj_App/build.gradle、README |
| Firebase | `TMessagesProj/google-services.json` 仓库自带 dummy；要 FCM 推送正常需自己的 Firebase 项目（README 第 4 步） | README |
| ABI flavor | 只有 `bundleAfat` / `afat` 两个 flavor，都含 armeabi-v7a、arm64-v8a、x86、x86_64 四个 ABI | `TMessagesProj_App/build.gradle:118-140` |
| debug 包名 | debug buildType 带 `applicationIdSuffix ".beta"`，即 `org.telegram.messenger.beta`，可与官方版共存 | `TMessagesProj_App/build.gradle` buildTypes.debug |

README 对第三方的要求（自用也建议遵守）：用自己的 api_id、不要用 Telegram 名字和官方 logo、发布代码需遵守 GPL。建议改应用名/图标，避免和官方混淆。

## 3. 逐功能定位与最小补丁思路

路径前缀省略：`TMessagesProj/src/main/java/org/telegram/`，下文 `messenger/`、`ui/`、`tgnet/` 均在此之下。

### 3.1 防撤回（对方删除后本地保留并标记）— 难度：中高

关键点：

- 删除 update 入口：`messenger/MessagesController.java`
  - `TL_updateDeleteMessages` 处理约 17040 行（私聊/普通群，收集到 `deletedMessages` map，key=0）
  - `TL_updateDeleteChannelMessages` 约 17567 行（频道/超级群，key=-channel_id）
  - 最终分发约 19384 行：给内存中的 MessageObject 置 `obj.deleted = true` 并发 `NotificationCenter.messagesDeleted`；约 19504 行调用 `MessagesStorage.markMessagesAsDeleted(...)` 真删库、删文件，再 `updateDialogsWithDeletedMessages`。
  - 推送删除：`deleteMessagesByPush` 约 15781 行（同样置 deleted + 删库）。
  - 清空历史 `clearHistoryMessages` 约 19533 行、定时消息/快捷回复删除是另外几条支线（19517/19527 行），不应被防撤回拦截。
- 真删库：`messenger/MessagesStorage.java` `markMessagesAsDeletedInternal` 约 15467 行（从 `messages_v2` 删除、收集文件删除、更新未读计数等）；公开入口 `markMessagesAsDeleted` 约 16267/16406 行。
- 消息表：`messages_v2` 建表在 `MessagesStorage.java:562`，有 `custom_params BLOB` 列可借用存标记；或新建独立表 `anti_delete(mid, uid, deleted_date)`，避免动主表结构。
- 现有 `MessageObject.deleted`（`messenger/MessageObject.java:231`）是“正在被删除/隐藏”语义：`ui/Cells/ChatMessageCell.java` 多处在 deleted 时不画内容，`ui/ChatActivity.java:6029,6330` 据此处理可见性。**不能直接复用它做“已撤回”标记**，否则消息会被隐藏。需新增字段如 `deletedByPeer`，在 ChatMessageCell 时间区旁画“已撤回”小字。

最小补丁思路：

1. 在 MessagesController 收集 `deletedMessages` 后、删库前拦截：先查库区分自己发的（out=1，自己在其他设备删的应正常删）和对方发的（out=0，保留）。update 本身不告诉你是谁删的，必须查 `messages_v2.out`。
2. 对保留的消息：不调用 markMessagesAsDeleted，改为写 anti_delete 标记表（或 custom_params）；不发 messagesDeleted 通知（或发一个自定义通知只刷新标记）；通知栏里已有的该消息通知仍应撤掉（`removeDeletedMessagesFromNotifications` 保留）。
3. 加载消息时（MessagesStorage 读 `messages_v2` 组装 MessageObject 处）回填 `deletedByPeer`，ChatMessageCell 绘制标记。
4. 未读计数/会话列表最后一条：保留消息时不要走 `updateDialogsWithDeletedMessages` 的回退逻辑，但要处理“未读消息被撤回后未读数是否还算”——建议保留未读数（反正看得到内容），需实测。

风险/边界：

- **只能保留本地已经收到并入库的消息。** 离线期间对方发了又删、或从未加载过的历史消息，本地没有，救不回。
- 媒体消息若文件还没下载，撤回后 file reference 可能失效，保留的可能只是缩略图/空壳。要“连媒体一起保”需在收到时预下载，或撤回时立刻抢下未下完的媒体——这是加分项，工作量另算。
- 从服务器重新拉历史（getHistory）不会返回已删消息，本地保留行与服务器分页合并时可能出现顺序/重复问题，需实测滚动加载、搜索、回复引用指向已撤回消息等场景。
- 加密私聊（secret chat）删除走 `SecretChatHelper`/`markMessagesAsDeletedByRandoms`，建议第一版不碰。
- 自己主动删、清空聊天记录必须仍然有效，否则越用越脏；所以上面的 out 区分和支线排除不能省。

工作量估计：核心拦截+标记表+UI 标记约 1 天编码，之后至少 1 天实机迭代（未读数、会话预览、媒体、频道/群/私聊三路都要测）。

### 3.2 闪照永久观看（TTL/view-once 可保存、反复看）— 难度：中

关键点：

- 判定：`messenger/MessageObject.java` `isSecretMedia()` 约 10385 行、`isSecretPhotoOrVideo` 约 10349 行、`needDrawBluredPreview()` 约 10368 行、`shouldEncryptPhotoOrVideo` 约 10326 行。普通聊天看 `media.ttl_seconds != 0`（view-once 为 `0x7FFFFFFF`，限时为秒数）；加密聊天看 `message.ttl`（1~60 秒）。
- 打开时启动销毁计时/发已读回执：`ui/ChatActivity.java` `sendSecretMessageRead` 约 16463 行（置 `destroyTime`、调用 `markMessageAsRead/markMessageAsRead2`）、`sendSecretMediaDelete` 约 16492 行（view-once 语音/圆视频，`createDeleteShowOnceTask` + `forceExpired = true`）。
- 真正清空媒体：`messenger/MessagesController.java` `createDeleteShowOnceTask/doDeleteShowOnceTask` 约 12626/12639 行 → `MessagesStorage.emptyMessagesMedia`（约 5538 行）；`MessagesStorage.markMessagesContentAsReadInternal` 约 15256 行在内容已读后对 ttl>0 的消息调用 `emptyMessagesMedia`；`createTaskForSecretMedia` 约 6838 行是限时销毁的定时任务。
- 查看器限制：`ui/PhotoViewer.java` 约 17583-17591 行按 noforwards/ttl 设置 `FLAG_SECURE`（防截图）；约 14909-14926 行 ttl 媒体 `allowShare = false`（不能保存/分享）；约 14742 行 ttl 时禁止涂鸦编辑。
- 转发限制：`MessageObject.canForwardMessage()` 约 11996 行（`needDrawBluredPreview()` 为真即不可转发）。

最小补丁思路（两条路线，推荐 A）：

- **A. 入库时剥离 ttl**：在 MessagesStorage 写 `messages_v2` 前，对入站普通消息把 `media.ttl_seconds = 0`、`message.ttl = 0`、`destroyTime = 0`。之后 UI 全程把它当普通媒体：不模糊、不销毁、可保存可转发，一处改动覆盖大部分检查点。再补：不发/延迟发内容已读回执（`markMessageAsRead2` 路径），或至少确保原图下载完成前不发——因为服务器在收到已读后可能使媒体失效，其他设备/重下就没了，本地已下好的文件不受影响。
- B. 逐个检查点放行（isSecretMedia 返回 false、emptyMessagesMedia 跳过、PhotoViewer allowShare/FLAG_SECURE 放行等）。改动面大、容易漏，不推荐作为主路线，可作为 A 的补充（如 FLAG_SECURE）。

风险/边界：

- 服务器侧语义改不了：对方仍会看到“已查看”（如果我们发已读回执），媒体在服务器上仍会过期；我们保住的是本地已下载的那份。**没点开、没下载就过期的闪照救不回。**
- 语音/圆视频 view-once（ttl_seconds=0x7FFFFFFF）与图片/视频是不同代码路径（ChatActivity 16492 行、MessageObject 11564/11568 行 `isVoiceOnce/isRoundOnce`），要单独测。
- 加密私聊的 ttl 是协议的一部分，第一版建议不碰（或明确告知用户范围）。
- 剥离 ttl 后消息在本地库里与服务器不一致，编辑/同步等边缘场景需实测。

工作量估计：路线 A 核心半天，含语音/圆视频/截图放行与实测约 1 天。

### 3.3 解除禁止保存/转发（私聊/群/频道）— 难度：低中

关键点：

- 中央判定：`messenger/MessagesController.java` `isChatNoForwards` 约 4637 行（`chat.noforwards`）、`isUserNoForwards` 约 4662 行（`userFull.noforwards_peer_enabled || noforwards_my_enabled`）、`isPeerNoForwards` 约 4654 行。几十处 UI 检查都走这里：ChatActivity（复制/转发菜单、FLAG_SECURE）、PhotoViewer（allowShare、保存到相册按钮 15333 行）、ProfileActivity、SharedMediaLayout 等。
- 消息级标记：`messageOwner.noforwards`（TL 字段，`tgnet/TLRPC.java` 多处），散落在 `ui/ChatActivity.java`（如 12879、20374、32516、37917 行）、`ui/PhotoViewer.java`（14223、14675、15795、19615 行）、`messenger/MessageObject.java`（8696、9020、11996 行 canForwardMessage）、`messenger/FileLoader.java:1107-1112`（`canSaveToPublicStorage`：noforwards 时不自动存相册）。
- 截图限制：PhotoViewer 约 17588 行 FLAG_SECURE；ChatActivity/ProfileActivity 的 FlagSecureReason 走 isPeerNoForwards。

最小补丁思路：

1. 中央三方法直接返回 false —— 一处解决 peer 级（群/频道/私聊对方开启的禁止保存）的大部分 UI 限制和截图限制。
2. 入库时剥离 `message.noforwards = false`（与 3.2 剥离 ttl 同一处做），解决消息级散落检查，避免逐处改几十个文件。
3. FileLoader.canSaveToPublicStorage 随之自动放行（它查的正是上面两项）。

风险/边界（重要）：

- **本地保存没问题，服务器转发会被拒。** 受保护内容用官方 forwardMessages 接口转发，服务器会拒绝，UI 放行也没用。真要“转发”只能下载后以新媒体重新上传（丢原作者/原时间，视频要整文件下完再传）。第一版建议只做保存/复制，转发走重传作为可选加分项，需用户确认要不要。
- 付费媒体（paid media / extended media，PhotoViewer 里 `hasRevealedExtendedMedia`）是另一套限制，不在本次范围。
- Stories 的 noforwards（`tgnet/tl/TL_stories.java`）不在本次范围，除非用户要。

工作量估计：核心改动半天内，实测（私聊/群/频道 × 图片/视频/文件/文字复制）半天。

### 3.4 显示下载速度 — 难度：低

关键点：

- 进度回调链：`messenger/FileLoadOperation.java` delegate `didChangedLoadProgress` → `messenger/FileLoader.java` → `messenger/DownloadController.java:43` `onProgressDownload(fileName, downloadSize, totalSize)`（只有已下载/总量，没有速度）。
- UI 绘制：`ui/Cells/ChatMessageCell.java` `onProgressDownload` 约 15476 行 → `createLoadingProgressLayout(loadedSize, totalSize)` 约 15540 行，现在画的是“已下载 / 总量”或百分比，带 hash 缓存（loadedSize/totalSize 不变就不重建 layout）。
- 内部其实已测速：`FileLoadOperation.measureSpeed` 约 2727 行（喂给 DownloadSpeedEstimator 做连接策略），但没暴露给 UI。

最小补丁思路：

- 最小改动在 ChatMessageCell 层：记录上次回调的 (fileName, downloadedSize, 时间戳)，用指数滑动平均算速度，拼到进度文字后，如 `12.3 MB / 100 MB · 2.4 MB/s`；节流到约 500ms 更新一次；layout hash 里加入速度档位，避免每帧重建；cell 复用时重置状态（onProgressDownload 的 fileName 变化即重置）。
- 注意宽度：现有逻辑在放不下时退化为百分比，拼速度后要同步调整 `maxAvailableString` 测宽，窄气泡可能只显示百分比+速度，需实测。
- PhotoViewer 里的下载进度是另一处 UI，第一版可不做，或同法补上。

工作量估计：半天内含实测。

### 3.5 账号登录个数改到 16 — 难度：低（改动小，测试面大）

关键点：

- 上限常量：`messenger/UserConfig.java:28-29` `MAX_ACCOUNT_DEFAULT_COUNT = 3`、`MAX_ACCOUNT_COUNT = 4`；`getMaxAccountCount()` 约 125 行返回 Premium 5 / 普通 3（注意：与数组上限 4 不一致，是官方现有状态，添加账号的实际门槛在 UI 层）。
- 添加账号门槛 UI：`ui/MainTabsActivity.java` 约 700-722 行（freeAccounts 计算：非 Premium 时减去 `MAX_ACCOUNT_COUNT - MAX_ACCOUNT_DEFAULT_COUNT`）；`ui/LogoutActivity.java:81,137-146`、`ui/UserInfoActivity.java:435-485` 有同类逻辑。
- 几乎所有 per-account 单例数组都以 `MAX_ACCOUNT_COUNT` 定长（MessagesController、MessagesStorage、FileLoader、NotificationsController、AccountInstance 等几十处），改常量自动扩容；每账号数据库在 `account<N>/cache4.db`（`MessagesStorage.java:315-323`），命名天然支持 N 增大。抽查未发现按账号下标写死的 `[4]` 数组（MediaDataController 的 `[4]` 是 emoji 状态类型，不是账号）。

最小补丁思路：

1. `MAX_ACCOUNT_COUNT = 16`、`MAX_ACCOUNT_DEFAULT_COUNT = 16`（这样非 Premium 也不扣减）、`getMaxAccountCount()` 直接返回 16。
2. 检查 MainTabsActivity/LogoutActivity/UserInfoActivity 的 freeAccounts 逻辑在新常量下是否仍正确（理论上自动正确，仍要走一遍代码）。

风险/边界：

- 启动时 ApplicationLoader 等多处 `for a < MAX_ACCOUNT_COUNT` 循环初始化（`messenger/ApplicationLoader.java:217,252,275`），16 个账号全登录时连接、推送注册、通知、内存占用都会放大，低端机可能卡；未登录的槽位开销小。
- 账号切换 UI（抽屉/长按头像列表）在 16 个时是否可滚动、通知渠道/通知 ID 是否冲突、小组件（widget）、Wear、分享目标等边缘处需实测。
- 服务器对同一设备多账号登录本身没有客户端这个硬上限，但频繁切换/多号同设备有风控风险，尤其虚拟号——提醒用户先小号试。

工作量估计：改代码 1 小时内；实测（加到第 5、16 个号、切换、通知、重启）半天到 1 天，且需要用户准备足够多测试号（见第 6 节）。

### 3.6 下载速度加快 — 难度：低中（调参容易，效果受服务器限速封顶）

关键点（官方其实已经是并行分片下载）：

- `messenger/FileLoadOperation.java` 约 166-176 行：小文件 chunk 32 KB、大文件（≥10 MB）chunk 128 KB、并发请求 `maxDownloadRequests = 4`；实验参数开启时（`updateParams` 约 301-317 行，受服务器下发配置 `getfile_experimental_params` 控制，`messenger/AppGlobalConfig.java:361`）chunk 512 KB、并发 8。
- Premium 门槛：`updateDownloadByteBudget` 约 855-865 行——Premium 用 `ConnectionsManager.DownloadConnectionsCount`（=8，`tgnet/ConnectionsManager.java:92`）条下载连接、16 MB 在途字节预算；非 Premium 只有 2 条连接、2 MB 预算。这就是非 Premium 下载慢的主因之一。
- 连接分配：约 2437 行 `connectionType = ConnectionTypeDownload | ((requestsCount & (downloadConnectionsCount - 1)) << 16)`，连接数必须是 2 的幂；约 1463/2197 行 `waitingDownloadSize` 数组按 DownloadConnectionsCount=8 定长，超过 8 条连接要改这里和 native 层连接池，第一版不要超过 8。

最小补丁思路：

1. 下载参数按 Premium 档走：连接数 8、字节预算 16 MB（可试 32 MB）、chunk 512 KB、并发请求 8。改动集中在 FileLoadOperation.updateParams / updateDownloadByteBudget，不动协议。
2. 做成可调档位（如 2/4/8 连接）便于 A/B 实测，而不是写死一个激进值。

风险/边界：

- **服务器对非 Premium 有限速**，客户端并行只能把速度顶到限速天花板，常见表现是“一阵快一阵慢”的锯齿。突破不了服务端配额，Premium 账号效果才完整。
- 过激进的并行可能触发 FLOOD_WAIT / 连接被掐，甚至账号风控；8 连接是官方 Premium 档，相对安全，不要再往上加。
- CDN 文件、加密文件、流式播放（stream/preload）走不同分支（updateDownloadByteBudget 有一串排除条件），补丁不要误伤播放缓冲。

工作量估计：调参半天，A/B 实测（大文件、不同 DC、Premium/非 Premium 对比）半天。

## 4. 本地编译 vs GitHub Actions

本机现状：约 7.8 GB 内存（检查时可用约 0.9 GB）、4 核、无 Java、无 Android SDK/NDK、磁盘余量约 148 GB。

| | 本机 | GitHub Actions |
|---|---|---|
| 内存 | gradle.properties 默认 `-Xmx8g` 已超整机内存；加 NDK clang 并行编译（ffmpeg/boringssl/webrtc 等）极易 OOM。需改 -Xmx3g、限 worker、加 swap，仍有风险 | 标准 runner 4 核 / 16 GB，够用 |
| 环境安装 | 需装 JDK17 + SDK36 + NDK 27.2 + CMake 3.22.1（数 GB），再拉 28 个子模块 | setup-java 17 + sdkmanager 装 platform/build-tools/ndk/cmake，可缓存 |
| ABI | afat flavor 默认编 4 个 ABI，native 编译量 ×4；必须先改成只编 arm64-v8a | 同样只编 arm64-v8a，省时省缓存 |
| 耗时估计 | 单 ABI debug 首次构建可能数小时且可能中途 OOM 失败 | 单 ABI debug 首次约 40-90 分钟量级（native 编译为主），有 Gradle/ccache 缓存后增量快很多 |
| 结论 | 不推荐作为主构建机；只适合看代码、改补丁 | **推荐** |

Actions workflow 要点（下一阶段实施，本阶段不写文件）：

1. `actions/checkout` 带 `submodules: recursive`（浅克隆子模块），或 checkout 后手动 `git submodule update --init --recursive --depth=1`。
2. `actions/setup-java` JDK 17；用 sdkmanager 装 `platforms;android-36`、`build-tools;36.0.0`、`ndk;27.2.12479018`、`cmake;3.22.1` 并接受 licenses（仓库 Dockerfile 就是现成的版本清单，可照抄）。
3. 缓存 `~/.gradle/caches`、wrapper 和 native 编译缓存（ccache），key 含 build.gradle/子模块提交。
4. 构建前注入机密（全部走 Actions Secrets，不进仓库）：api_hash 写入 BuildVars.java（api_id 33994260 可明文）、自有 keystore（base64 secret）及密码写入 gradle.properties/local.properties。
5. 单 ABI：新增一个只含 `arm64-v8a` 的 flavor，或在 workflow 里用脚本改 abiFilters；目标任务形如 `:TMessagesProj_App:assemble<Flavor>Debug`。debug 包名自带 `.beta` 后缀，可与官方共存；自用 debug 签名即可，但签名 key 必须固定保存，否则每次更新都要卸载重装、丢本地数据（防撤回记录也在本地！）。
6. 产物上传为 artifact（APK），用户下载安装；不要公开发布（GPL + 含个人 api 凭据的包不要外传，api_hash 在 APK 里可被提取）。
7. google-services.json：用 dummy 则 FCM 推送大概率不工作（后台通知不及时）。要推送正常需用户自己的 Firebase 项目并提供 google-services.json；或先接受无推送试用。

前置条件：用户需有 GitHub 账号并授权把代码推到其仓库（私有仓库 Actions 有免费额度限制，公开仓库免费但补丁代码公开、且绝不能把 api_hash/keystore 提交进去）。用谁的仓库、公有还是私有，下一阶段确认。

## 5. 建议实施顺序

1. 先打通构建：单 ABI arm64 debug 包能在 Actions 编出、装到手机、能登录小号（换 api_id/hash、应用名/图标、固定签名）。这一步不通，后面都白改。
2. 低风险补丁一批：16 账号、解除 noforwards（中央判定+入库剥离）、下载参数 Premium 档、下载速度显示。
3. 闪照：入库剥离 ttl + 已读回执策略 + FLAG_SECURE 放行。
4. 防撤回：拦截+标记表+UI 标记，单独一轮实测。
5. 每批出一个 APK 实机验证，不要六个功能一次全上，出问题无法定位。

总工作量粗估：构建打通 0.5-1 天（含等 Actions 构建），补丁编码合计 2-3 天，实机迭代测试 2-3 天。瓶颈是每轮构建+装机验证的往返，不是写代码本身。

## 6. 还缺用户什么输入

1. **是否同意执行克隆代码进行编译**（见第 1 节安全提示）——下一阶段动手前必须确认。
2. api_hash：构建阶段通过安全方式提供（不要发聊天明文），将存入 GitHub Actions Secrets。
3. GitHub 仓库：用哪个账号/仓库跑 Actions，私有还是公开；或是否接受本地构建的慢与 OOM 风险。
4. 应用名/图标：叫什么名字（不能叫 Telegram），图标有没有现成的，没有就用占位图。
5. 推送：要不要自己的 Firebase 项目保证 FCM 推送，还是先无推送试用。
6. 范围确认：
   - 防撤回是否包含频道/超级群（默认包含）、加密私聊（默认不包含）、媒体文件本体预下载（默认不包含，只保已下载的）。
   - 闪照是否包含语音/圆视频 view-once（默认包含）、加密私聊限时媒体（默认不包含）。
   - 受保护内容“转发”是否需要下载重传版（默认只做保存/复制）。
7. 测试资源：至少 1 个可牺牲的小号先试（防封号风险）；测 16 账号需要多个号；测闪照/防撤回需要另一个号配合发送/撤回。
8. 手机 ABI 确认：默认 arm64-v8a（近几年安卓机都是），如有特殊机型请说明。

## 7. 风险总述

- 封号风险：防撤回、闪照保存、解除禁止保存、非 Premium 下载加速都属于违反 Telegram 条款的功能。用自己的 api_id 只是去掉了“伪装官方”，功能本身的风险仍在。先小号、别主号。
- 数据只在本地：防撤回记录、闪照保存都依赖本地库/文件，卸载、清数据、换签名重装都会丢；签名 key 务必固定并备份。
- 维护成本：官方每月更新，补丁落在 MessagesController/MessagesStorage/PhotoViewer 等高频变动文件上，合并上游更新会有冲突；自用可长期停在 13.4.6，只在必要时升级。
