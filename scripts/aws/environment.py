#!/usr/bin/env python3
"""AWS deployment/run handoff. Python stdlib; credentials stay in AWS CLI profiles."""
import argparse
import base64
import concurrent.futures
import csv
import hashlib
import json
import re
import shlex
import subprocess
import sys
import tarfile
import time
from pathlib import Path
from urllib.parse import urlparse

ROOT = Path(__file__).resolve().parents[2]
MODES = {'leader-follower', 'leaderless'}

def token(value):
    if not re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9_.-]{0,100}', value):
        raise ValueError('Use a simple nonempty tag/run identifier (no slashes or shell characters)')
    return value

def load_outputs(path):
    data = json.loads(Path(path).read_text())
    return validate_outputs({k: v['value'] for k, v in data.items()})

def validate_outputs(out):
    nodes = out['database_nodes']
    if set(nodes) != {'n1', 'n2', 'n3', 'n4', 'n5'} or not out.get('load_client'):
        raise ValueError('Compute must contain exactly five database nodes and one load client')
    ids = [nodes[n]['instance_id'] for n in sorted(nodes)] + [out['load_client']['instance_id']]
    if len(set(ids)) != 6 or any(not re.fullmatch(r'i-[0-9a-f]{8,17}', i) for i in ids):
        raise ValueError('Expected six distinct EC2 instance IDs')
    origins = [nodes[n]['private_origin'] for n in sorted(nodes)]
    for origin in origins + [out['alb_url']]:
        u = urlparse(origin)
        if u.scheme != 'http' or not u.hostname or u.username or u.password or u.path not in ('', '/') or u.query or u.fragment:
            raise ValueError('Expected plain HTTP origins without paths or credentials')
    if len(set(origins)) != 5:
        raise ValueError('Database origins must be distinct')
    meta = out['deployment']
    if not re.fullmatch(r'\d{12}', meta['account_id']):
        raise ValueError('Invalid account ID')
    repos = out['repositories']
    if set(repos) != {'leader-follower', 'leaderless', 'load-test'}:
        raise ValueError('Missing component repositories')
    prefix = f"{meta['account_id']}.dkr.ecr.{meta['region']}.amazonaws.com/"
    if any(not v.startswith(prefix) or not re.fullmatch(r'[a-z0-9./_-]+', v) for v in repos.values()):
        raise ValueError('Repository account/region does not match deployment metadata')
    return out

def matrix(root=ROOT):
    with (root / 'experiments/matrix.csv').open() as stream:
        rows = list(csv.DictReader(stream))
    expected = {(mode, r, w, p) for mode, r, w in [('leader-follower',1,5),('leader-follower',5,1),('leader-follower',3,3),('leaderless',1,5)] for p in (1,10,50,90)}
    actual = {(x['database'], int(x['R']), int(x['W']), int(x['write_percent'])) for x in rows}
    if len(rows) != 16 or actual != expected or len({x['run_id'] for x in rows}) != 16:
        raise ValueError('Matrix must have all 16 distinct required combinations')
    for row in rows:
        token(row['run_id'])
        if int(row['N']) != 5 or int(row['read_percent']) + int(row['write_percent']) != 100:
            raise ValueError('Invalid N or ratio')
    return rows

def node_env(out, row, node):
    origins = [out['database_nodes'][n]['private_origin'].rstrip('/') for n in sorted(out['database_nodes'])]
    i = int(node[1:]) - 1
    return {'PORT':'8080','NODE_ID':node,'NODE_COUNT':'5',
            'ROLE': ('leader' if i == 0 else 'follower') if row['database']=='leader-follower' else 'coordinator',
            'LEADER_URL':origins[0],'FOLLOWER_URLS':','.join(origins[1:]),
            'PEER_URLS':','.join(x for j,x in enumerate(origins) if j != i),
            'READ_QUORUM_SIZE':row['R'],'WRITE_QUORUM_SIZE':row['W'],
            'WRITE_DELAY_MS':'200','READ_DELAY_MS':'50'}

