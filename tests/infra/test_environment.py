"""Offline checks: no AWS credentials, Docker daemon or live instances required."""
import importlib.util
import json
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
spec=importlib.util.spec_from_file_location('environment',ROOT/'scripts/aws/environment.py')
m=importlib.util.module_from_spec(spec);spec.loader.exec_module(m)

def fixture():
    account='000000000000';region='us-east-1'
    raw={'deployment':{'account_id':account,'region':region,'environment':'mock'},
         'database_nodes':{f'n{i}':{'instance_id':f'i-{i:017x}','private_origin':f'http://10.66.0.{i}:8080','public_ip':None} for i in range(1,6)},
         'load_client':{'instance_id':'i-00000000000000006','public_ip':None},'alb_url':'http://example-alb.invalid',
         'target_group_arn':'arn:aws:elasticloadbalancing:us-east-1:000000000000:targetgroup/a4-mock-kv/0123456789abcdef',
         'repositories':{n:f'{account}.dkr.ecr.{region}.amazonaws.com/a4-mock/{n}' for n in ['leader-follower','leaderless','load-test']}}
    return {k:{'value':v} for k,v in raw.items()}

class EnvironmentTest(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory();self.addCleanup(self.temp.cleanup);self.base=Path(self.temp.name)
        self.outputs=self.base/'outputs.json';self.outputs.write_text(json.dumps(fixture()));self.out=m.load_outputs(self.outputs)
    def test_wrong_repository_account_rejected(self):
        raw=fixture();raw['repositories']['value']['load-test']='111111111111.dkr.ecr.us-east-1.amazonaws.com/a4/load-test'
        self.outputs.write_text(json.dumps(raw))
        with self.assertRaises(ValueError):m.load_outputs(self.outputs)
    def test_duplicate_or_missing_hosts_rejected(self):
        raw=fixture();raw['load_client']['value']['instance_id']=raw['database_nodes']['value']['n1']['instance_id']
        self.outputs.write_text(json.dumps(raw))
        with self.assertRaises(ValueError):m.load_outputs(self.outputs)
    def test_exact_matrix(self):self.assertEqual(16,len(m.matrix()))
    def render(self,row,run):return m.render(self.out,'review1','a'*40,run,row,self.base/run,1000,32,10,42,60000)
    def test_each_peer_list_excludes_self_and_uses_four_origins(self):
        for row in m.matrix():
            for n in self.out['database_nodes']:
                e=m.node_env(self.out,row,n)
                self.assertEqual(4,len(e['PEER_URLS'].split(',')))
                self.assertNotIn(self.out['database_nodes'][n]['private_origin'],e['PEER_URLS'])
                self.assertEqual(('200','50'),(e['WRITE_DELAY_MS'],e['READ_DELAY_MS']))
    def test_routing_and_quorum_metadata_match_matrix(self):
        for row in m.matrix():
            c=self.render(row,row['run_id']);args=m.client_args(c)
            self.assertEqual(row['R'],args[args.index('--r')+1]);self.assertEqual(row['W'],args[args.index('--w')+1])
            nodes=args[args.index('--nodes')+1]
            if row['database']=='leaderless':self.assertEqual(self.out['alb_url'],nodes);self.assertNotIn('--leader',args)
            else:self.assertEqual(5,len(nodes.split(',')));self.assertIn('--leader',args)
    def test_every_generated_shell_script_parses(self):
        for row in m.matrix():
            c=self.render(row,row['run_id'])
            for script in [m.deploy_script(c,'n1'),m.deploy_script(c,'n5'),m.run_script(c)]:
                p=subprocess.run(['bash','-n'],input=script,text=True,capture_output=True)
                self.assertEqual(0,p.returncode,p.stderr)
    def test_output_cannot_overwrite_old_plan(self):
        row=m.matrix()[0];self.render(row,'trial')
        with self.assertRaises(FileExistsError):self.render(row,'trial')
    def test_invalid_counts_and_shell_ids_rejected(self):
        row=m.matrix()[0]
        with self.assertRaises(ValueError):m.token('../other')
        with self.assertRaises(ValueError):m.render(self.out,'t','a'*40,'bad',row,self.base/'bad',101,32,10,42,60000)

if __name__=='__main__':unittest.main()
