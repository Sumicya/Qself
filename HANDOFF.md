# 交接记录：历史基线与当前状态

## 当前状态（2026-12-30；输入区职责拆分）

- main：`67f87690e6750ca6982f2a6f54ef55e30230107f` 起手；Qself 最新分支 `fix/qq-export-and-nick` 已快进合入，分支领先 2、落后 0，合入前 main 为 `e7217da591c532e81f99c79d1008d18d468da205`，合入后为 `67f87690e6750ca6982f2a6f54ef55e30230107f`。
- 本轮重构：`Input.kt` 保留布局钩子、消息列表下沉与面板玻璃；`NativeInput.kt` 接管 `InputDecoration`、`SendButtonPill`、`ButtonMargin`、`NativeInput` 和输入控件样式生命周期。只调整跨文件可见性，未改运行时判据。
- 行数（`wc -l`）：`Input.kt` 991→598；`NativeInput.kt` 0→404；合计 991→1002（+11）。性能未测。
- 验证：本地 `./tools/check.sh` 未运行；本轮 Actions 结果待完成。Android 真机未验证。
- 下一轮第一件事：核对本轮 Actions 构建与项目检查结果，再评估 `HomeTabBar.kt` 的职责边界是否适合拆分。


## Miuix 玻璃覆盖清单（2026-12-22）

- 已挂 `Glass`：聊天顶栏三胶囊、主页顶栏容器、主页底栏、聊天输入面板与输入框、设置面板、长按菜单、开关旋钮、文本/混合/语音/不支持消息气泡、二级页搜索框。
- 胶囊与描边仍由 `HeaderPillsDrawable` / `capsule()` 负责，不重复叠 `Glass`：二级页顶栏、搜索框外轮廓。
- 不挂：相机预览、WebView 内部、QQ 系统级弹窗——LSPosed 触不到，保持原生。
- 设计审计：无新增依赖；UI 颜色只来自 `Palette.roles()` 与 `Glass` 着色常量；`dimscan` 0；`dexcheck` 704 条符号 0 对不上。

## 当前状态（2026-12-22；组首 ID/称号恢复 / 导出目录修正）
- 组首 ID/称号：`RunVisibility` 现在同时继承 `native` 与 `lastWritten`，续条隐藏的 `GONE` 昵称根会在组首/关开关时恢复；`release()` 保留 `GONE` 账。105 项本地测试已过，真机未复验。
- 导出路径：只写 `Download/qq-diag.txt`；不再在 Download 下建子目录，也不再写 Android/data 副本。
- `qq-diag.zip` 实测：头为 #572、7,509,262 B；`连发合并=OFF`，最新启动段无 AIO 打开；39 条主线程异常来自 `com.fanhua...`，不是 Qself。不能据此宣称 UI 已修。
- 浮绘源缺失时不再点亮组首原生头像；绘制取当前 drawable，减少串图/闪动。真机未复验。


- README 下载命令已改为按 main + 未过期 + created_at 倒序选最新 artifact；旧命令在测试/文档 run 无产物时会拿错。
- `qq-diag.zip` 读证：`Version 26.12.22.6.565`，`22:06:34 +0800`，`连发合并=OFF`，`页面进入 透明0→1 200ms`；截图不是 569。


- 生效 selfs：`3ad5b85010998da66feea6cd4f25cae8793a37d8`，`GLOBAL.md` 19,258 B；本轮已按 §1 重查，main 与生效头相同。
- 测试已对齐浮动头像；README 29 行复核通过；真机暗带与浮绘位置仍未验证。


- 连发合并恢复浮绘头像：`RunAvatars/RunFloat` 整组只画一颗，居底、随组滚动；不再逐条保留头像。
- 昵称组件根与 slot 都登记，续条整块隐藏，等级/称号/昵称一起只留组首。
- `PageEnter` 改 Miuix 弹簧 `cubic-bezier(0.34,1.56,0.64,1)`、220/160ms，进页不再从 alpha 0 开始；聊天页祖先底色每次重扫，通知横幅插入后也不会复出暗带。
- 交付：main `86f8fa600c2062595a8bb513e1b2477cbfaa37c4`；run #569（ID `51075387997`）成功，产物 `Qself-26.12.22.9.569`，Artifact ID `17554436204`，zip 453,314 B，APK 986,309 B。