class AWS:
    def __init__(self, out, profile):
        self.region = out['deployment']['region']; self.account = out['deployment']['account_id']; self.profile = profile
    def call(self, *args, raw=False):
        cmd = ['aws', *args, '--region', self.region]
        if self.profile: cmd += ['--profile', self.profile]
        if not raw: cmd += ['--output','json']
        p = subprocess.run(cmd, capture_output=True, text=True)
        if p.returncode: raise RuntimeError(p.stderr.strip())
        return p.stdout.strip() if raw else json.loads(p.stdout or '{}')
    def identity(self):
        if self.call('sts','get-caller-identity')['Account'] != self.account:
            raise ValueError('Active AWS account differs from the Terraform output; stopping')
    def remote(self, instance, script, timeout=600):
        result = self.call('ssm','send-command','--instance-ids',instance,'--document-name','AWS-RunShellScript',
                           '--parameters',json.dumps({'commands':['set -eu\n'+script], 'executionTimeout':[str(timeout)]}))
        cid = result['Command']['CommandId']; deadline = time.monotonic()+timeout+60
        while time.monotonic() < deadline:
            time.sleep(2)
            try: r = self.call('ssm','get-command-invocation','--command-id',cid,'--instance-id',instance)
            except RuntimeError as e:
                if 'InvocationDoesNotExist' in str(e): continue
                raise
            if r['Status'] in ('Pending','InProgress','Delayed'): continue
            if r['Status'] != 'Success':
                raise RuntimeError(f"SSM {cid}: {r['Status']}\n{r.get('StandardOutputContent','')}\n{r.get('StandardErrorContent','')}")
            return r.get('StandardOutputContent','')
        raise TimeoutError(f'SSM command {cid} still pending; inspect it before running another experiment')

def render(out, tag, commit, run_id, row, dest, requests, threads, keys, seed, timeout_ms):
    if requests < 100 or requests % 100 or min(threads,keys,timeout_ms) < 1:
        raise ValueError('Use requests divisible by 100, and positive threads/keys/timeout')
    token(tag); token(run_id)
    if not re.fullmatch(r'[0-9a-f]{40}', commit):
        raise ValueError('Record the full deployed source commit SHA')
    dest.mkdir(parents=True, exist_ok=False)
    config = dict(row, run_id=run_id, tag=tag, commit=commit, requests=requests, threads=threads,
                  hot_keys=keys, seed=seed, timeout_ms=timeout_ms, write_delay_ms=200, read_delay_ms=50,
                  outputs=out)
    (dest/'run.json').write_text(json.dumps(config,indent=2)+'\n')
    (dest/'HANDOFF.md').write_text(f"# AWS run handoff\n\nRun: `{run_id}`. Case: `{row['run_id']}`. Source: `{commit}`. Tag: `{tag}`.\n\n"
        f"N=5, R={row['R']}, W={row['W']}; writes={row['write_percent']}%; requests={requests}, threads={threads}, hot keys={keys}, seed={seed}.\n\n"
        "Write/read delays: 200/50 ms. Warmup: one write per hot key, before timed requests.\n\n"
        "Status: rendered only, not deployed or measured. Follow docs/deployment.md.\n"
        "Use run.json and the environment files together. Do not edit one without re-rendering.\n"
        "After collection, downloaded/ contains the original attempts.csv and summary.json; node log tails and image-digests.json provide deployment evidence.\n")
    for n in sorted(out['database_nodes']):
        (dest/f'{n}.env').write_text(''.join(f'{k}={v}\n' for k,v in node_env(out,row,n).items()))
    return config

def client_args(c):
    out = c['outputs']; mode = c['database']
    origins = [out['database_nodes'][n]['private_origin'] for n in sorted(out['database_nodes'])]
    args = ['--run-id',c['run_id'],'--database',mode,'--nodes',','.join(origins) if mode=='leader-follower' else out['alb_url'],
            '--r',c['R'],'--w',c['W'],'--write-percent',c['write_percent'],'--requests',str(c['requests']),
            '--threads',str(c['threads']),'--hot-keys',str(c['hot_keys']),'--seed',str(c['seed']),
            '--timeout-ms',str(c['timeout_ms']),'--warmup','true','--write-delay-ms','200','--read-delay-ms','50',
            '--commit',c['commit'],'--image',out['repositories'][mode]+':'+c['tag'],'--output','/results/run']
    if mode=='leader-follower': args += ['--leader',origins[0]]
    return args

