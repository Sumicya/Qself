# Qself

## 是什么

给 NT QQ 的一个 LSPosed 模块：**自由、简单、现代、原生**。装上即全部生效，不联网、没有第三方库、没有一个 `.so`。开关不在模块里，在 QQ 主页底栏胶囊旁边那颗玻璃圆钮里：点开是一整块玻璃大卡片，一行两张卡、画出来的 ✓/–/✗ 加一句描述（✗ = 这版 QQ 没装上），存进 QQ 自己的 SharedPreferences。

只对着一台机器写：QQ 9.2.10 · Android 16 · LSPosed 2.x（libxposed API 102）。类名、方法名全部写死，但每一个都在 CI 里拿真 dex 逐条核过（`tools/symbols.txt`，176 条）——换版本先看那张表红哪条，别猜。完整功能清单与代码结构见 `docs/features.md`，构建历史、本地核落点与类型检查命令（`tools/check.sh`）见 `CHANGELOG.md`。GPL-3.0-or-later：`LICENSE` 全文，APK 内附同一份；源自 [QAuxiliary](https://github.com/cinit/QAuxiliary) 的思路，代码全部重写。遵循 [Sumicya/selfs](https://github.com/Sumicya/selfs) 最新 GLOBAL.md。

## 从哪下

本仓不发版、不打 tag，包只从 GitHub Actions 的 artifact 取，保留 5 天（要登录 GitHub），产物名 `Qself-<五段版本>`。默认落到 `Download` 根：

```sh
cd /storage/emulated/0/Download
gh api repos/Sumicya/Qself/actions/artifacts --jq \
  '[.artifacts[] | select(.expired == false)] | sort_by(.created_at) | last | .id' \
  | xargs -I{} gh api repos/Sumicya/Qself/actions/artifacts/{}/zip > Qself.zip
unzip -o Qself.zip
```

按 artifact id 直取，不用 `gh run download`：后者绑「最新一次运行」，而最新一次可能被取消（同一分支连推两次会取消前一次），取到空目录；产物 id 是稳定的。`sort_by(.created_at) | last` 跳过 `expired: true`（接口不保证顺序）。这套命令与 Gself 同源，在那边验到「artifact id 取得到、`{id}/zip` 返回 302 到签名地址」，手机上未整套跑过。浏览器路径：`https://github.com/Sumicya/Qself/actions` 打开最近一次成功运行，页面底部「Artifacts」栏点名字下载。

## 怎么装

```sh
cd /storage/emulated/0/Download
su -c "pm install -r $(find . -maxdepth 2 -name 'Qself-*.apk' | head -1)"
```

LSPosed 里启用「Qself」，作用域已写死为 QQ，强行停止 QQ 再打开。主页底栏胶囊旁边那颗圆钮（右边放不下就在胶囊右上方）：点开勾选即时生效（钩子每次被调用都查开关）；已经浮起来的底栏、排好的输入行要点「重启 QQ」才复原。每个 QQ 进程启动时打一行日志，`logcat -s Qself` 或 LSPosed 管理器的日志页可见，形如 `Qself <版本> @ com.tencent.mobileqq ✓系统WebView ✓防撤回 … ✗某功能(NoSuchMethodException: …)`——✗ 是那个功能在这版 QQ 里找不到落点，其余不受影响，**把这一行贴回来就能修**。之后换 APK 直接覆盖安装；本仓不保存正式签名私钥，正式签名 APK 不能从本仓库自动推导。

## 怎么删

LSPosed 里停用或卸载 Qself，或 `su -c "pm uninstall sumicya.qself"`，强制停止 QQ 再打开即回原样。模块不写自己的文件；开关存在 QQ 的 SharedPreferences 里，清 QQ 数据或卸载 QQ 才连它一起走。