## 当前状态（2026-12-22；时间进气泡 / 头像不合并轮）

- 消息时间改为气泡内底部绘制：`BubbleStamp` 弱表，`NagramBubbleDrawable` 画文字，底部留 `STAMP_H_DP`；不再改兄弟视图的宽度/gravity。
- 连发组合并不再隐藏头像；每条消息保留原生头像，昵称只留组首。
- 称号/昵称样式草案：`docs/evidence/msg-nick-title-draft.svg`，未动 QQ 原生称号图标。
- 已知边界：气泡内时间由 `NagramBubbleDrawable` 绘制，关掉「气泡统一」时不会画；下一步补独立 overlay。
- 交付：main `54d759b25679c1f8863f4c1309155454cba27a17`；run #566（ID `51071613786`）成功，产物 `Qself-26.12.22.7.566`，Artifact ID `17553375437`，zip 437,201 B，APK 951,121 B。

## 当前状态（2026-12-22；气泡裁剪限定轮）

- 分支：`main`；规范仍为 `3ad5b85010998da66feea6cd4f25cae8793a37d8`（19,258 B）。上游已同步。
- 本轮：`BubbleSurface` 新增 `clipTarget`，`clipToOutline` 只作用于实际气泡子 View，避免裁掉尾巴/状态/昵称；无气泡子 View 时退回内容根。
- 验收：`./tools/check.sh` exit 0——106 Kotlin tests / 178 classes、deadcode 0、dimscan 0、不变量完好、Python 33。
- 交付：main `54385002c5124226d7acc2ebce0cf50279537e91`；run #564（ID `51039145329`）成功，产物 `Qself-26.12.22.5.564`，Artifact ID `17538132840`，zip 437,584 B，APK 952,529 B。
- 交付：main `e36c76e70b57f05b5c05f6e400b717acc769eec3`；run #565（ID `51042418079`）成功，产物 `Qself-26.12.22.6.565`，Artifact ID `17540576171`，zip 437,962 B，APK 953,329 B。
- 下一轮：等具体气泡现象/截图；按 Miuix 规范逐类修。

## 当前状态（2026-12-22；气泡裁剪轮）

- 分支：`main`；规范仍为 `3ad5b85010998da66feea6cd4f25cae8793a37d8`（19,258 B）。上游已同步。
- 本轮：`BubbleSurface` 设置 `ViewOutlineProvider` + `clipToOutline`，圆角与 `nagramBubbleRadii` 同源；子 View 不再画出气泡外。复用行仍先还原内层/引用树再清理。
- 设计依据：Miuix 圆角容器 + MD3E 表面角色色；玻璃只挂外层，内容由外层裁剪。
- 验收：`./tools/check.sh` exit 0——106 Kotlin tests / 178 classes、deadcode 0、dimscan 0、不变量完好、Python 33。
- 交付：main `7c0021bed20fb4d1c6c185bd6647b2825770b11b`；run #563（ID `51035821554`）成功，产物 `Qself-26.12.22.4.563`，Artifact ID `17537351619`，zip 437,430 B，APK 952,173 B。
- 未验证：真机。Ark 右侧按钮是否被裁需截图；若被裁，保留 `fitArkOverflow` 加宽。
- 下一轮：按设计规范继续补玻璃覆盖；把内层清零逐步迁到 QQ skin 钩子。

## 当前状态（2026-12-22；Glass 替换轮）

- 分支：`main`；规范仍为 `3ad5b85010998da66feea6cd4f25cae8793a37d8`（19,258 B）。上游已同步。
- 本轮：主页顶栏 `0x7f0a6cfa` 改用 `Glass`，状态栏渐变绘制器整套删除；聊天页安全区保持透明。
- 消息：`BubbleSurface` 复用行时先还原内层背景/边距/引用树，再按当前消息清理；玻璃气泡本身不变。
- 验收：`./tools/check.sh` exit 0——106 Kotlin tests / 177 classes、deadcode 0、dimscan 0、不变量完好、Python 33。
- 交付：main `7c70286bc9a26680034d0601602284c90c944267`；run #560（ID `51033851461`）成功，产物 `Qself-26.12.22.3.560`，Artifact ID `17536836340`，zip 436,963 B，APK 951,097 B。
- 未验证：真机。消息内层仍是逐 View 清理；「推广度」待具体缺失页面/消息类型清单。
- 下一轮：把内层清理从逐 View 改成 QQ skin 钩子，减少与原 UI 的冲突；按清单补玻璃覆盖。

