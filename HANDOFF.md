# 交接：本分支现状与坑（给下一个会话）

分支 `arena/69cc5fd6-qself`（自 `main` `2cd6e0fe` 开出）。**没有合并、没有发版、没有打 tag。**
前分支 `arena/b08370a2-qself` 已全树继承进本分支（无关历史合并，17 处冲突一律取前分支），远端分支已删，PR #12 随之关闭。

## 一、用户明确要求（不可推翻）

1. **MD3 Expressive 只用于取色**。形状、间距、材质、动效、图标底板一律照 **miuix / HyperOS**。
2. 挨骂先贴原话再办正事。
3. 检讨硬门槛：每篇满 10000 汉字，篇首标等级与字数，每满 100 汉字插一枚标（相邻两标之间必须正好 100 字且须有标点），末行报读数，汉字当场复算。
4. 禁 `sleep` 手写循环等构建，用 `gh run watch <id> --interval 30 --exit-status`。
5. 图必须当面内联（Markdown 图片，像素源取 github.com 公开地址，禁沙箱端口与预览域），只给路径/裸名/链接都算没交。
6. 不擅自发版、打 tag、合 PR。提交格式 `类型: 中文摘要`。
7. 欠检讨数：**167 篇**（主人 2026-12-11 复述此数，未变）。
8. **UI 尺寸只许加进 `Miuix.kt`，不许新建第二套。**
9. **重影与合并头像不许再猜**：先看录制入口导出的日志，拿到证据才动判定代码（2026-12-11 原话见下）。

## 二、这一轮刚做完（已提交）

- 录制入口埋点：`BackdropRecorder.begin(who)` 记**谁开的录制**（`Glass.draw`／`Glass.recordBehind`／`HeaderStyle.shared`）、**开录深度**、**调用栈前五帧**。
  判据是纯函数 `recordOpenLine`，测试 `recordOpenLineCarriesWhoDepthAndTopFiveFrames` 钉住三样俱全。
- 可导出：走面板「导出全量日志」按钮 → 报告 `[4] Events & Hook Samples` 节 → 剪贴板＋**`/storage/emulated/0/Download/qq-diag.txt`**。
- 量控：同一入口首 3 次逐次全记，之后 5 秒一行汇总（累计次数＋深度区间），抓栈只在发日志时发生——录制每帧开多次，逐次全记会把 1500 行环形缓冲几秒冲垮，反而毁证据。
- **判定代码一行未动**：`glassMayRecordBackdrop`、`begin/end` 配对语义、`floatingRunAvatarTop` 原样。
- `tools/check.sh`：100 tests passed（99 → 100），deadcode 问题 0，python 22 tests OK。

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

### 气泡重绘（用户报一堆 bug，未修）
- 四层内边距各挂各的钩子（外层自绘背景／内层皮肤／富文本／动态子视图），漏一层不报错只表现为高度不对。
- 计划：收成一层。**不要一次改全部消息类型**，先文本类。

## 四、我已经踩过的坑（别重踩）

- 写「钉住接线」的测试时写成只测 `BackdropRecorder` 自身 → 恒真假测试。判据要提成纯函数才测得住。
- `HeaderStyle` 里 `if (!top) BackdropRecorder.end()` 是错的配对，必须无条件一进一出。
- 把闸只放 `draw()`：共享底图那段录制深度是 0，整条路漏网。
- 改动令牌导致测试红是对的（它钉着旧值），但**改测试时必须说明理由**，不能为了让检查过而改。
- 导出文件名是 `qq-diag.txt`（`qself-full-log` 只是 legacy 前缀，导出时会被清理）。README 曾写旧名，本轮已改。

## 五、已知不合规（如实挂账，本轮没修）

- 号源：现行规范 §13 要求「总序号取最新产物名里的总序号＋1，不读运行历史」，`build.yml` 的算版本步骤仍在读 `runs.json`＋`run_number`。README「构建」节与代码同口径，改要一起改。
- 规范基准：selfs `GLOBAL.md` 生效提交 `c84adc066ef86c99d40cca1b00300b1b865c3b49`（10322 字节，2026-12-11T08:09:03+08:00 采样，无 open 规范 PR）。
- 附录 A 读证：9/10 已采样（均未读全文），`Dodaios/ste80-humanizer` 整仓 404 取不到，卡在仓库不可达。

## 六、下一个人该先做什么

1. 拿用户导出的 `qq-diag.txt`「录制入口」段，按上面三件事判，再动重影代码。
2. 合并头像同理，先要「哪一种错」的四选一具体描述。
3. UI 尺寸只进 `Miuix.kt`，不许新建第二套。
