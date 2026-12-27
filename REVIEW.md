# Telegram Pro 补丁审查报告（DeepSeek 审查 + 人工核对）

日期：2026-12-27
范围：官方基线 `4a0740d` → HEAD `6c940fc`（46c654a 六项功能、25ca2de hash 填写页、6c940fc 包名 .pro）
方法：补丁 diff（`patch.diff`，排除 png）分两批喂给 DeepSeek
（jiuguan 反代 deepseek-v4.1-flash-1214，aider ask 只读模式），
第一批防撤回/闪照/noforwards，第二批填写页/16 账号/下载/速度/workflow。
DeepSeek 共报 46 条（含重复条目和它自认无问题的条目），
以下每条都已回源码核对。本轮只审查，未改代码、未推送。

## 结论先行

没有发现会让核心功能整体失效或崩溃的高危真 bug。
DeepSeek 标的几条「高」经核对大多是误报或存疑（见误报清单，
最典型的是它怀疑标记写不进 custom_params，实际写得进）。
真问题集中在 UI 一致性和边缘路径，最该先修的是下面真 bug 的第 1、2、3 条。

## 真 bug（按严重程度排序）

### 中

1. **内存未命中的撤回消息会被 UI 先移除**（DeepSeek 第一批两条合并）
   `MessagesController` 删除 update 处理（约 19374 行起）：消息不在
   `dialogMessagesByIds` / `dialogMessage` 内存列表时走 else 分支进
   `ownDeleted`，照常发 `messagesDeleted` 通知。存储层
   `processPeerDeletedMessages` 会保留+标记，但 ChatActivity、
   SharedMediaLayout、DialogsActivity、MediaController 等通知接收方
   会先把这条从界面/媒体列表移除，用户当场看不到，重进对话从存储
   重读才出现带「已撤回」标记。push 路径同类问题已在 PROGRESS.md
   记为已知边界，但正常 update 路径也存在，未记录。
   修复方向：内存未命中时不要进 ownDeleted，未知一律先按保留处理，
   或等存储层分区结果再发删除通知。

2. **只存在于 messages_topics 的消息会被真删**
   `processPeerDeletedMessages` 只查 `messages_v2`。普通话题群消息
   入库时两张表都写（`putMessagesInternal` 的 i=0/1 双写），没问题；
   但 `threadMessageId != 0` 的加载路径只写 `messages_topics`
   （跳过 messages_v2），这类消息撤回时查不到 → 落入 unknown →
   `markMessagesAsDeletedInternal` 连话题表一起真删，保不住。
   修复方向：查询同时 UNION messages_topics，或 unknown 时再查话题表。

3. **custom_params 更新可能覆盖掉已存的撤回标记**（核对 copyParams
   条目时发现，DeepSeek 原条目方向说反了）
   `updateMessageCustomParams` 用内存对象的参数覆盖存储：
   `copyParams(saveFromMessage, message)` 后整表重写。若内存对象是
   撤回前加载的旧对象（`deletedByPeer=false`，例如撤回时内存未命中、
   没被标记的那份），之后翻译等操作触发 custom_params 更新，就会把
   存储里已写好的 FLAG_17 标记冲掉，重启后标记丢失。
   修复方向：copyParams 时 deletedByPeer 取或（`to |= from`），
   或 updateMessageCustomParams 合并时保留存储侧已有标记。

### 低

4. **补丁前入库的闪照 TTL 残留**：剥离只在 `putMessagesInternal`
   入库时做。旧版本已入库的闪照 data blob 里仍带 ttl_seconds，
   `emptyMessagesMedia` 改 no-op 能保住媒体不被销毁，但 UI 仍可能
   显示倒计时/已销毁状态。升级用户边缘情况。
5. **全 0 hash 能通过校验**：`isValidHash` 只查 32 位十六进制，
   用户填全 0 会被当已配置，登录必然失败且无设置入口改，
   只能清数据（填错任何合法格式 hash 都有同样陷阱，已知边界；
   全 0 是额外可拦的一例）。
