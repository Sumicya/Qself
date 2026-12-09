## 2026-12-09　对齐规范：脚本归位 tools/、补 CHANGELOG 与盲区清单、版本改五段号源（Kotlin 源码 0 行改动）

读证（§4）：`Sumicya/selfs` 无 open 规范 PR，生效提交＝`main` 的 `c84adc066e`，`GLOBAL.md`
10,322 B（sha256 前缀 `9fc866bc8612b1e2`，2026-12-09 19:45 +08:00 取样）。上游：源自
[QAuxiliary](https://github.com/cinit/QAuxiliary) 只留思路，代码全部重写（2026-11 起）；本轮
改动只动构建与文档，`app/src/main/kotlin` 一行未动。

- §10 脚本只进 `tools/`：`ci/check.sh` → `tools/check.sh`（内容不动，脚本按 `dirname $0` 自适配）；
  `.github/scripts/cleanup.py` → `tools/cleanup.py`，并换成 Gself 已修过的单档版——删掉等待循环
  （旧版取消超限运行后 15×2s 轮询等完成，§9 禁 sleep 和手写循环等人）、号源判据从「总序号＝run_number」
  改为「总序号≤来源 run_number」（§13 新口径：旧判据会把五段产物当违规当场删掉）；顺带清掉 docstring
  里指向本仓不存在工作流（`pr-check.yml`）与不存在的规范号（R6／b0594d3／a8787a8）的旧口径。
  `ci/`、`.github/scripts/` 目录清零。
- §13 号源：版本从 `yy.m.d.run_number` 改五段 `yy.m.d.当日号.总序号`。新增 `tools/version.py`
  （自 Gself 移植，前缀改 Qself、环境变量改 `QSELF_*`）：号源＝进包路径树指纹（产物哈希的构建前
  代理），总序号＝最新产物名总序号＋1，无五段产物从 1 起；`QSELF_VERSION_CODE` 取 run_number 保单调
  （Android 拒绝 versionCode 回退；Gself 原版此处 docstring 与代码相悖，移植时取正确值）。
  `app/build.gradle.kts` 的 versionCode 改读 `QSELF_VERSION_CODE`。
- 工作流：`name: Build` → `build`（附录 B：name 跟文件名同且唯一）；push 加 `paths-ignore`
  （`**.md`／`LICENSE`／`.gitignore` 不再触发拼装 390 MB 的 QQ 包）；删 `pull_request` 触发
  （push 与 PR 对同一提交双跑，纯浪费）；job／step 补中文名；清理 job 改调 `tools/cleanup.py`
  （原来调 `.github/scripts/cleanup.py`）；产物名 `Qself-<五段版本>`。
- §15 README 砍成四件事（是什么／从哪下／怎么装／怎么删）：功能清单移 `docs/features.md`、
  结构与核落点命令移本文件；补上原来没有的「怎么删」。全仓 `TODO` 0 处。
- 附录 C：新增 `tools/blindspots.json`（三类 excluded 3 条／deferred 2 条／open_questions 1 条，
  路径全部真实存在，本地实跑校验通过）。
- §11：新增 `tools/deadcode.py`（自 Gself 移植并修两处误报：`@Test` 与声明同一行漏豁免、
  Python dunder 协议名按死码误报——两处都在本仓实测暴露，4 条 @Test 同行 + 1 条 dexcheck.py 的
  `__init__`，修后本仓实跑 0 残留），接进 CI（apk 作业先扫后建）。
- 附录 D：APK 内补 `app/src/main/assets/LICENSE`（GPL-3.0 全文 35,149 B，包内附一份）。
- 真机未验证；CI 改动待推后首次运行验证（dex 作业拼 QQ 包、apk 作业取号出包）。本地已验证：
  `python3 tools/deadcode.py` 0 残留、`bash -n tools/check.sh` 语法通过、工作流 YAML 解析通过、
  全部 `tools/*.py` 编译通过。

## 本地核落点与类型检查（自 README 移出，命令原样）

```sh
git clone --depth 1 https://github.com/Sumicya/qqapk q && cat q/qq.a* > qq.apk && rm -rf q
python3 tools/dexcheck.py --apk qq.apk --lint app/src/main/kotlin     # 176 条全绿才算数
python3 tools/dexq.py qq.apk com.tencent.mobileqq.aio.input.reply.i   # 某个类里每个方法用到什么
bash tools/check.sh                                                  # 无 SDK 时的类型检查 + 跑 ProtoTest
python3 tools/deadcode.py                                            # 残留扫描，非 0 即挂
```

`tools/check.sh` 第一次跑会把 kotlinc（npm）、JRE（PyPI jdk4py）、android.jar、libxposed
源码拉到 `~/.cache/qself-tc`，之后增量。本仓历史（2026-11 建仓至 2026-12-08）见 git log；
变更记录自本条起记。
