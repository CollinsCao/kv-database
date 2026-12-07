#!/usr/bin/env python3
"""Validate collected runs and produce report figures, tables and a portable handoff."""
import argparse
from collections import Counter
import csv
import hashlib
import json
import math
from pathlib import Path
import shutil


def percentile(values,p):
    data=sorted(values)
    return data[max(0,math.ceil(len(data)*p)-1)] if data else None


def opposite_gaps(rows):
    """For every start, measure time since the latest opposite-type start on that key."""
    last={};result={'write_to_read':[],'read_to_write':[]}
    for r in sorted(rows,key=lambda r:int(r['start_offset_ns'])):
        op=r['operation'];key=r['key'];t=int(r['start_offset_ns']);other='write' if op=='read' else 'read'
        previous=last.get((key,other))
        if previous is not None:result[other+'_to_'+op].append((t-previous)/1e6)
        last[(key,op)]=t
    return result


def validate_rows(rows,summary):
    if len(rows)!=summary['observed']['total'] or len(rows)!=summary['requested']['total']:raise ValueError('CSV/summary request count mismatch')
    if len({r['request_id'] for r in rows})!=len(rows):raise ValueError('Duplicate request IDs')
    for op,plural in [('read','reads'),('write','writes')]:
        if sum(r['operation']==op for r in rows)!=summary['requested'][plural]:raise ValueError('Incorrect operation ratio')
    for r in rows:
        if r['operation'] not in ('read','write'):raise ValueError('Unknown operation')
        if int(r['latency_ns'])!=int(r['end_offset_ns'])-int(r['start_offset_ns']) or int(r['latency_ns'])<0:raise ValueError('Invalid request timing')
    successful=sum(not r['error'] and r['http_status']==('200' if r['operation']=='read' else '201') for r in rows)
    if successful!=summary['successful']:raise ValueError('Success count differs between CSV and summary')
    if any(r['run_id']!=summary['run_id'] for r in rows):raise ValueError('CSV run identity mismatch')
    if any(r['stale'] not in ('','true','false') for r in rows):raise ValueError('Invalid stale verdict')
    stale=sum(r['stale']=='true' for r in rows)
    judged=sum(r['operation']=='read' and r['stale'] in ('true','false') for r in rows)
    if stale!=summary['staleness']['stale'] or judged!=summary['staleness']['judged']:raise ValueError('Staleness accounting differs between CSV and summary')


def write_csv(path,rows):
    if not rows:return
    with path.open('w',newline='') as f:
        w=csv.DictWriter(f,fieldnames=list(rows[0]));w.writeheader();w.writerows(rows)


def plot_groups(groups,figures,plt):
    def ecdf(ax,values,label):
        values=sorted(values)
        if not values:return
        ax.step(values,[(i+1)/len(values) for i in range(len(values))],where='post',label=f'{label} (n={len(values)})')
    def style(ax,title,xlabel):
        ax.set(title=title,xlabel=xlabel,ylabel='Cumulative fraction',ylim=(0,1.02));ax.set_xscale('symlog',linthresh=.01);ax.set_xlim(left=max(0,ax.get_xlim()[0]));ax.grid(True,alpha=.25);ax.legend(fontsize=8)
    for group,runs in groups.items():
        runs.sort(key=lambda v:v[0])
        for op in ('read','write'):
            fig,(ax,tail)=plt.subplots(1,2,figsize=(12,4.8))
            for ratio,lat,gaps,adjacent in runs:
                values=lat[op];ecdf(ax,values,f'{ratio}% writes')
                counts=Counter(values);seen=0;xs=[];ys=[]
                for value,count in sorted(counts.items()):
                    xs.append(value);ys.append((len(values)-seen)/len(values));seen+=count
                tail.step(xs,ys,where='pre',label=f'{ratio}% writes (n={len(values)})')
            style(ax,f'{group}: {op} latency, all attempts','Latency (ms; log scale above 0.01 ms)')
            tail.set(title='Tail: fraction with latency >= x',xlabel='Latency (ms)',ylabel='Survival fraction')
            tail.set_xscale('symlog',linthresh=.01);tail.set_yscale('log');tail.grid(True,alpha=.25);tail.legend(fontsize=8)
            fig.tight_layout()
            for suffix in ('png','pdf'):fig.savefig(figures/f'{group}-{op}-latency.{suffix}')
            plt.close(fig)
        fig,axes=plt.subplots(1,2,figsize=(12,4.8))
        for ratio,lat,gaps,adjacent in runs:
            for ax,kind in zip(axes,('write_to_read','read_to_write')):ecdf(ax,gaps[kind],f'{ratio}% writes')
        for ax,kind in zip(axes,('write_to_read','read_to_write')):style(ax,f'{group}: {kind.replace("_"," ")}','Start-to-start interval (ms)')
        fig.tight_layout()
        for suffix in ('png','pdf'):fig.savefig(figures/f'{group}-opposite-operation-intervals.{suffix}')
        plt.close(fig)
        fig,ax=plt.subplots(figsize=(8,4.8))
        for ratio,lat,gaps,adjacent in runs:ecdf(ax,adjacent,f'{ratio}% writes')
        style(ax,f'{group}: consecutive same-key operation starts','Start-to-start interval (ms)');fig.tight_layout()
        for suffix in ('png','pdf'):fig.savefig(figures/f'{group}-adjacent-operation-intervals.{suffix}')
        plt.close(fig)