## 当前状态（2026-12-22；状态栏策略轮）

- 分支：`main`；规范仍为 `3ad5b85010998da66feea6cd4f25cae8793a37d8`（19,258 B）。`origin/main` 无新提交，上游已同步。
- 本轮：主页保留 QQ 完整安全区（167px）；聊天 AIO 安全区保留高度、背景透明；二级页同步。`safeTopWithShift` 只允许额外下移，不再压安全区。
- 另修：`BubbleSurface` 复用同一行时，上一条消息对引用树做的隐藏与边距没有还回去，隐藏条会粘到下一条消息上。
- 验收：`./tools/check.sh` exit 0——108 Kotlin tests / 178 classes、deadcode 0、dimscan 0、不变量完好、Python 33。
- 交付：main `27b23f7a6bb9d9806ef4331403c3aac55f8d5fbb` 已推送；run #559（ID `51031184314`）成功，产物 `Qself-26.12.22.2.559`，Artifact ID `17536025581`，zip 439,271 B，APK 955,913 B。
- 未验证：真机；主页顶部仍是 `StatusFadeDrawable` 渐变，尚未换 Glass；消息自绘其余症状待截图。
- 下一轮：c 方案继续，先定 MD3E 取色来源（系统角色色 / 壁纸自取色）与消息气泡策略（自绘 / 原生）。

## 当前状态（2026-12-22；子系统重写轮）

- 分支：`main`，起手 HEAD `4e6e9922`；按 GLOBAL §7「已在 main 上修改时禁止新建分支」直接改 main。
- 生效规范：`3ad5b85010998da66feea6cd4f25cae8793a37d8`（`GLOBAL.md` 19,258 B，2026-12-21T13:41:01Z）。
- 本轮按用户选择重写三个子系统：连发头像移除浮绘 overlay，只保留组内最后一条原生头像；气泡内边距收成单一 `edgePx`，内层全归零；玻璃录制统一 `BackdropRecorder.record` 配对并删除 `Glass.busy`。
- 验收：`./tools/check.sh` exit 0——108 Kotlin tests / 178 classes、deadcode 问题 0、dimscan 自检 19/19 实扫 0、附录 B 通过、号源自检 19/19、重写不变量 9/9、Python 33 项 OK。主码 13,231 → 12,649 行。
- 测试调整：删除 5 个只覆盖已移除浮绘函数的断言，新增「只有藏头像的行才收紧高度」1 条；保留原生头像规则与续条高度测试。
- 交付：main `e2126e89f3982986814faf5c980d9c35110cdac0` 已推送；run #558（ID `50986296970`）成功，产物 `Qself-26.12.22.1.558`，Artifact ID `17516851640`，zip 439,327 B，APK 955,989 B。
- 未验证：Android 真机视觉与触控。
- 下一轮第一件事：安装最新 artifact，按截图复核连发组头像、气泡高度与顶栏玻璃；有症状再按子系统回改。

## 当前状态（2026-12-22；重构轮）

