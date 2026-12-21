# SPDX-License-Identifier: GPL-3.0-or-later
"""附录 B 工作流字段自检。

规范（Sumicya/selfs GLOBAL.md 附录 B）要求每个仓的出包工作流具备固定字段。
这些字段以前靠人读、靠表上打分，漂了没人知道；这里逐条落成断言，本地与 CI 都跑。

判据（每条都能指回附录 B 的一句话）：
  1. name 跟文件名同且唯一；
  2. 开头注释写触发和产出；
  3. 顶层 env 有 SEGMENTS: '5' 与 CLEANUP_APPLY: 'true'；
  4. 每个 job 有并发组 <仓>-<用途> 与 cancel-in-progress: false；
  5. 清理 job：if: always()、与构建同组、调 tools/cleanup.py；
  6. 每个 job、每个 step 必须有中文 name；禁止无 name 的 uses / run；
  7. 产物步骤三件套：retention-days / if-no-files-found: error / overwrite: true；
  8. uses 一律钉 40 位 commit SHA（不许 @vN 裸引用）；
  9. 失败时步骤摘要固定三项列表：- 结论：……、- 命令： 后接行内代码、- 摘录： 后接 text 代码块。
  10. workflow 级锁覆盖完整 build+cleanup 周期，避免 cleanup 替换下一轮 pending build。

说明：第 8 条比附录 B 原文更严（原文只要求字段齐备，没规定 uses 的引用形式）。
钉 SHA 是为了防上游 tag 被移走导致构建输入漂移；它在汇报里标为「加严项」，不算附录 B 原文。

失败语义：任何一条不成立就打印「附录B<序号> …」并返回非 0，CI 直接挂。
不猜：只读 .github/workflows 下的文件，不做网络请求。
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
WORKFLOWS = ROOT / '.github' / 'workflows'
CJK = re.compile(r'[\u4e00-\u9fff]')
SHA = re.compile(r'^[0-9a-f]{40}$')


def check_file(path: Path) -> list[str]:
    bad: list[str] = []
    text = path.read_text(encoding='utf-8')
    lines = text.splitlines()
    stem = path.stem

    # 1 name 与文件名同且唯一
    names = [re.sub(r'^name:\s*', '', l).strip() for l in lines if re.match(r'^name:\s', l)]
    if len(names) != 1:
        bad.append(f'附录B1 {path.name} 顶层 name 必须恰好一个，实得 {len(names)}：{names}')
    elif names[0] != stem:
        bad.append(f'附录B1 {path.name} 的 name={names[0]!r} 与文件名 {stem!r} 不同')

    # 2 开头注释写触发与产出
    if not lines or not lines[0].startswith('#'):
        bad.append(f'附录B2 {path.name} 开头缺注释（要写触发和产出）')

    # 3 顶层 env
    if not re.search(r"^\s+SEGMENTS:\s*'5'\s*$", text, re.M):
        bad.append("附录B3 顶层 env 缺 SEGMENTS: '5'")
    if not re.search(r"^\s+CLEANUP_APPLY:\s*'true'\s*$", text, re.M):
        bad.append("附录B3 顶层 env 缺 CLEANUP_APPLY: 'true'")

    # 3a job 级锁只覆盖单个 job；workflow 级锁必须覆盖 build 与 cleanup 的完整周期。
    top_level = text.split("\njobs:", 1)[0]
    if not re.search(r"^concurrency:\s*\n\s+group:\s*\S+\s*\n\s+cancel-in-progress:\s*false\s*$", top_level, re.M):
        bad.append("附录B3a workflow 缺全流程并发锁（build + cleanup）")

    # 4 每个 job 都要有并发组与 cancel-in-progress: false
    # 只在 jobs: 段落里找 job —— on: 下的 push/workflow_dispatch 不是 job。
    jobs_at = next((i for i, l in enumerate(lines) if l.rstrip() == 'jobs:'), None)
    job_starts = [] if jobs_at is None else [
        i for i, l in enumerate(lines) if i > jobs_at and re.match(r'^  [A-Za-z0-9_-]+:\s*$', l)
    ]
    job_names = [lines[i].strip().rstrip(':') for i in job_starts]
    for i, start in enumerate(job_starts):
        end = job_starts[i + 1] if i + 1 < len(job_starts) else len(lines)
        block = '\n'.join(lines[start:end])
        job = job_names[i]
        group = re.search(r'^\s+group:\s*(\S+)\s*$', block, re.M)
        if not group:
            bad.append(f'附录B4 job `{job}` 缺并发组')
        if not re.search(r'cancel-in-progress:\s*false', block):
            bad.append(f'附录B4 job `{job}` 缺 cancel-in-progress: false')

    # 5 清理 job
    cleanup = [n for n in job_names if 'cleanup' in n]
    if not cleanup:
        bad.append('附录B5 没有清理 job')
    else:
        build_groups = set()
        for i, start in enumerate(job_starts):
            job = job_names[i]
            if 'cleanup' in job:
                continue
            end = job_starts[i + 1] if i + 1 < len(job_starts) else len(lines)
            g = re.search(r'^\s+group:\s*(\S+)\s*$', '\n'.join(lines[start:end]), re.M)
            if g:
                build_groups.add(g.group(1))
        for i, start in enumerate(job_starts):
            job = job_names[i]
            if 'cleanup' not in job:
                continue
            end = job_starts[i + 1] if i + 1 < len(job_starts) else len(lines)
            block = '\n'.join(lines[start:end])
            if 'if: always()' not in block:
                bad.append(f'附录B5 清理 job `{job}` 缺 if: always()')
            g = re.search(r'^\s+group:\s*(\S+)\s*$', block, re.M)
            if g and build_groups and g.group(1) not in build_groups:
                bad.append(
                    f'附录B5 清理 job `{job}` 的并发组 {g.group(1)!r} 与构建不同组'
                    f'（构建组：{sorted(build_groups)}）——不同组会在构建结束前就清理，删掉本次产物'
                )
            if 'tools/cleanup.py' not in block:
                bad.append(f'附录B5 清理 job `{job}` 没调 tools/cleanup.py')

    # 6 job/step 的 name 用中文
    # 6a 已有的 job/step name 必须是中文（with: 里的产物名不在其列）
    for m in re.finditer(r'^(  |      - )name:\s*(.+)$', text, re.M):
        value = m.group(2).strip().strip('"\'')
        if not CJK.search(value):
            bad.append(f'附录B6 job/step 的 name 不是中文：{value!r}')

    # 6b 每个 step 都必须有 name：禁止 `- uses:` / `- run:` 裸起头（附录 B 新规加严）
    for i, line in enumerate(lines):
        if re.match(r'^      - (uses|run):', line):
            bad.append(f'附录B6 第 {i + 1} 行步骤没有 name：{line.strip()[:60]}')

    # 6c 每个 job 都必须有 name
    for i, start in enumerate(job_starts):
        end = job_starts[i + 1] if i + 1 < len(job_starts) else len(lines)
        block = lines[start:end]
        if not any(re.match(r'^    name:\s*\S', b) for b in block):
            bad.append(f'附录B6 job `{job_names[i]}` 没有 name')

    # 7 产物三件套
    uploads = [m.start() for m in re.finditer(r'uses:\s*actions/upload-artifact@', text)]
    if not uploads:
        bad.append('附录B7 找不到 upload-artifact 步骤')
    for pos in uploads:
        tail = text[pos:]
        nxt = re.search(r'\n\s+- (name|uses|run):', tail[1:])
        block = tail if nxt is None else tail[:nxt.start() + 1]
        # 附录 B 现钉死 retention-days: 5（2026-12-19 规范换版），只断言键存在会漏掉值漂移。
        for key in ('retention-days: 5', 'if-no-files-found: error', 'overwrite: true'):
            if key not in block:
                bad.append(f'附录B7 上传产物缺 `{key}``')

    # 8 uses 钉 SHA
    for m in re.finditer(r'uses:\s*([^\s#]+)', text):
        ref = m.group(1)
        if '@' not in ref:
            bad.append(f'附录B8 uses 没有版本引用：{ref}')
            continue
        ver = ref.rsplit('@', 1)[1]
        if not SHA.match(ver):
            bad.append(f'附录B8 uses 未钉 40 位 SHA：{ref}（应写成 action@<commit-sha>  # vN）')

    # 9 失败时步骤摘要固定三项列表：结论、命令、摘录
    if re.search(r'if:\s*failure\(\)', text):
        if not all(k in text for k in ('结论：', '命令：', '摘录：')):
            bad.append('附录B9 有 if: failure() 步骤，但缺「结论／命令／摘录」三项列表摘要')

    if "if: failure()" in text:
        if 'GITHUB_STEP_SUMMARY' not in text or 'tail -n 12' not in text:
            bad.append('附录B9 失败摘要未写入 GITHUB_STEP_SUMMARY 或未摘录日志尾部')

    return bad


def main() -> int:
    files = sorted(WORKFLOWS.glob('*.yml')) + sorted(WORKFLOWS.glob('*.yaml'))
    if not files:
        print('.github/workflows 下没有工作流')
        return 1
    bad: list[str] = []
    for f in files:
        bad.extend(check_file(f))
    for line in bad:
        print(line)
    if bad:
        print(f'\n附录 B 自查不通过：{len(bad)} 处')
        return 1
    print(f'附录 B 自查通过：{len(files)} 个工作流逐条对齐')
    return 0


if __name__ == '__main__':
    sys.exit(main())