def main():
    p=argparse.ArgumentParser(description=__doc__);p.add_argument('--campaign',type=Path,required=True);p.add_argument('--output',type=Path,required=True);a=p.parse_args()
    complete=json.loads((a.campaign/'matrix-complete.json').read_text())
    if len(complete)!=16 or len({r['case'] for r in complete})!=16:raise ValueError('Need all 16 distinct collected cases')
    a.output.mkdir(parents=True,exist_ok=False);figures=a.output/'figures';figures.mkdir();raw=a.output/'raw';raw.mkdir()
    import matplotlib
    matplotlib.use('Agg')
    import matplotlib.pyplot as plt
    plt.rcParams.update({'font.size':10,'figure.dpi':120,'savefig.dpi':180})
    groups={};tables=[];latency_table=[];node_table=[];outcome_table=[];checksums={};combinations=set()
    for entry in complete:
        plan=Path(entry['plan'])
        if not plan.is_absolute():plan=a.campaign/plan
        source=plan/'downloaded'/plan.name/'run'
        if not source.exists() and (plan/'attempts.csv').exists():source=plan
        summary=json.loads((source/'summary.json').read_text())
        with (source/'attempts.csv').open() as f:rows=list(csv.DictReader(f))
        validate_rows(rows,summary)
        config_file=plan/'run.json' if (plan/'run.json').exists() else plan/'configuration.json'
        config=json.loads(config_file.read_text());name=entry['case'];dest=raw/name;dest.mkdir()
        if any(str(config[k])!=str(summary[k.lower()]) for k in ('R','W')):raise ValueError('Summary quorum differs from deployment')
        if config['database']!=summary['database'] or int(config['write_percent'])!=summary['write_percent_requested']:raise ValueError('Summary workload differs from deployment')
        combinations.add((config['database'],int(config['R']),int(config['W']),int(config['write_percent'])))
        for src,target in [(source/'attempts.csv',dest/'attempts.csv'),(source/'summary.json',dest/'summary.json'),(config_file,dest/'configuration.json'),(plan/'image-digests.json',dest/'image-digests.json')]:
            shutil.copy2(src,target);checksums[str(target.relative_to(a.output))]=hashlib.sha256(target.read_bytes()).hexdigest()
        for log in plan.glob('*-logs.txt'):shutil.copy2(log,dest/log.name)
        lat={op:[int(r['latency_ns'])/1e6 for r in rows if r['operation']==op] for op in ('read','write')}
        gaps=opposite_gaps(rows);adjacent=[int(r['gap_ns'])/1e6 for r in rows if r['gap_ns']]
        group=('LF' if config['database']=='leader-follower' else 'LL')+f"-W{config['W']}-R{config['R']}"
        groups.setdefault(group,[]).append((int(config['write_percent']),lat,gaps,adjacent))
        row={'case':name,'database':config['database'],'N':5,'W':config['W'],'R':config['R'],'write_percent':int(config['write_percent']),'requests':len(rows),'writes':len(lat['write']),'reads':len(lat['read']),'successful':summary['successful'],'unsuccessful':summary['unsuccessful'],'stale_reads':summary['staleness']['stale'],'judged_reads':summary['staleness']['judged'],'throughput_success_per_s':summary['successful_per_second']}
        for op in ('read','write'):
            v=lat[op];stats={'case':name,'operation':op,'count':len(v),'mean_ms':sum(v)/len(v),'p50_ms':percentile(v,.5),'p95_ms':percentile(v,.95),'p99_ms':percentile(v,.99),'min_ms':min(v),'max_ms':max(v)}
            latency_table.append(stats)
            for k in ('mean_ms','p50_ms','p95_ms','p99_ms','max_ms'):row[op+'_'+k]=stats[k]
        for kind,values in gaps.items():row[kind+'_count']=len(values);row[kind+'_p50_ms']=percentile(values,.5);row[kind+'_p95_ms']=percentile(values,.95)
        tables.append(row)
        counts=Counter((r['operation'],r['coordinator_node'] or 'unknown') for r in rows)
        for (op,node),count in sorted(counts.items()):node_table.append({'case':name,'operation':op,'responding_node':node,'requests':count})
        outcomes=Counter((r['operation'],r['http_status'] or 'none',r['error'] or 'none') for r in rows)
        for (op,status,error),count in sorted(outcomes.items()):outcome_table.append({'case':name,'operation':op,'http_status':status,'error':error,'count':count})
    expected={(mode,r,w,ratio) for mode,r,w in [('leader-follower',1,5),('leader-follower',5,1),('leader-follower',3,3),('leaderless',1,5)] for ratio in (1,10,50,90)}
    if combinations!=expected:raise ValueError('Collected runs do not match the 16 required configurations')
    plot_groups(groups,figures,plt)
    fig,axes=plt.subplots(2,2,figsize=(12,9))
    for group in groups:
        selected=sorted([r for r in tables if ('LF' if r['database']=='leader-follower' else 'LL')+f"-W{r['W']}-R{r['R']}"==group],key=lambda r:r['write_percent'])
        xs=[r['write_percent'] for r in selected]
        for ax,field in zip(axes.flat,('read_p95_ms','write_p95_ms','throughput_success_per_s','stale_reads')):
            ax.plot(xs,[r[field] for r in selected],marker='o',label=group)
    for ax,title,ylabel in zip(axes.flat,('Read p95','Write p95','Successful throughput','Stale-after-ack read count'),('Latency (ms)','Latency (ms)','Requests / second','Requests')):
        ax.set(title=title,xlabel='Writes (%)',ylabel=ylabel,xticks=[1,10,50,90]);ax.grid(True,alpha=.25);ax.legend(fontsize=8)
    axes[0,0].set_yscale('log');axes[0,1].set_yscale('log');axes[1,1].set_ylim(bottom=0)
    fig.tight_layout()
    for suffix in ('png','pdf'):fig.savefig(figures/f'configuration-comparison.{suffix}')
    plt.close(fig)
    write_csv(a.output/'summary.csv',tables);write_csv(a.output/'latency-summary.csv',latency_table);write_csv(a.output/'node-distribution.csv',node_table);write_csv(a.output/'outcomes.csv',outcome_table)
    shutil.copy2(a.campaign/'consistency.json',a.output/'consistency.json')
    for fixture in a.campaign.glob('consistency-*'):
        if fixture.is_dir():shutil.copy2(fixture/'evidence.jsonl',a.output/(fixture.name+'.jsonl'))
    shutil.copy2(a.campaign/'settings.json',a.output/'settings.json')
    portable=[dict(entry,plan='raw/'+entry['case']) for entry in complete]
    (a.output/'matrix-complete.json').write_text(json.dumps(portable,indent=2)+'\n')
    for optional in ('aws-inventory.json','aws-metrics.json','consistency-source-manifest.json','plot-requirements-lock.txt'):
        if (a.campaign/optional).exists():shutil.copy2(a.campaign/optional,a.output/optional)
    for evidence in a.campaign.glob('consistency-*.jsonl'):shutil.copy2(evidence,a.output/evidence.name)
    if (a.campaign/'validation').exists():shutil.copytree(a.campaign/'validation',a.output/'validation')
    tools=a.output/'tools';tools.mkdir()
    shutil.copy2(Path(__file__),tools/'analyze_results.py')
    shutil.copy2(Path(__file__).parent/'requirements-analysis.txt',tools/'requirements-analysis.txt')
    (a.output/'checksums.json').write_text(json.dumps(checksums,indent=2)+'\n')
    (a.output/'HANDOFF.md').write_text("""# Assignment 4 report evidence

The four consistency cases and all 16 workload/configuration combinations have been executed. See consistency.json and the three consistency evidence files for assertions and actual observations. The source application commit and image tags are in settings.json; per-image digests are under raw/.

## Report inputs

- summary.csv: configuration, operation counts, successful/failed requests, throughput, staleness and latency percentiles.
- latency-summary.csv: separate read/write distributions and sample sizes; percentiles use nearest rank.
- figures/: PNG and PDF ECDF figures. Each database/quorum group overlays all four workload ratios. Read and write figures show both ECDF and logarithmic survival tails and include every attempt, including failed requests; use outcomes.csv to interpret failures.
- opposite-operation-intervals figures: for each read start, time since the latest write start on that key (and vice versa), excluding operations with no earlier opposite-type start. These are temporal clustering measurements, not write completion or propagation times.
- adjacent-operation-intervals figures: the client's original gap_ns for all consecutive starts on the same key, including read/read and write/write pairs. First starts have no interval and are excluded.
- node-distribution.csv: responding node IDs from requests; unknown responses are retained. Check Leaderless distribution across five targets.
- raw/: original CSVs, summaries, configuration, image digests and node log tails. checksums.json verifies copied raw inputs.

## Reproduce figures without AWS

The tools/ directory includes the plotting script and dependency requirements. plot-requirements-lock.txt records the exact versions used. With those dependencies installed, use this handoff itself as the input:

```sh
python /path/to/this/handoff/tools/analyze_results.py --campaign /path/to/this/handoff --output /path/to/a/new/output
```

The portable matrix manifest uses relative paths; no access to the original laptop or AWS instances is required. The output directory must be new.

## Message flows to explain

| Configuration | Write acknowledgement | Public read path |
| --- | --- | --- |
| LF W=5/R=1 | Four followers sequentially, then the leader; approximately 1 s of simulated storage work before acknowledgement, without queueing. | One local 50 ms read at the selected node. |
| LF W=1/R=5 | Leader storage delay, then acknowledgement; all four followers still update sequentially in the background. | Leader plus all four followers sequentially; a request sent to a follower also incurs its forwarding read delay. |
| LF W=3/R=3 | First two followers, then leader storage and acknowledgement; remaining two followers continue in the background. | Leader coordinating delay plus three follower reads sequentially; requests addressed to followers forward through the leader. |
| LL W=5/R=1 | The ALB-selected coordinator updates four peers sequentially, then itself. | One local read at the ALB-selected node. |

The LF implementation uses eight shared replication workers and ordered per-key lanes. A lane stays occupied until all followers finish, including after an early W=1/W=3 acknowledgement. Thus a smaller W does not remove the full propagation workload, and measured write latency includes waiting behind earlier writes. LL permits concurrent coordinator operations without holding local-store locks during peer HTTP calls; its deterministic tuple maximum resolves equal-version conflicts. These implementation choices matter when explaining throughput and tails.

## Interpretation rules

This is one trial per configuration/ratio, with a fixed workload seed. It is a closed-loop workload: each of the 32 workers waits for its response before starting another operation. Equal request counts, ratios and seeds therefore do not impose equal arrival rates. Slower reads/writes lower the offered rate and change the actual same-key start intervals. Compare these results as fixed-concurrency experiments, not a fixed-rate capacity test. Runtime scheduling and ALB selection vary. Cases run in a fixed order on reused EC2 hosts; restarting the containers resets memory, but does not reset host CPU credit balances or erase all runtime history. Instance types, standard credit settings and available 5-minute CloudWatch CPU/credit measurements accompany the handoff. Treat this as evidence from this environment rather than attributing every timing difference exclusively to the replication strategy. Warmup performs one completed write per hot key before timing; warmup is excluded from attempts and interval distributions. All five in-memory stores are reset between cases. No requests are retried.

Staleness compares the returned tuple against the latest acknowledged tuple known at the start of the read, not the eventual final value. Reads while writes are pending are a separate observation: the consistency tests demonstrate that window. A zero stale-after-ack count does not mean no in-flight inconsistency exists. All formal quorum pairs intersect: W+R=6 for N=5. In the specific LF R=3 implementation, three follower reads intersect the two followers updated before acknowledgement. LL W=5 updates every node before acknowledgement, and storage never regresses under tuple ordering. These facts explain why the acknowledged-at-read-start oracle can report zero despite the separately demonstrated update windows. Leaderless equal-version conflicts use the deterministic tuple ordering; do not claim linearizability.

At the 1% write ratio, the write sample is small. Inspect the count before interpreting p95/p99; high percentiles can equal the sample maximum. These are empirical distributions, not confidence bounds or a universal capacity claim.

Use the configuration-specific message flows and measured results for the analysis. Include every member's name and repository URL in the final PDF. All members still need to record their walkthrough contributions. This evidence handoff does not replace the PDF or videos.
""")
    print(f'Validated 16 runs; wrote {len(list(figures.glob("*.png")))} figures plus PDF copies and portable raw evidence to {a.output}')

if __name__=='__main__':main()
