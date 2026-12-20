# Qself

## 是什么

Qself 是给 NT QQ 使用的 LSPosed 模块，提供消息外观、连发合并、时间标签、头像圆角、输入栏、底栏和通知等界面改造。模块不替代 QQ；功能开关表示配置状态，不代表效果已经在设备上验证。

当前仅针对仓库锁定的 QQ 构建、Android 平台与 libxposed 接口。其他 QQ 构建或系统组合未经验证；QQ 更新后必须重新核对反射落点。部分功能需要重新进入页面或重启 QQ。「系统 WebView」和「停止统计上报」默认关闭，曾观察到开启后 QQ 掉线。模块不联网、不包含原生 `.so`，运行时不依赖第三方库。

许可证为 GPL-3.0-or-later；第三方来源见 [NOTICE](third_party/NOTICE.md)，许可全文见 [LICENSE](LICENSE)。

## 下载

在 Termux 安装并登录 GitHub CLI（`gh auth login`），下载当前重构分支最近一次成功构建：

```sh
BRANCH=main
RUN_ID=$(gh run list -R Sumicya/Qself --workflow build.yml --branch "$BRANCH" --status success --limit 1 --json databaseId --jq '.[0].databaseId')
test -n "$RUN_ID"
D=/storage/emulated/0/Download/Qself
rm -rf "$D"
mkdir -p "$D"
gh run download "$RUN_ID" -R Sumicya/Qself -D "$D"
find "$D" -type f -name '*.apk' -print
```

也可以打开 [GitHub Actions 的 build 工作流](https://github.com/Sumicya/Qself/actions/workflows/build.yml)，选择该分支最近一次成功运行，在 Artifacts 中下载 APK。不要从全仓 artifact 列表猜测「最新」包。

## 安装

有 root 时，在 Termux 执行：

```sh
D=/storage/emulated/0/Download/Qself
APK=$(find "$D" -type f -name '*.apk' -print -quit)
test -n "$APK"
su -c "pm install -r '$APK'"
su -c 'am force-stop com.tencent.mobileqq'
```

没有 root 时，在文件管理器中打开下载的 APK 安装。随后在 LSPosed 中启用 Qself，确认作用域为 QQ，再强行停止并重新打开 QQ。安装日志可用 `logcat -s Qself` 查看；某项显示安装失败时，其余独立功能仍可继续工作。

## 卸载

先在 LSPosed 中停用 Qself，再执行：

```sh
su -c 'am force-stop com.tencent.mobileqq'
su -c 'pm uninstall sumicya.qself'
rm -rf /storage/emulated/0/Download/Qself
```

也可以在 Android 应用设置中卸载 Qself，并在 LSPosed 中移除模块启用状态。

遵循 [Sumicya/selfs](https://github.com/Sumicya/selfs) 的最新 [GLOBAL.md](https://github.com/Sumicya/selfs/blob/fda5eb617926f0ddf76a37fbd70d0e73de6d53f9/GLOBAL.md)。
