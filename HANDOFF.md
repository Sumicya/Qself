# 交接：本分支现状与坑（给下一个会话）

分支 `arena/b08370a2-qself`，PR #12。**没有合并、没有发版、没有打 tag。**

## 一、用户明确要求（不可推翻）

1. **MD3 Expressive 只用于取色**。形状、间距、材质、动效、图标底板一律照 **miuix / HyperOS**。
2. 挨骂先贴原话再办正事。
3. 检讨硬门槛：每篇满 10000 汉字，篇首标等级与字数，每满 100 汉字插一枚标（相邻两标之间必须正好 100 字且须有标点），末行报读数，汉字当场复算。
4. 禁 `sleep` 手写循环等构建，用 `gh run watch <id> --interval 30 --exit-status`。
5. 图必须当面内联（Markdown 图片），只给路径/裸名/链接都算没交。
6. 不擅自发版、打 tag、合 PR。提交格式 `类型: 中文摘要`。
7. 欠检讨数：**167 篇**（含本轮罚 15）。

## 二、已确认的技术事实（别再重新怀疑）

### 重影（改了两次仍未修好）
- 已证：`Glass.recordBehind` 把兄弟视图 `draw()` 进底图，兄弟带玻璃就重入。
- 已修但仍可能没修好：闸在 `Glass.draw()` + 闸在 `recordBehind` 入口 + `HeaderPillsDrawable` 共享底图录制显式占一层。
- **未验证**：用户装 3 次仍报重影。**下一次不要再猜**，先加可导出日志（谁开录制、深度、调用栈前五帧），让日志说话。
- 判据纯函数 `glassMayRecordBackdrop(recordingAllowed, busy)`，测试 `aGlassInsideSomeoneElsesBackdropRecordingNeverStartsItsOwn` 验过会红。

### 合并头像（改三次仍是 bug）
- 已修：`floatingRunAvatarTop` 下界夹取（旧实现会算到组首之上，验过会红）；遮罩层改画 drawable。
- **仍未验**：用户报还是 bug。下一次先问清「压到别人气泡上 / 头像消失 / 跳动 / 位置对但静态时错位」是哪一种，再动。

### 气泡重绘（用户报一堆 bug，未修）
- 四层内边距各挂各的钩子（外层自绘背景 / 内层皮肤 / 富文本 / 动态子视图），漏一层不报错只表现为高度不对。
- 计划：收成一层。**不要一次改全部消息类型**，先文本类。

## 三、这一轮刚做完（未提交）

- 新增 `Miuix.kt`：形状/间距/材质/动效令牌单一源（`CARD_DP=18`、`BAR_DP=24`、`BUBBLE_PAD_DP=8`、`AVATAR_RADIUS_PERCENT=34`、`spring()`）。
- 把 `HeaderStyle` 的 23dp、`MessageRun` 的 17dp/5dp、`HomeTabBar` 的 64dp、`ChatHeaderHooks` 与 `SecNavStyle` 的 2/4/8/12/16/24dp、头像 20% 全部接到令牌。
- `ProtoTest` 默认值断言改为跟令牌走。
- `tools/check.sh` → 99 tests passed，问题 **0**。

## 四、下一个人该先做什么

1. 先问用户：重影是**整页**还是**只有某一层**（顶栏 / 设置入口 / 底栏），并要一张新截图。别再盲改。
2. 合并头像同理，要「哪一种错」的具体描述。
3. UI 按 miuix 落地时，**不要新建第二套尺寸**，只往 `Miuix.kt` 加语义名。

## 五、我已经踩过的坑（别重踩）

- 写「钉住接线」的测试时写成只测 `BackdropRecorder` 自身 → 恒真假测试。判据要提成纯函数才测得住。
- `HeaderStyle` 里 `if (!top) BackdropRecorder.end()` 是错的配对，必须无条件一进一出。
- 把闸只放 `draw()`：共享底图那段录制深度是 0，整条路漏网。
- 改动令牌导致测试红是对的（它钉着旧值），但**改测试时必须说明理由**，不能为了让检查过而改。