6. **保存后重启依赖 AlarmManager**：`restartProcess` 用
   `alarm.set(RTC, +200ms)` + killProcess。PendingIntent 由系统持有，
   进程死亡不会取消 alarm（DeepSeek 说会取消是错的），但 `set` 是
   非精确闹钟，个别 ROM/省电策略下可能延迟，表现为保存后退出、
   要手动再点图标。数据已 commit 保存，不丢。存疑级低风险。
7. **下载参数对小文件/预加载也放开**：`updateParams` 去掉
   preloadPrefixSize/实验参数条件后，小文件并发请求数 4→8
   （chunk 大小不变，小文件仍走 32KB 的 downloadChunkSize，
   DeepSeek 说头像也走 512KB 是夸大）；大文件预加载首段走
   512KB chunk，首屏可能略慢。属性能取舍级。
8. **下载速度状态未随 cell 复用重置**：`ChatMessageCell` 的
   lastDownloadSpeedBytes/Time/downloadSpeedBps 挂在 cell 实例上，
   setMessageObject 切换消息时未清。复用后首个进度回调若
   downloadedSize 恰好大于旧残留值，会算出虚假瞬时速度，
   EMA 混入后短时显示错误。仅显示问题。
9. **速度字符串可能溢出窄气泡**：createLoadingProgressLayout
   切到百分比格式后仍拼速度后缀且不再复检宽度，极窄气泡+
   长速度串时文字可能截断/越界。仅显示问题。
10. **workflow 两处 CI 稳定性**：Gradle cache key 未含
    gradle.properties/settings.gradle，restore-keys 又宽松兜底，
    改编译开关时可能复用旧缓存；只设 KEYSTORE_BASE64 没设
    密码/alias 时会用 dummy 密码读真 keystore 而构建失败，
    缺一致性校验（失败是显性的，不会打出坏包）。
    注：缓存提速改造正在另一条线进行，此条按审查时版本记录。
11. **批量删除 O(N²)**：processPeerDeletedMessages /
    markMessagesAsDeletedByRandoms 里 ArrayList.contains 判重，
    大批量删除时存储线程可能卡顿。改 HashSet 即可。
12. **markRetainedAsDeletedByPeerInternal 异常路径 buffer 不 reuse**：
    bindByteBuffer/step 抛异常时 NativeByteBuffer 可能泄漏。
    官方 updateMessageCustomParams 是同样写法，概率低。
13. **全部保留时 dialogIds 为空**：processPeerDeletedMessages
    全保留时返回空列表，updateDialogsWithDeletedMessages 拿不到
    受影响 dialog，会话列表不刷新（update 路径有 updateInterfaces
    兜底，push 路径没有）。保留消息本就是会话最后一条时
    不刷新反而是对的，影响很小。

## 误报 / 存疑不成立（DeepSeek 报了，核对后不成立）

- **标记写不进 custom_params**（它标高存疑）：不成立。
  `MessageCustomParamsHelper.isEmpty`（它误称 isValid）已包含
  `!message.deletedByPeer`，deletedByPeer=true 时 isEmpty=false，
  writeLocalParams 正常写；FLAG_17 在 Params_v1 构造函数里无条件
  setFlag，不在任何条件块内。标记持久化链是通的。
- **markRetainedAsDeletedByPeerInternal 空指针**：不成立。
  `getMessageWithCustomParamsOnlyInternal` 永远返回新建的
  TL_message 对象，查不到行也返回空对象，不返回 null。
  writeLocalParams 返回 null 只在 isEmpty（已置标记，不空）
  或序列化异常时，bindNull 清空属极低概率边缘，已并入真 bug 12。
- **FlushHistory 返回 null 破坏 seq/解密链**：不成立。
  官方原代码 FlushHistory 分支本来就 return null；seq_in 在
  decryptMessage 里于 processDecryptedObject 之前已推进并落库
  （chat.seq_in = layer.out_seq_no），与返回值无关。
