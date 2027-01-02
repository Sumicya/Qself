#!/bin/bash
# 与 CI 共用 Gradle 及 JUnit；QSELF_VERSION 取已有的五段版本作本地验证，不上传产物。
set -euo pipefail
cd "$(dirname "$0")/.."
: "${QSELF_VERSION:?请设置已有产物的五段版本 QSELF_VERSION}"

python3 tools/deadcode.py
python3 tools/dimscan.py --self-test
python3 tools/dimscan.py
python3 tools/workflow_check.py
python3 tools/number_source.py --self-test
python3 tools/rewrite_invariant.py --self-test

# 对照改动前的类名、反射字段与设置键。CI 或本地提交后可传入原提交。
before=$(mktemp -d)
trap 'rm -rf -- "$before"' EXIT
git archive "${QSELF_BASE:-HEAD}" app/src/main/kotlin | tar -xf - -C "$before"
python3 tools/rewrite_invariant.py --root "$before/app/src/main/kotlin" --save "$before/baseline.json"
python3 tools/rewrite_invariant.py --check "$before/baseline.json"
if [ -n "$(git ls-files -- 检讨)" ] || [ -d 检讨 ]; then
    echo '检讨草稿请移出仓库。' >&2
    exit 1
fi
python3 -m unittest discover -s tools/tests -p 'test_*.py'
./gradlew --no-daemon "$@" :app:testDebugUnitTest :app:assembleDebug
python3 tools/check_apk.py
