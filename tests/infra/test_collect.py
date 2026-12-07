import base64,hashlib,io,json,random,re,tarfile,tempfile,time,unittest
from pathlib import Path
from test_environment import m,fixture
class CollectTest(unittest.TestCase):
    def test_chunk_completion_order_preserves_verified_archive(self):
        payload=random.Random(42).randbytes(80000)
        buffer=io.BytesIO()
        with tarfile.open(fileobj=buffer,mode='w:gz') as archive:
            info=tarfile.TarInfo('trial/run/attempts.csv');info.size=len(payload);archive.addfile(info,io.BytesIO(payload))
        content=buffer.getvalue()
        class Remote:
            def remote(self,host,script):
                if script.startswith('cd '):return json.dumps({'size':len(content),'sha256':hashlib.sha256(content).hexdigest()})
                if 'f.seek(' in script:
                    offset=int(re.search(r'f.seek\((\d+)\)',script).group(1))
                    if offset==0:time.sleep(.03)
                    return base64.b64encode(content[offset:offset+12000]).decode()
                return 'node log'
            def call(self,*args):return {'image':'test-digest'}
        out={k:v['value'] for k,v in fixture().items()}
        with tempfile.TemporaryDirectory() as t:
            dest=Path(t);m.collect(Remote(),{'outputs':out,'run_id':'trial','tag':'test'},dest)
            self.assertEqual(payload,(dest/'downloaded/trial/run/attempts.csv').read_bytes())
            self.assertEqual(content,(dest/'aws-results.tar.gz').read_bytes())
            self.assertEqual(5,len(list(dest.glob('n*-logs.txt'))))
