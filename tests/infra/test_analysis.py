import importlib.util
from pathlib import Path
import unittest
spec=importlib.util.spec_from_file_location('analysis',Path(__file__).resolve().parents[2]/'scripts/analyze_results.py')
m=importlib.util.module_from_spec(spec);spec.loader.exec_module(m)
class AnalysisTest(unittest.TestCase):
    def test_intervals_use_last_opposite_start_even_after_same_type(self):
        rows=[dict(key=k,operation=op,start_offset_ns=str(ms*1000000)) for k,op,ms in [('a','write',0),('b','read',2),('a','read',5),('a','read',8),('a','write',10),('b','write',13)]]
        self.assertEqual({'write_to_read':[5,8],'read_to_write':[2,11]},m.opposite_gaps(rows))
    def test_nearest_rank_tail_and_missing_population(self):
        self.assertEqual(99,m.percentile(list(range(1,101)),.99))
        self.assertEqual(10,m.percentile([1,2,10],.99))
        self.assertIsNone(m.percentile([],.5))

    def test_mixed_run_identity_rejected(self):
        row=dict(run_id='wrong',request_id='1',key='k',operation='read',start_offset_ns='0',end_offset_ns='10',latency_ns='10',error='',http_status='200',stale='false')
        summary={'run_id':'expected','requested':{'total':1,'reads':1,'writes':0},'observed':{'total':1},'successful':1,'staleness':{'stale':0,'judged':1}}
        with self.assertRaisesRegex(ValueError,'identity'):m.validate_rows([row],summary)
    def test_duplicate_requests_rejected(self):
        row=dict(request_id='1')
        summary={'observed':{'total':2},'requested':{'total':2}}
        with self.assertRaisesRegex(ValueError,'Duplicate'):m.validate_rows([row,row],summary)
