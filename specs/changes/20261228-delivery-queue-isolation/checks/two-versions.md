# 退回旧控制器之前必须先排空

2026-12-29 在独立任务分支根目录运行。固定旧版为 #89 合入后的主干，逐文件从 Git 对象取出旧控制器并在独立解释器进程内加载。新控制器使用当前工作树。签名、合并、删除任务分支都发生在测试创建的临时 Git 仓库内。Actions、PR 与已公开附件的读取使用本地响应，未连接真实生产环境。

## 结果

```text
A pending, B separately signed and landed, both task branches deleted
old code would see B green alone, all 4 anchored fallback settings still track A and deny early C
missing A receipt held the barrier, exact A proved clearance, old code waits on C then accepts C success
```

A 尚在发布时，旧版看到 B 就可能判定结束。新控制器保留正式起点后，设为 `drain`、`off`、`observe` 或清空模式都先排空，不允许 C 提前合入。补入 A 的成功尝试，删除 A 的附件证明，仍不能解除限制。仅在 A 自身的完整证明可读后切回旧版。此时 C 仍需等待自己的成功尝试。没有在线切换版本。

## 复现

在包含基线对象和本次测试的工作区执行以下命令。

```sh
python3 -IB - <<'PY'
import sys, json, tempfile, os, subprocess, pathlib
from pathlib import Path
from unittest.mock import patch
from contextlib import redirect_stdout
import io

sys.path.insert(0,str(Path(".agents/scripts").resolve()))
from test_delivery_queue import SignedChain, DOC, SWIFT, d, q, release, TAG, APK
base="c7248c97960059c37fc4ece93d4c650faf5310e7"
old_controller = """
import sys, os, json
sys.path.insert(0,sys.argv[1])
import delivery_controller as c
from unittest.mock import patch
main,signers,repo,run,jobs=json.load(sys.stdin)
class Api:
    def pages(self,path,key=None):
        if path=='actions/workflows/ci.yml/runs?event=push&head_sha='+main:
            return [run]
        if path=='actions/runs/'+str(run['id'])+'/jobs':
            return jobs
        raise AssertionError(path)
ctrl=c.Controller.__new__(c.Controller)
ctrl.api=Api()
ctrl.repo=ctrl.api.repo=repo
ctrl.base=main
ctrl.signers=signers
ctrl.notify=lambda *a:None
with patch.object(c.release, "merged_pr", return_value=dict(number=2)):
    print("settled" if ctrl.settled() else "waiting")
"""
with tempfile.TemporaryDirectory() as old:
    root=Path(old)
    for path in d.git('ls-tree','-r','--name-only',base,'--','.agents/scripts').splitlines():
        if path.endswith('.py') and not path.startswith('.agents/scripts/test_') and Path(path).parent==Path('.agents/scripts'):
            (root/Path(path).name).write_bytes(subprocess.check_output(['git','show',base+':'+path]))
    f=SignedChain()
    f.setUp()
    try:
        def old_result(sha):
            run=f.api.runs[(sha,q.CI)][-1]
            job=f.api.jobs[run['id']]
            doc=json.dumps([sha,f.signers,f.api.repo,run,job]).encode()
            env=dict(f.env,DELIVERY_BOOTSTRAP=f.policy.anchor)
            return subprocess.check_output([sys.executable,'-IB','-c',old_controller,old],
                                           input=doc,env=env,timeout=15).decode().strip()
        with redirect_stdout(io.StringIO()):
            ah,data=f.signed("release",[f.source],"--policy","patch","--version","1.5.12","--code","162")
            a=f.land(ah,data)
            f.api.add(a,result=None,android=True)
            assert old_result(a)=="waiting"
            h,bdata=f.signed("doc",[DOC])
            assert f.read().candidate(h,bdata,d.paths(a,h))
            b=f.land(h,bdata)
            f.api.add(b)
            for branch in [data['branch'],bdata['branch']]:
                d.git('branch','-d',branch)
        print('A pending, B separately signed and landed, both task branches deleted')
        assert old_result(b)=='settled'
        with redirect_stdout(io.StringIO()):
            ch,cdata=f.signed("preview",[SWIFT])
        paths=d.paths(b,ch)
        assert f.read().candidate(ch,cdata,paths)
        for mode in ('drain','off','observe',''):
            policy=q.Policy.read(dict(DELIVERY_QUEUE_ANCHOR=f.policy.anchor,DELIVERY_QUEUE_MODE=mode))
            ledger=f.read(policy)
            assert ledger.policy.mode=='drain' and not ledger.clear and not ledger.gaps and not ledger.candidate(ch,cdata,paths)
            assert ledger.owner(a,'android').sha==a and [r.sha for r in ledger.pending]==[a]
        print('old code would see B green alone, all 4 anchored fallback settings still track A and deny early C')
        f.api.add(a,result='success',android=True,attempt=2)
        with patch.object(release,'metadata',side_effect=ValueError('missing record')):
            assert not f.read(policy).clear
        meta=dict(sha=a,code=data['code'],version=data['version'],previous=data['previous'],
                  changes=data['notes'],text='；'.join(data['notes']),sha256=APK)
        with patch.object(release,'metadata',return_value=meta) as read:
            ledger=f.read(policy)
            assert ledger.clear and not ledger.gaps and not ledger.pending,ledger.gaps
            read.assert_called_once_with(TAG,published_sha=a)
        assert old_result(b)=='settled'
        c=f.land(ch,cdata)
        f.api.add(c,result=None)
        assert old_result(c)=='waiting'
        f.api.add(c,result='success',attempt=2)
        assert old_result(c)=='settled'
        print('missing A receipt held the barrier, exact A proved clearance, old code waits on C then accepts C success')
    finally:
        f.doCleanups()
PY
```