def login_script(out):
    registry = out['repositories']['load-test'].split('/')[0]
    return f"aws ecr get-login-password --region {shlex.quote(out['deployment']['region'])} | docker login --username AWS --password-stdin {shlex.quote(registry)} >/dev/null\n"

def deploy_script(c, node):
    out = c['outputs']; image = out['repositories'][c['database']]+':'+c['tag']
    env = ''.join(f'{k}={v}\n' for k,v in node_env(out,c,node).items())
    receipt = base64.b64encode(json.dumps({'run_id':c['run_id'],'image':image,'r':c['R'],'w':c['W']}).encode()).decode()
    encoded = base64.b64encode(env.encode()).decode(); run = c['run_id']
    return login_script(out)+f'''test -f /opt/assignment4/bootstrap-complete
install -d -m 700 /opt/assignment4/runtime /opt/assignment4/results/{run}
printf %s {shlex.quote(encoded)} | base64 -d > /opt/assignment4/runtime/node.env
chmod 600 /opt/assignment4/runtime/node.env
printf %s {shlex.quote(receipt)} | base64 -d > /opt/assignment4/runtime/deployment.json
docker pull {shlex.quote(image)} >/dev/null
if docker container inspect a4-kv >/dev/null 2>&1; then
 docker logs a4-kv > /opt/assignment4/results/{run}/previous-node.log 2>&1
 docker stop -t 35 a4-kv >/dev/null
 docker rm a4-kv >/dev/null
fi
docker run -d --name a4-kv --restart on-failure --memory 512m --stop-timeout 35 -p 8080:8080 --env-file /opt/assignment4/runtime/node.env {shlex.quote(image)} >/dev/null
for n in $(seq 1 60); do
 if curl -fsS http://127.0.0.1:8080/health > /opt/assignment4/runtime/health.json; then
  python3 -c 'import json; d=json.load(open("/opt/assignment4/runtime/health.json")); assert d.get("implementation") not in (None,"scaffold"), "Scaffold is not a database"'
  exit 0
 fi
 sleep 2
done
docker logs --tail=40 a4-kv
exit 1
'''

def run_script(c):
    out = c['outputs']; run = c['run_id']; image = out['repositories']['load-test']+':'+c['tag']
    return login_script(out)+f'''test -f /opt/assignment4/bootstrap-complete
install -d /opt/assignment4/results
mkdir /opt/assignment4/results/{run}
chown 10001:10001 /opt/assignment4/results/{run}
docker pull {shlex.quote(image)} >/dev/null
docker run --name a4-load-{run} --memory 768m -v /opt/assignment4/results/{run}:/results {shlex.quote(image)} {shlex.join(client_args(c))}
test -s /opt/assignment4/results/{run}/run/attempts.csv
test -s /opt/assignment4/results/{run}/run/summary.json
cat /opt/assignment4/results/{run}/run/summary.json
'''

