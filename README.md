# Qself

## 是什么
Qself 是给 NT QQ 使用的 LSPosed 模块，改造消息外观、连发合并、时间标签、头像圆角、输入栏、底栏和通知；不替代 QQ，开关只表示配置状态，效果以设备为准。

仅针对仓库锁定的 QQ 构建、Android 平台与 libxposed 接口；QQ 更新后需重核反射落点。部分功能需重新进入页面或重启 QQ。「系统 WebView」「停止统计上报」默认关闭，开启曾观察到掉线。模块不联网、不含原生 `.so`；许可证 GPL-3.0-or-later，第三方来源见 [NOTICE](third_party/NOTICE.md)，全文见 [LICENSE](LICENSE)。

## 从哪下
在 Termux 登录 GitHub CLI 后执行，取 build 工作流最近一次成功运行的 APK：

```sh
( set -e; RUN_ID=$(gh api "repos/Sumicya/Qself/actions/workflows/build.yml/runs?branch=main&status=success&per_page=1" --jq '.workflow_runs[0].id'); AID=$(gh api "repos/Sumicya/Qself/actions/runs/$RUN_ID/artifacts" --jq '.artifacts[0].id'); D=/storage/emulated/0/Download/Qself; rm -rf "$D"; mkdir -p "$D"; gh api "repos/Sumicya/Qself/actions/artifacts/$AID/zip" > "$D/qself.zip"; unzip -o "$D/qself.zip" -d "$D"; find "$D" -name '*.apk' )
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