- 分支：`main`，起手 HEAD `4e6e9922`；本轮按 GLOBAL §7「已在 main 上修改时禁止新建分支」直接改 main，未推送。
- 生效规范：`3ad5b85010998da66feea6cd4f25cae8793a37d8`（`GLOBAL.md` 19,258 B，2026-12-21T13:41:01Z）。上一轮记录的 `9f58b1c` 已过期。
- 本轮：`Looks.kt` 的 `looks()` 由约 200 行顺序安装体拆成 11 个按落点命名的私有安装函数；钩子顺序、开关判据与副作用不变。`README.md` 按新规范重写为 29 行，下载命令改用 `gh api` 取 build 工作流最近一次成功运行及 artifact。
- 验收：`./tools/check.sh` exit 0——112 Kotlin tests / 184 classes、deadcode 问题 0、dimscan 自检 19/19 实扫 0、附录 B 通过、号源自检 19/19、重写不变量 9/9、Python 33 项 OK。主码 `wc -l` 13,166 → 13,231；`Looks.kt` 353 → 418，`looks()` 200 → 15；`README.md` 29 行。
- 未验证：Android 真机视觉与触控（本轮只搬函数，不改运行时取值与钩子顺序）。
- 下一轮第一件事：确认「重构重写」范围——继续按文件拆分（`Input.kt` 991、`HomeTabBar.kt` 833、`MessageBubbleLayout.kt` 769、`HeaderStyle.kt` 718、`KernelBar.kt` 682），还是重写玻璃/连发头像/气泡三个子系统；后者需要真机症状或导出日志。

## 当前状态（2026-12-21；规范对齐轮，本地闸门全绿）

- 分支：`arena/8da677b2-qself`。本轮起手先把本地从 `b5188d0` 快进到远端 `683e0034`，再按 §7 并入 `origin/main`（`ca3ccdcf`…`0a229481` 五笔，17:52–18:04 +08:00），合并提交 `d74f563f`：HomeTopBar、MessageRun、RunAvatarOverlay 冲突取 main 侧——较新且 run #551/#553/#554 已验，会话侧三笔（47477830、9b253994、683e0034）的非冲突部分保留；CHANGELOG 三方条目按时间倒序全保。
- 本轮按生效规范 `9f58b1c` 执行四件事（单笔提交）：① README 二级标题改 `## 从哪下`、`## 怎么装`、`## 怎么删`，末行原样 `规范：https://github.com/Sumicya/selfs/blob/main/GLOBAL.md`（54 行、2,383 B）；② build.yml 构建 job name「出包」→「构建」；③ 失败摘要由三行纯文本改规定三项 Markdown 列表（`- 结论：……`、`- 命令：` 行内代码、`- 摘录：` text 代码块），workflow_check 措辞同步（断言逻辑未动）；④ dimscan／number_source／rewrite_invariant 自检输出 ✓✗ → 文字「通过／失败」。另恢复 `ccfc3e32` 意外丢失的 tools/check.sh 执行位（仅 mode，无内容改动）。
- 验收读数（2026-12-21，复算 `./tools/check.sh`，exit 0）：112 Kotlin tests / 184 classes；deadcode 问题 0 处；dimscan 自检 19/19、实扫 0 处；附录 B 自查通过；号源自检 19/19；重写不变量 9/9；Python 33 项 OK。主码 `wc -l` 13,166。
- 规范基线换版（按生效版 §1 口径，2026-12-21 19:20:02 +08:00 采样）：selfs 无 open 规范 PR，`main` 与 `arena/a9ad8f17-selfs` 同为 `9f58b1cc643bd60db09539e1b4f18e3e59b681ca`（2026-12-21T10:59:40Z），`GLOBAL.md` 19,099 B。复算：`gh api repos/Sumicya/selfs/contents/GLOBAL.md?ref=9f58b1cc643bd60db09539e1b4f18e3e59b681ca -H 'Accept: application/vnd.github.raw' | wc -c`。
- 最近一次 CI 交付（main 侧，早于本轮推送）：run #554 成功，产物 `Qself-26.12.21.3.554`，Artifact ID `17426611875`，454,650 B（明细见 CHANGELOG 26.12.21「修复顶栏安全区」条）。本轮推送后的 CI 结果待运行出来后按实际读数补记。
- 未验证：Android 真机视觉与 QQ 运行时行为（本轮为文档／工作流／工具输出对齐，不改运行时取值；CI 出包成功即本轮验收，按任务约定不加测试）。

## 历史交接快照（截至 2026-12-16；下文提到的旧分支状态不代表当前状态）


代码分支 `main` 已通过 PR #14（head `f8c99bba805eb61b43a63b64474d6d1763dbb5d7`）合入，merge commit `46bdf4af6175454ca9115b4697ac2c85d6a046ab`（2026-12-17T04:57:59Z）。本交接文档更新在未合并的文档分支 `refactor/qself-finalize`；未发版、未打 tag、未新建 PR。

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