def collect(aws,c,dest):
    out=c['outputs']; run=c['run_id']; host=out['load_client']['instance_id']
    # Chunks stay below SSM's 24 KB stdout limit; validate archive hash before extraction.
    meta=json.loads(aws.remote(host,f'''cd /opt/assignment4/results
tar -czf {run}.tar.gz {run}
python3 -c 'import hashlib,json,pathlib; p=pathlib.Path("{run}.tar.gz"); print(json.dumps({{"size":p.stat().st_size,"sha256":hashlib.sha256(p.read_bytes()).hexdigest()}}))'
'''))
    archive=dest/'aws-results.tar.gz'; chunk=12000
    def read_chunk(offset):
        data=aws.remote(host,f"python3 -c 'import base64; f=open(\"/opt/assignment4/results/{run}.tar.gz\",\"rb\"); f.seek({offset}); print(base64.b64encode(f.read({chunk})).decode())'")
        return base64.b64decode(data.strip(),validate=True)
    with archive.open('wb') as f, concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
        for data in pool.map(read_chunk,range(0,meta['size'],chunk)):
            f.write(data)
    if hashlib.sha256(archive.read_bytes()).hexdigest()!=meta['sha256']: raise ValueError('Archive checksum mismatch')
    with tarfile.open(archive) as t:
        for m in t.getmembers():
            if m.name.startswith('/') or '..' in Path(m.name).parts or not (m.isfile() or m.isdir()):
                raise ValueError('Unexpected archive member')
        t.extractall(dest/'downloaded',filter='data')
    with concurrent.futures.ThreadPoolExecutor(max_workers=6) as pool:
        logs={pool.submit(aws.remote,d['instance_id'],'docker logs --tail=200 a4-kv 2>&1'):node for node,d in out['database_nodes'].items()}
        logs[pool.submit(aws.remote,host,'docker logs --tail=200 '+shlex.quote('a4-load-'+run)+' 2>&1')]='client'
        for future in concurrent.futures.as_completed(logs):
            (dest/f'{logs[future]}-logs.txt').write_text(future.result())
    (dest/'image-digests.json').write_text(json.dumps({name:aws.call('ecr','describe-images','--repository-name',repo.split('/',1)[1],'--image-ids','imageTag='+c['tag']) for name,repo in out['repositories'].items()},indent=2))

