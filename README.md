# Qself

## 是什么
Qself 是给 NT QQ 使用的 LSPosed 模块，改造消息外观、连发合并、时间标签、头像圆角、输入栏、底栏和通知；不替代 QQ，开关只表示配置状态，效果以设备为准。开发者见[本地构建与验证](BUILDING.md)。

仅针对仓库锁定的 QQ 构建、Android 平台与 libxposed 接口；QQ 更新后需重核反射落点。部分功能需重新进入页面或重启 QQ。「系统 WebView」「停止统计上报」默认关闭，开启曾观察到掉线。模块不联网、不含原生 `.so`；许可证 GPL-3.0-or-later，第三方来源见 [NOTICE](third_party/NOTICE.md)，全文见 [LICENSE](LICENSE)。

## 从哪下
在 Termux 登录 GitHub CLI 后执行，取 main 上最新未过期的 APK 产物：

```sh
( set -e; D=/storage/emulated/0/Download/Qself; AID=$(gh api "repos/Sumicya/Qself/actions/artifacts?per_page=100" --jq '[.artifacts[] | select(.expired == false and .workflow_run.head_branch == "main")] | sort_by(.created_at) | reverse | .[0].id'); test -n "$AID"; rm -rf "$D"; mkdir -p "$D"; gh api "repos/Sumicya/Qself/actions/artifacts/$AID/zip" > "$D/qself.zip"; unzip -t "$D/qself.zip" >/dev/null; unzip -o "$D/qself.zip" -d "$D" >/dev/null; find "$D" -name '*.apk' -print )
```

## 怎么装
有 root 时在 Termux 执行；无 root 时在文件管理器打开 APK 安装，再在 LSPosed 启用 Qself、作用域选 QQ，强行停止后重开 QQ。安装日志用 `logcat -s Qself` 查看。

```sh
( set -e; APK=$(find /storage/emulated/0/Download/Qself -name '*.apk' -print -quit); test -n "$APK"; su -c "pm install -r '$APK'"; su -c 'am force-stop com.tencent.mobileqq' )
```

## 怎么删
先在 LSPosed 停用 Qself，再执行：

```sh
su -c 'am force-stop com.tencent.mobileqq'; su -c 'pm uninstall sumicya.qself'; rm -rf /storage/emulated/0/Download/Qself
```

规范：https://github.com/Sumicya/selfs/blob/main/GLOBAL.md
