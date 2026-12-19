# 交接记录：历史基线与当前状态

## 当前状态（2026-12-19；尺寸令牌审计轮，本地闸门全绿、未推送）

- 分支：`arena/8da677b2-qself`（自 `main` `b5188d0ed986d5180b78c449880a2c5e7151251d` 分出）。本轮提交：`b6e05e55`（合并 refactor/qself-finalize 并重建 CHANGELOG）、`bf99af53`（check.sh 替身补 float 重载）、`0a6917ec`（尺寸令牌收进 Miuix）、`428b97b0`（dimscan 闸门）。
- 本轮四件事：① 并入远端 `refactor/qself-finalize`（`d1dd66fe`），冲突仅 CHANGELOG 并按时间序重建；② 修掉 `b79b10f2` 与 `28ac9f74` 造成的 CHANGELOG 三重堆叠（497 条 → 128 条、1,052 行）；③ `tools/check.sh` 替身补真包 r4.13.2 已有的 `assertEquals(float, float, float)`（缺重载＝本地红 CI 绿的假闸门）；④ 尺寸令牌审计——32 处裸 dp/sp 与 `Knob.kt` 4 个本地常量收进 `Miuix.kt`（18 个新令牌），新增 `tools/dimscan.py`（19 组自检 + 实扫 0 处）接入 check.sh，`tools/workflow_check.py` retention 断言钉到 `retention-days: 5`。
- 最近一次 CI 交付（上一轮，未被本轮改变）：GitHub Actions [run 504](https://github.com/Sumicya/Qself/actions/runs/50440025846) 成功；版本 `26.12.19.1.504`，`versionCode=504` 与真实 `run_number=504` 一致；APK `Qself-26.12.19.1.504.apk`，981,753 bytes，SHA-256 `128c993d87ec876f1c6f8dfc96e6c891fc2d4548583748c6b1f26dc2439a95ed`，Artifact ID `17290066746` 保留至 2026-12-24；内容为消息时间标签缺陷修复（明细见 CHANGELOG 26.12.18–26.12.19 条目）。本轮未推送、未出包，无新 run。
- 规范基线换版（按生效版 §1 口径，2026-12-19 13:40:51 +08:00 采样）：selfs 无 open 规范 PR，取提交时间最新的 heads——`arena/a9ad8f17-selfs` commit `2a66d11fdfb1ef5f8cc0b6950970f851dca33dd6`（2026-12-19T05:38:06Z），`GLOBAL.md` blob `639b478ed92c60180748b50181d7f4d171fc5d42`，18,769 B；`main`@`ca7857f74a4bd02df4073b1d18238f179c2da3fa` 落后于生效提交且差 7 处，不得拿 main 冒充生效版。复算：`gh api repos/Sumicya/selfs/contents/GLOBAL.md?ref=2a66d11fdfb1ef5f8cc0b6950970f851dca33dd6 -H 'Accept: application/vnd.github.raw' | wc -c`。
- 验收读数（2026-12-19，复算 `./tools/check.sh`，exit 0）：112 Kotlin tests passed；deadcode 问题 0 处；dimscan 自检 19/19、实扫 0 处；附录 B 自查通过；号源自检 19/19；重写不变量 9/9；Python 33 项 OK。主码 `wc -l` 12,941 → 12,975（+34）。
- 未验证：Android 真机视觉、GPU 表现与 QQ 运行时行为（本轮取值全部未变、属纯归位，但没跑设备就不算验过）。

## 历史交接快照（截至 2026-12-16；下文提到的旧分支状态不代表当前状态）


代码分支 `main` 已通过 PR #14（head `f8c99bba805eb61b43a63b64474d6d1763dbb5d7`）合入，merge commit `46bdf4af6175454ca9115b4697ac2c85d6a046ab`（2026-12-17T04:57:59Z）。本交接文档更新在未合并的文档分支 `refactor/qself-finalize`；未发版、未打 tag、未新建 PR。

## 一、用户明确要求（不可推翻）

1. **MD3 Expressive 只用于取色**。形状、间距、材质、动效、图标底板一律照 **miuix / HyperOS**。
2. 挨骂先贴原话再办正事。
3. **检讨不入库**：只当面出现，草稿进出都在 `/tmp`，贴完删。仓内出现检讨正文＝当篇作废并加罚。
   （硬门槛另在规范里：每篇满 10000 汉字、篇首标等级与字数、每满 100 汉字一枚标、末行报读数、汉字当场复算。）
4. 禁 `sleep` 手写循环等构建，用 `gh run watch <id> --interval 30 --exit-status`。
5. 图必须当面内联（Markdown 图片，像素源取 github.com 公开地址，禁沙箱端口与预览域），只给路径/裸名/链接都算没交。
6. 不擅自发版、打 tag、合 PR。提交格式 `类型: 中文摘要`。
7. **欠数账不写入仓库**（2026-12-13 起）：检讨账只当面报，仓内不留；本条只记「不入库」这个事实。
8. **UI 尺寸只许加进 `Miuix.kt`，不许新建第二套。**
9. **重影与合并头像不许再猜**：先看录制入口导出的日志，拿到证据才动判定代码（2026-12-11 原话见下）。

## 二、这一轮刚做完（已提交）

- **两个代码级 bug（读代码＋真包落点可证，不需要任何真机日志）**：
  1. **闸永不开**：`Glass.draw` 的 `glassMayRecordBackdrop(record, busy)` 里 busy 在自身 `begin()` 之后取——恒真——判据恒 false，
     每块玻璃都退化纯色罩，`backdrop()`/`kernel.draw` 整条材质路径静默死掉。判据（纯函数）没错，错的是接线求值顺序；
     单测钉得住判据、钉不住顺序，所以 99/100 全绿也照样红着脸出厂。已改：begin 之前取 busy，两参都给判据。
  2. **钩子复录洞**：`Looks` 的 `ViewGroup.dispatchDraw` 钩子 → `Glass.drawKernelContent` → `KernelBar.drawContent` →
     `prepare` → `behind` → `recordBehind`——这条路在 `Glass.draw` 的 begin/end **之外**跑，闸管不到它；
     合成图里嵌着一整份身后画面的复写，别人的底图录制把这一层画进素材时，身后内容同帧两遍起——
     一层套一层就是鬼影（“从小往大、越往下越淡”＝透镜节点被反复嵌套绘制）。已改：`drawKernelContent` 先问同一判据，
     在录就退回原生 dispatchDraw（与内层纯色罩同一条口径）。
- 录制入口埋点（上轮）保留：`BackdropRecorder.begin(who)` 记谁开的录制（`Glass.draw`／`Glass.recordBehind`／
  `HeaderStyle.shared`）、深度、调用栈前五帧，走「导出全量日志」→ `/storage/emulated/0/Download/qq-diag.txt`。
  本轮不再向主人要任何日志；埋点只是自证备份。
- **静态日志（谁开的录制／深度／栈五帧，从代码判，见本轮汇报表）**：三条入口、各自深度、五帧栈；
  QQ 侧帧按真包（Sumicya/qqapk，apk sha256 `34bdea66…`）经 `tools/dexq.py`／`ui_paths.py`／`symbols.txt` 核过。
- **判定一行语义未动**：`glassMayRecordBackdrop`、`begin/end` 配对、`floatingRunAvatarTop` 原样；动的只是两处接线。
- `tools/check.sh`：100 tests passed，deadcode 问题 0，python 22 tests OK。
- 气泡边距：将分散的外层／skin／富文本边距收敛为纯函数 `bubblePaddingPlan`，外层与富文本底部读取同一动态滑杆值，skin／回复顶部／引用内层归零；`MessageRun.kt` 改用同一策略，新增密度、上下界与非法输入反例。
- 恢复默认：头像圆角滑杆显示值改为与实际写入的 `Miuix.AVATAR_RADIUS_PERCENT` 一致，避免偏好已恢复但滑杆仍停在旧值。
- 菜单拆分：原约 1,000 行的 `Knob.kt` 拆为按钮/生命周期、`MenuGeometry.kt`、`MenuDrawables.kt`、`MenuTouch.kt`、`NativeMenu.kt`、`SettingsSheet.kt`；跨文件符号仅提升到所需可见性，`resetMenus()` 统一释放原生菜单触摸跟踪器。
- 构建队列：保留 build 与 cleanup job 的同一并发组，新增 workflow 级锁并由 `workflow_check.py` 强制检查，避免 cleanup job 抢占下一轮 pending build。
- PR #14 已合入 `main`。main 构建与清理均通过：Actions #49979801836；Gradle 单元测试与 APK 构建成功，32 项 Python 测试通过，deadcode 问题 0，DEX/API、UI 路径、工作流字段、Skia CPU 编译和模块入口检查通过。
- 交付产物：`Qself-26.12.17.1.1.apk`，APK SHA-256 `44220b36cd72426a2b0b83de16f5bf9eb556187702d30e804198e18e931bdfa1`；Actions artifact ID `17082388197`。这是 Actions artifact，不是 GitHub Release。


## 二之二、证据时间线（观测）

- `docs/evidence/ghost-settings-2026-12-10.jpg`（提交 72dcf36c，12-10 23:29 UTC）**早于**第三版修复 b0361c7b（23:47 UTC）
  与 Miuix 令牌 f4fcf6aa（23:58 UTC）——这张图展示的是玻璃套玻璃机制本身（“截图里那几摞就是这个”），
  不证明第三版没修好；但本轮两个洞（尤其洞 1）在任何现行构建里都还活着，这解释了“改多次没修好”。

## 三、已确认的技术事实（别再重新怀疑）

### 重影（改了三次仍未修好，用户装机仍报）
- 已证：`Glass.recordBehind` 把兄弟视图 `draw()` 进底图，兄弟带玻璃就重入；`HeaderPillsDrawable` 共享底图那段曾以深度 0 直录。
- 已修但仍可能没修好：闸在 `Glass.draw()` ＋ 闸在 `recordBehind` 入口 ＋ 共享底图显式占一层。
- **下一步是看日志，不是再猜**：装机复现 → 面板「导出全量日志」→ 把 qq-diag.txt 里「录制入口」段贴回来。
  看三件事：①每帧开录的 who 序列合不合预期（共享底图只该走 `HeaderStyle.shared` → `Glass.recordBehind` 一条链）；
  ②depthRange 有没有异常值（配对错会看到 depth 归不了 0 或一路叠高）；③五帧栈里有没有漏网的录制路径。

### 合并头像（改三次仍是 bug）
- 已修：`floatingRunAvatarTop` 下界夹取（旧实现会算到组首之上，验过会红）；遮罩层改画 drawable。
- **仍未验**：用户报还是 bug。**先问清是哪一种**：压到别人气泡上／头像消失／跳动／位置对但静态时错位——四选一，再动。

### 掉线（主人实测已定性，2026-12-11）
- 「系统WebView」「停止统计上报」开着就掉线、关了就不掉（观测）。两项已改默认关＋面板警示。
- 代码指认（推断）：`noTelemetry` 断的是整条 beacon 上报（含 `UserAction.loginEvent`、`doUploadRecords`），
  风控把遥测静默判成异常会话踢下线；「系统WebView」强换 X5 是第二只手。别的清统计类模块钩得更宽，同理更狠。
- 下一步：真机二分（一次只开一项）钉真凶；若定为统计上报，把 `loginEvent` 摘出空转名单再验。

### 气泡重绘（数值策略已统一，单层结构尚未完成）
- 四层内边距钩子仍存在（外层自绘背景／内层皮肤／富文本／动态子视图）；本轮没有谎称已把钩子收成一层。
- 已做：`bubblePaddingPlan` 成为纯像素策略，外层与富文本底部共用当前滑杆值，skin／回复顶部／引用内层归零；`MessageRun.kt` 改用该策略并增加密度、上下界和非法输入测试。
- 未做：尚未证明文本、回复、引用和动态子视图的最终测量高度在真机完全一致。下一轮只处理文本类，先拿到高度差证据，再决定是否移除具体钩子；**不要一次改全部消息类型**。

## 四、我已经踩过的坑（别重踩）

- 写「钉住接线」的测试时写成只测 `BackdropRecorder` 自身 → 恒真假测试。判据要提成纯函数才测得住。
- `HeaderStyle` 里 `if (!top) BackdropRecorder.end()` 是错的配对，必须无条件一进一出。
- 把闸只放 `draw()`：共享底图那段录制深度是 0，整条路漏网。
- 改动令牌导致测试红是对的（它钉着旧值），但**改测试时必须说明理由**，不能为了让检查过而改。
- 导出文件名是 `qq-diag.txt`（`qself-full-log` 只是 legacy 前缀，导出时会被清理）。README 曾写旧名，本轮已改。

## 五、已知不合规（本轮已修正版本号源）

- **号源（§13）**：第四段由 APK 去掉 versionName/versionCode 后的内容哈希决定；第五段必须等于本次 GitHub Actions `github.run_number`，Gradle `versionCode` 同样取第五段。相同去号哈希只复用上一有效产物的日期与第四段，不复用旧 run_number，也不上传重复 APK；内容变化才递增当日号并上传。失败 run 留空档，不补号、不刷号。候选号和定号均从 `GITHUB_RUN_NUMBER` 读取，缺失或不一致即拒绝。
- 规范基准（2026-12-19 13:40:51 +08:00 换版）：按生效版 §1 口径（无 open 规范 PR 时取提交时间最新的 heads，不退回 main），selfs `arena/a9ad8f17-selfs` commit `2a66d11fdfb1ef5f8cc0b6950970f851dca33dd6`；`GLOBAL.md` blob `639b478ed92c60180748b50181d7f4d171fc5d42`，18,769 B。旧基线 main `36f7f46a8cd48729b891dec320ab52d2f51aeadf`／blob `097ad329bb51fe96c6b1522962a1aaf410ea419b`／19,021 B 已换下，其记录保留在 CHANGELOG 历史条目；现行与旧版的 7 处差异见 CHANGELOG 26.12.19 条目。
- 附录 A 读证：9/10 已采样（均未读全文），`Dodaios/ste80-humanizer` 整仓 404 取不到，卡在仓库不可达。

## 六、下一个人该先做什么

1. 重影：本轮两个洞已堵，装一次现行构建看设置页/聊天页；若仍见鬼影，读 qq-diag.txt 的「录制入口」段（装机顺手就有，不是作业），
   看 who 序列／depthRange／五帧栈三件事，按证据动下一刀。**不许再猜，也不许再让主人录日志。**
2. 合并头像：**状态机已根治**（2026-12-12 第十三版，八条全从真码坐实）。三档语义从此不许混：
   `apply()` 按规则重算 · `dispose()` 拆账**不动视图** · `releaseToNative()` 才真还原。
   再加一条铁律：**凡是「行失效/被复用」都只许 dispose，不许 restore**——
   `restore` 会把我们藏的全组头像点亮，那就是「一堆头像」的头号成因。
   旧记录（第十二版）：
   消失＝浮绘选源判据永假＋误藏状态被跳过＋dropped 空窗（三处已补）；跳动＝无源帧搬旧 dy 滞后（已改按本帧组边界）；
   错位＝floatingRunAvatarTop high≤low 贴组首（已改贴组底）＋气泡四层内边距（富文本 4dp 已归一到 8dp）。
   102 测试绿。**待真机复核**：若仍见症状，先看导出日志里「头像未居底」事件与 `hiddenByUs` 分支。
3. UI 尺寸只进 `Miuix.kt`，不许新建第二套。
4. 气泡重绘：当前只统一数值策略，四层钩子尚未收成一层；下一步按文本类做测量对照，不扩散到所有消息类型。
