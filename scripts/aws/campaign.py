#!/usr/bin/env python3
"""Run isolated assignment consistency fixtures or the full experiment matrix."""
import argparse
import hashlib
import json
import shlex
import subprocess
import sys
from pathlib import Path
from environment import AWS, ROOT, load_outputs, login_script, matrix, render, token


def operate(action, plan, profile, log):
    with log.open('w') as stream:
        subprocess.run([sys.executable,str(ROOT/'scripts/aws/environment.py'),action,'--plan',str(plan),'--profile',profile],cwd=ROOT,stdout=stream,stderr=subprocess.STDOUT,check=True)


def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('action',choices=['consistency','matrix'])
    p.add_argument('--outputs',type=Path,required=True);p.add_argument('--dest',type=Path,required=True)
    p.add_argument('--profile',default='default');p.add_argument('--app-tag',required=True);p.add_argument('--app-commit',required=True)
    p.add_argument('--test-tag');p.add_argument('--requests',type=int,default=1000);p.add_argument('--threads',type=int,default=32)
    p.add_argument('--hot-keys',type=int,default=10);p.add_argument('--seed',type=int,default=42)
    p.add_argument('--resume',action='store_true',help='Skip only already collected runs; incomplete plans require inspection')
    a=p.parse_args();a.dest=a.dest.resolve();out=load_outputs(a.outputs);aws=AWS(out,a.profile);aws.identity()
    a.dest.mkdir(parents=True,exist_ok=True)
    if a.action=='consistency':
        if not a.test_tag:p.error('--test-tag is required for consistency')
        token(a.test_tag);test_image=out['repositories']['load-test']+':'+a.test_tag
        origins=','.join(out['database_nodes'][n]['private_origin'] for n in sorted(out['database_nodes']))
        cases=[('lf-w5','leader-follower',1,5),('lf-w1','leader-follower',1,1),('ll-w5','leaderless',1,5)]
        evidence=[]
        for case,mode,r,w in cases:
            plan=a.dest/('consistency-'+case)
            row=dict(run_id=case,database=mode,N='5',R=str(r),W=str(w),write_percent='10',read_percent='90')
            render(out,a.app_tag,a.app_commit,plan.name,row,plan,100,4,2,a.seed,60000)
            print('Deploying consistency fixture '+case,flush=True)
            operate('deploy',plan,a.profile,plan/'deploy.log')
            command=login_script(out)+'docker pull '+shlex.quote(test_image)+' >/dev/null\n'
            command+='docker run --rm --memory 512m -e '+shlex.quote('TEST_NODE_URLS='+origins)+' '+shlex.quote(test_image)+' '+shlex.quote(case)
            result=aws.remote(out['load_client']['instance_id'],command,timeout=180)
            (plan/'evidence.jsonl').write_text(result)
            records=[json.loads(line) for line in result.splitlines() if line.startswith('{')]
            expected={'lf-w5':{'LF-1','LF-2'},'lf-w1':{'LF-3'},'ll-w5':{'LL-1'}}[case]
            if {r['case'] for r in records}!=expected:raise ValueError('Missing consistency evidence for '+case)
            evidence.extend(records);print('Passed '+case,flush=True)
        manifest={'passed':True,'cases':evidence,'app_commit':a.app_commit,'app_tag':a.app_tag,'test_image':test_image,
            'test_image_metadata':aws.call('ecr','describe-images','--repository-name',out['repositories']['load-test'].split('/',1)[1],'--image-ids','imageTag='+a.test_tag),
            'test_source_sha256':hashlib.sha256((ROOT/'tests/consistency/src/main/java/com/cs6650/consistency/ConsistencyProbe.java').read_bytes()).hexdigest()}
        (a.dest/'consistency.json').write_text(json.dumps(manifest,indent=2)+'\n');print('All four consistency cases passed',flush=True);return
    gate=json.loads((a.dest/'consistency.json').read_text())
    if not gate.get('passed') or gate['app_commit']!=a.app_commit or gate['app_tag']!=a.app_tag:raise ValueError('Complete consistency checks for these application images first')
    settings={'app_commit':a.app_commit,'app_tag':a.app_tag,'requests':a.requests,'threads':a.threads,'hot_keys':a.hot_keys,'seed':a.seed,'outputs':out}
    settings_path=a.dest/'settings.json'
    if settings_path.exists() and json.loads(settings_path.read_text())!=settings:raise ValueError('Campaign settings changed; use a new destination')
    settings_path.write_text(json.dumps(settings,indent=2)+'\n')
    rows=matrix();completed=[]
    for index,row in enumerate(rows,1):
        plan=a.dest/(row['run_id']+'-trial1')
        complete=plan/'complete.json'
        if a.resume and complete.exists():
            completed.append(json.loads(complete.read_text()));print(f'Skipping collected {plan.name}',flush=True);continue
        render(out,a.app_tag,a.app_commit,plan.name,row,plan,a.requests,a.threads,a.hot_keys,a.seed,60000)
        print(f'[{index}/16] Deploying {plan.name}',flush=True)
        operate('deploy',plan,a.profile,plan/'deploy.log')
        print(f'[{index}/16] Running {plan.name}',flush=True)
        operate('run',plan,a.profile,plan/'run.log')
        operate('collect',plan,a.profile,plan/'collect.log')
        run=plan/'downloaded'/plan.name/'run'
        summary=json.loads((run/'summary.json').read_text())
        if summary['requested']['total']!=a.requests or summary['observed']['total']!=a.requests:raise ValueError('Incomplete run '+plan.name)
        record={'case':row['run_id'],'plan':str(plan),'successful':summary['successful'],'unsuccessful':summary['unsuccessful'],'stale_reads':summary['staleness']['stale']}
        complete.write_text(json.dumps(record,indent=2)+'\n');completed.append(record)
        (a.dest/'progress.json').write_text(json.dumps(completed,indent=2)+'\n')
        (plan/'HANDOFF.md').write_text(f"# Collected experiment\n\nCase: {row['run_id']}. Successful: {summary['successful']}; unsuccessful: {summary['unsuccessful']}.\n\nSee run.json, image-digests.json, downloaded/ raw results and node logs. Failed attempts remain in the data.\n")
        print(f"[{index}/16] Collected: {summary['successful']} successful, {summary['unsuccessful']} unsuccessful",flush=True)
    (a.dest/'matrix-complete.json').write_text(json.dumps(completed,indent=2)+'\n')
    print('All 16 runs collected',flush=True)

if __name__=='__main__':main()
