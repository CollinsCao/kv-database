import importlib.util,json,sys,tempfile,unittest
from pathlib import Path
from unittest.mock import patch
ROOT=Path(__file__).resolve().parents[2]
sys.path.insert(0,str(ROOT/'scripts/aws'))
import campaign as m
class CampaignTest(unittest.TestCase):
    def test_wrong_application_images_cannot_pass_consistency_gate(self):
        with tempfile.TemporaryDirectory() as t:
            d=Path(t);(d/'consistency.json').write_text(json.dumps({'passed':True,'app_commit':'old','app_tag':'old'}))
            argv=['campaign','matrix','--outputs','unused','--dest',t,'--app-tag','new','--app-commit','a'*40]
            with patch.object(sys,'argv',argv),patch.object(m,'AWS'),patch.object(m,'load_outputs',return_value={}),patch.object(m,'operate') as operation:
                with self.assertRaisesRegex(ValueError,'consistency'):m.main()
                operation.assert_not_called()
    def test_changed_settings_cannot_mix_into_resumed_campaign(self):
        with tempfile.TemporaryDirectory() as t:
            d=Path(t);(d/'consistency.json').write_text(json.dumps({'passed':True,'app_commit':'a'*40,'app_tag':'image'}));(d/'settings.json').write_text('{}')
            argv=['campaign','matrix','--outputs','unused','--dest',t,'--app-tag','image','--app-commit','a'*40,'--resume']
            with patch.object(sys,'argv',argv),patch.object(m,'AWS'),patch.object(m,'load_outputs',return_value={}),patch.object(m,'operate') as operation:
                with self.assertRaisesRegex(ValueError,'settings changed'):m.main()
                operation.assert_not_called()
