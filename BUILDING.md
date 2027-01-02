# 本地构建与验证

准备 Git、Bash、Temurin 27、Python 3.15（含 `venv`）和 Android SDK 的 `platforms;android-37.2`、`build-tools;37.0.0`。设置 `JAVA_HOME` 与 `ANDROID_HOME`。Gradle Wrapper 核对发行包 SHA-256，AGP 内置 Kotlin 沿用 Java 21 字节码目标。安装下限为 API 36。

在仓库根目录执行。下面的版本号取自已有包，只用于本地测试。正式构建由 Actions 取号。

```sh
export QSELF_VERSION=26.12.22.9.569
bash tools/check.sh
bash tools/check-shaders.sh
python3 tools/check_apk.py  # 单独复验已有包，check.sh 出包后也会执行
```

`check.sh` 在运行 Python 测试和 Gradle 前，按 `QSELF_BASE`（默认 `HEAD`）核对类名、字段、方法与设置键。单元测试报告在 `app/build/reports/tests/testDebugUnitTest/`。着色器检查在独立虚拟环境里用 Skia CPU 编译，Linux 需要 `libegl1` 和 `libgl1`。工作流还会核对指定 QQ 版本；本地构建无法确认真机触摸、角标恢复与 GPU 效果。