def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('action',choices=['render','publish','check','deploy','run','collect','status','stop','start'])
    p.add_argument('--outputs',type=Path,help='terraform output -json file; required for render/publish')
    p.add_argument('--plan',type=Path,help='rendered directory; required for operations on a run')
    p.add_argument('--profile',help='Local AWS CLI profile; never copied to hosts')
    p.add_argument('--case',help='run_id from experiments/matrix.csv')
    p.add_argument('--run-id',help='Unique trial ID, e.g. lf-r1-w5-w10-trial1')
    p.add_argument('--tag');p.add_argument('--commit')
    p.add_argument('--requests',type=int,default=1000);p.add_argument('--threads',type=int,default=32)
    p.add_argument('--hot-keys',type=int,default=10);p.add_argument('--seed',type=int,default=42);p.add_argument('--timeout-ms',type=int,default=60000)
    a=p.parse_args()
    if a.action=='render':
        if not all([a.outputs,a.plan,a.case,a.tag,a.commit,a.run_id]): p.error('render requires --outputs --plan --case --run-id --tag --commit')
        row=next((x for x in matrix() if x['run_id']==a.case),None)
        if row is None: p.error('Unknown matrix case')
        render(load_outputs(a.outputs),a.tag,a.commit,a.run_id,row,a.plan,a.requests,a.threads,a.hot_keys,a.seed,a.timeout_ms)
        print(f'Rendered {a.plan}; no AWS calls or resources created.');return
    if a.action=='publish':
        if not a.outputs or not a.tag:p.error('publish requires --outputs and --tag')
        out=load_outputs(a.outputs);aws=AWS(out,a.profile);aws.identity();token(a.tag)
        if subprocess.check_output(['git','status','--porcelain','--untracked-files=no'],cwd=ROOT,text=True).strip():raise ValueError('Publish from a committed clean checkout')
        for f in ['clients/load-test/src/main/java/com/cs6650/load/LoadClient.java','services/leader-follower/src/main/java/com/cs6650/lf/ScaffoldController.java','services/leaderless/src/main/java/com/cs6650/ll/ScaffoldController.java']:
            path=ROOT/f
            if path.exists() and ('NOT_IMPLEMENTED' in path.read_text() or 'status(501)' in path.read_text()):raise ValueError('Merge completed component implementations before publishing')
        subprocess.run(['mvn','-B','verify'],cwd=ROOT,check=True)
        registry=out['repositories']['load-test'].split('/')[0]
        password=aws.call('ecr','get-login-password',raw=True)
        subprocess.run(['docker','login','--username','AWS','--password-stdin',registry],input=password,text=True,check=True)
        for name,repo in out['repositories'].items():
            folder='clients/load-test' if name=='load-test' else 'services/'+name
            image=repo+':'+a.tag
            subprocess.run(['docker','build','--platform','linux/amd64','-f',folder+'/Dockerfile','-t',image,'.'],cwd=ROOT,check=True)
            subprocess.run(['docker','push',image],check=True)
        return
    if not a.plan:p.error('--plan is required')
    c=json.loads((a.plan/'run.json').read_text());out=validate_outputs(c['outputs']);token(c['run_id']);token(c['tag']);aws=AWS(out,a.profile);aws.identity()
    hosts=[d['instance_id'] for d in out['database_nodes'].values()]+[out['load_client']['instance_id']]
    if a.action=='status':
        container=shlex.quote('a4-load-'+c['run_id'])
        print(aws.remote(out['load_client']['instance_id'],f"if docker container inspect {container} >/dev/null 2>&1; then docker logs --tail=4 {container} 2>&1; else echo 'Load container has not started'; fi"));return
    if a.action in ('stop','start'):
        if a.action=='stop':
            active=aws.remote(out['load_client']['instance_id'],"docker ps --filter 'name=a4-load-' --format '{{.Names}}'")
            if active.strip():raise ValueError('A load run is active; collect it before stopping hosts')
        aws.call('ec2',a.action+'-instances','--instance-ids',*hosts)
        aws.call('ec2','wait','instance-stopped' if a.action=='stop' else 'instance-running','--instance-ids',*hosts,raw=True)
        print('Hosts '+('stopped' if a.action=='stop' else 'running; wait for SSM and deploy a fresh run'));return
    if a.action=='check':
        online={x['InstanceId']:x['PingStatus'] for x in aws.call('ssm','describe-instance-information')['InstanceInformationList']}
        missing=[i for i in hosts if online.get(i)!='Online']
        if missing:raise ValueError('SSM not online for: '+','.join(missing))
        for host in hosts:
            print(host,aws.remote(host,'test -f /opt/assignment4/bootstrap-complete; docker version --format "{{.Server.Version}}"; aws --version; python3 --version'))
        return
    if a.action=='deploy':
        active=aws.remote(out['load_client']['instance_id'],"docker ps --filter 'name=a4-load-' --format '{{.Names}}'")
        if active.strip():raise ValueError('A load run is active; refusing to reset stores')
        with concurrent.futures.ThreadPoolExecutor(max_workers=5) as pool:
            jobs={pool.submit(aws.remote,d['instance_id'],deploy_script(c,n)):n for n,d in out['database_nodes'].items()}
            for f in concurrent.futures.as_completed(jobs):print(jobs[f],f.result())
        # Every deploy resets all five stores; failures stop handoff, never silently proceed.
        aws.call('elbv2','wait','target-in-service','--target-group-arn',out['target_group_arn'],raw=True)
        (a.plan/'deployed.json').write_text(json.dumps({'run_id':c['run_id'],'at_epoch':time.time()}));return
    if a.action=='run':
        if not (a.plan/'deployed.json').exists():raise ValueError('Deploy this fresh plan before running it')
        expected = {'run_id':c['run_id'],'image':out['repositories'][c['database']]+':'+c['tag'],'r':c['R'],'w':c['W']}
        with concurrent.futures.ThreadPoolExecutor(max_workers=5) as pool:
            receipts=pool.map(lambda d: aws.remote(d['instance_id'],'cat /opt/assignment4/runtime/deployment.json'),out['database_nodes'].values())
            for receipt in receipts:
                if json.loads(receipt) != expected:raise ValueError('Node deployment changed since this plan; refusing a mismatched experiment')
        print(aws.remote(out['load_client']['instance_id'],run_script(c),timeout=7200));return
    if a.action=='collect':collect(aws,c,a.plan);print('Downloaded verified raw run artifacts and node log tails')

if __name__=='__main__':
    try:main()
    except (ValueError,RuntimeError,OSError,subprocess.SubprocessError) as e:
        print(f'ERROR: {e}',file=sys.stderr);sys.exit(1)
