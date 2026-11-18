import contextlib
import hashlib
import importlib.util
import io
import json
import os
from pathlib import Path
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import MagicMock, patch

spec = importlib.util.spec_from_file_location('index_batch_for_test', Path(__file__).with_name('index-runtime')/'run_batch.py')
batch = importlib.util.module_from_spec(spec)
spec.loader.exec_module(batch)


class PronunciationTest(unittest.TestCase):
    def test_only_complete_terms_and_preserve_foreign_input(self):
        source = '骑行踏频转每分钟，计圈。功率计心率。率先银行转弯踏实。<功率|GONG1 LV4>'
        expected = '骑<行|XING2><踏|TA4>频<转|ZHUAN4>每分钟，计<圈|QUAN1>。功<率|LV4>计心<率|LV4>。率先银行转弯踏实。<功率|GONG1 LV4>'
        self.assertEqual(batch.synthesis_text(source, 'ZH'), expected)
        self.assertEqual(batch.synthesis_text(expected, 'ZH'), expected)
        for language in ('JA', 'EN', 'AR', 'ES'):
            self.assertEqual(batch.synthesis_text(source, language), source)

    def test_japanese_counter_and_isolated_decimal_readings(self):
        for text,reading in (("一分","いっぷん"),("十三点七","じゅうさんてんなな"),("二十一点五","にじゅういってんご")):
            self.assertEqual(batch.synthesis_text(text,"JA"),f"<{text}|{reading}>")
        self.assertEqual(batch.synthesis_text("走行距離は十三点七キロメートルです。","JA"),"走行距離は十三点七キロメートルです。")

    def test_resume_checks_the_exact_text_sent_to_infer(self):
        # Exercise the actual batch runner, replacing only the heavyweight engine and audio decoding.
        with tempfile.TemporaryDirectory() as tmp, contextlib.ExitStack() as stack:
            root = Path(tmp)
            raw = '当前功率，心率。'
            spoken = '当前功<率|LV4>，心<率|LV4>。'
            items = root/'items.json'; ref = root/'ref.wav'; out = root/'out'
            items.write_text(json.dumps([{'id':'power','text':raw}]), encoding='utf-8'); ref.write_bytes(b'reference')
            model = MagicMock()
            def infer(**kw):
                self.assertEqual(kw['text'], spoken)
                self.assertEqual(Path(kw['spk_audio_prompt']), ref)
                Path(kw['output_path']).write_bytes(b'generated')
            model.infer.side_effect = infer
            torch = MagicMock(); torch.cuda.get_device_name.return_value = 'test'; torch.cuda.max_memory_allocated.return_value = 1; torch.cuda.max_memory_reserved.return_value = 2
            stack.enter_context(patch.dict(sys.modules, {'torch':torch, 'numpy':MagicMock(), 'indextts':MagicMock(),
                'indextts.infer_v2_5':SimpleNamespace(IndexTTS2=MagicMock(return_value=model)),
                'omegaconf':SimpleNamespace(OmegaConf=SimpleNamespace(load=lambda _:SimpleNamespace(version='2.5')))}))
            stack.enter_context(patch.object(batch,'BASE',root)); stack.enter_context(patch.object(batch,'SOURCE',root))
            stack.enter_context(patch.dict(os.environ)); stack.enter_context(patch.object(sys,'path',sys.path.copy()))
            stack.enter_context(patch.object(sys,'argv',['batch','--reference',str(ref),'--items',str(items),'--output',str(out)]))
            stack.enter_context(patch.object(batch,'validate_wav',lambda path: {'seconds':1,'sha256':batch.sha(path)}))
            stack.enter_context(contextlib.redirect_stdout(io.StringIO())); stack.callback(os.chdir,Path.cwd())
            self.assertEqual(batch.main(), 0)
            meta = out/'power.json'; record = json.loads(meta.read_text(encoding='utf-8'))
            self.assertEqual(record['identity']['textSha256'], hashlib.sha256(spoken.encode()).hexdigest())
            self.assertEqual(batch.main(), 0); model.infer.assert_called_once()
            record['identity']['textSha256'] = hashlib.sha256(raw.encode()).hexdigest()
            meta.write_text(json.dumps(record),encoding='utf-8')
            self.assertEqual(batch.main(), 0); self.assertEqual(model.infer.call_count, 2)
            self.assertEqual(json.loads(items.read_text(encoding='utf-8'))[0]['text'], raw)
            items.write_text(json.dumps([{'id':'power','text':raw,'durationFactor':1.1}]),encoding='utf-8')
            self.assertEqual(batch.main(),0)
            self.assertEqual(model.infer.call_args.kwargs['duration_factor'],1.1)
            self.assertEqual(model.infer.call_count,3)


if __name__=='__main__':
    unittest.main()