- **processPeerDeletedMessages 的 key/uid 匹配误删**（它标高）：
  基本不成立。key 由调用方按协议构造（频道 key=dialogId、
  私聊/群 key=0 且查询带 is_channel=0），unknown 是未入库消息，
  真删是官方原行为、无副作用。真正的缺口只有话题表一条（真 bug 2）。
- **copyParams 把标记带到新消息**：不成立。copyParams 全库唯一
  调用方是 updateMessageCustomParams，拷的是同一条消息的本地参数，
  不用于创建新消息。反方向的覆盖问题见真 bug 3。
- **Saved Messages 入站消息被真删**：存疑无证据。收藏夹里
  uid=selfId 的消息 out 形态未证实存在 out=0 的他人消息，
  按现有语义自己删自己的收藏应真删，维持现状。
- **push 到达时消息未入库导致标记丢失**：基本属已知边界
  （只能保本地已入库）。服务器已删的消息后续同步不会再下发，
  无从保留；队列时序竞态概率低。
- **MessageObject.deletedByPeer 与 messageOwner 不同步**：
  无证据。编辑走新建 MessageObject，两个构造函数都已同步；
  没有原地替换 messageOwner 的 updateMessage 路径。
- **SecretChatHelper 出站 deleted 未同步 messageOwner**：
  官方原代码也只置 messageObject.deleted，存储行会被真删，
  不存在重建复活。
- **ChatMessageCell 时间拼接 null**：currentTimeString 来自
  timeString() 非空返回，不构成 NPE，顶多多一个分隔符的说法
  也不成立（时间串恒有内容）。
- **currentMaxDownloadRequests 越界 native 数组**（它标存疑高优先）：
  不成立。小 chunk 时 16MB/32KB=512 个请求上限正是官方 Premium
  原逻辑（byteBudget 本来就是 premium 16MB），连接数由
  downloadConnectionsCount=8 单独控制，native 池按连接数走。
- **16 账号有硬编码 3/4/5 数组未同步**（它标存疑高优先）：
  全库 grep 未发现。per-account 数组和循环统一用
  UserConfig.MAX_ACCOUNT_COUNT，改常量自动扩容（与 PROGRESS.md
  记录一致）。16 号全登录的内存/通知仍属未实测，不是代码 bug。
- **ApiCredentials.save 热改 BuildVars 造成会话不一致**：
  当前唯一入口是未配置状态的填写页，此时 postInitApplication
  已提前 return、ConnectionsManager 未初始化，保存后立即重启
  进程。将来若加设置页入口需注意，现版本不成立。
- **LaunchActivity 双实例竞态 / postInitApplication 重复初始化**：
  推测无据。applicationInited 守卫在，onCreate 每进程只跑一次，
  无 hash 时 postInit 提前 return、补 hash 重启后新进程完整初始化，
  正是设计路径。
- **ApiHashActivity onBackPressed 死代码、getApiId 默认值、
  速度 hash 缓存、Upload APK 通配符、widget 进程 apply**：
  DeepSeek 自己也注明无 bug/可接受，不计。
- **转发按钮可见但服务器拒绝、付费媒体截图保护削弱、
  emptyMessagesMedia 不清理磁盘**：属已声明的功能取舍/已知边界
  （解除限制是用户明确需求，PhotoViewer 仍保留付费媒体
  FLAG_SECURE），不计新 bug。

## 建议修复顺序

1. 真 bug 1（内存未命中 UI 先移除）——直接影响防撤回体验，
   改动小：未知 id 不进 ownDeleted。
2. 真 bug 3（custom_params 覆盖标记）——一行或运算的事，
   防标记静默丢失。
3. 真 bug 2（话题表查询）——processPeerDeletedMessages 补查
   messages_topics。
4. 低危批量顺手修：全 0 hash 拦截、cell 速度状态重置、
   HashSet 判重、workflow keystore 一致性校验。
5. 其余低危（重启闹钟、下载参数、速度溢出、旧闪照 TTL）
   可等实机测试反馈再决定。

## 附：DeepSeek 原始报告

两批原始输出在 /tmp/review1.txt、/tmp/review2.txt（临时文件，
不保证长期保留）；补丁 diff 在 telegram-mod/patch.diff。
