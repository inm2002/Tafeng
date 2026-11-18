"""Isolated official IndexTTS-2.5 batch runner. Stdout is flushed NDJSON only."""
from __future__ import annotations
import argparse, contextlib, hashlib, json, os, re, sys, time, traceback
from pathlib import Path

BASE = Path(__file__).resolve().parent
SOURCE = BASE / 'source'
MODEL = BASE / 'models' / 'IndexTTS-2.5'
SOURCE_COMMIT = 'd9e41aac89fd00b3d71497fddb287b7f24613712'

# Match the cycling term, not the polyphonic character wherever it appears.
_TERM_READINGS = {
    '功率': '功<率|LV4>', '心率': '心<率|LV4>', '骑行': '骑<行|XING2>',
    '踏频': '<踏|TA4>频', '转每分钟': '<转|ZHUAN4>每分钟', '计圈': '计<圈|QUAN1>',
}
# Preserve any explicit pronunciation already supplied by a caller.
_TERM_PATTERN = re.compile(r'<[^<>]*\|[^<>]+>|' + '|'.join(map(re.escape, _TERM_READINGS)))

def synthesis_text(text, language):
    if language=='JA':
        return japanese_recording_text(text)
    if language != 'ZH':
        return text
    return _TERM_PATTERN.sub(lambda m: _TERM_READINGS.get(m[0], m[0]), text)

# Isolated counters have no sentence context to disambiguate 訓読み/音読み.
# Use the model's Japanese reading override while keeping visible text unchanged.
_JA_COUNTER_READINGS = {'一分':'<一分|いっぷん>'}
_JA_DIGITS = dict(zip("零〇一二三四五六七八九",
                      ("れい","れい","いち","に","さん","よん","ご","ろく","なな","はち","きゅう")))
_JA_DECIMAL = re.compile(r"([零〇一二三四五六七八九]|[二三四五六七八九]?十[一二三四五六七八九]?)点([一二三四五六七八九])")

def japanese_recording_text(text):
    """Give standalone decimal takes an explicit reading before they are joined to units."""
    decimal=_JA_DECIMAL.fullmatch(text)
    if not decimal:
        return _JA_COUNTER_READINGS.get(text,text)
    integer,fraction=decimal.groups()
    reading="".join("じゅう" if char=="十" else _JA_DIGITS[char] for char in integer)
    # Consonant doubling before ten (decimal point), e.g. 一点五 and 八点五.
    for ending,before_point in (("いち","いっ"),("はち","はっ"),("じゅう","じゅっ")):
        if reading.endswith(ending):
            reading=reading[:-len(ending)]+before_point
            break
    return f"<{text}|{reading}てん{_JA_DIGITS[fraction]}>"

def emit(value):
    print(json.dumps(value,ensure_ascii=False,allow_nan=False),flush=True)

def sha(path):
    with Path(path).open('rb') as f: return hashlib.file_digest(f,'sha256').hexdigest()

def validate_wav(path):
    import numpy as np
    import soundfile as sf
    data,sr=sf.read(str(path),dtype='float32',always_2d=True)
    if sr < 16000 or data.shape[1] != 1 or len(data)<sr*.08 or not np.isfinite(data).all():
        raise ValueError('Invalid generated audio format or duration')
    peak=float(np.max(np.abs(data))); rms=float(np.sqrt(np.mean(data**2)))
    if rms<.0001 or peak<.001: raise ValueError('Generated audio is silent')
    return dict(seconds=len(data)/sr,sampleRate=sr,channels=data.shape[1],samples=len(data),peak=peak,rms=rms,
                clippedSamples=int((np.abs(data)>=.9999).sum()),sha256=sha(path))

def main():
    p=argparse.ArgumentParser()
    p.add_argument('--reference',required=True);p.add_argument('--items',required=True)
    p.add_argument('--output',required=True);p.add_argument('--cancel-file')
    p.add_argument('--resume',action=argparse.BooleanOptionalAction,default=True)
    p.add_argument('--seed',type=int,default=20261118);p.add_argument('--threads',type=int,default=4)
    p.add_argument('--language',choices=['ZH','EN','JA','ES','AR'],default='ZH')
    args=p.parse_args()
    reference=Path(args.reference).resolve(strict=True); output=Path(args.output).resolve()
    items=json.loads(Path(args.items).read_text(encoding='utf-8-sig'))
    if not isinstance(items,list) or not items: raise ValueError('items must be a nonempty array')
    ids=set()
    for item in items:
        if not isinstance(item,dict) or not isinstance(item.get('id'),str) or not re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9_.-]{0,95}',item['id']):
            raise ValueError('Invalid id; use letters, numbers, period, underscore or hyphen')
        if item['id'] in ids or '..' in item['id']: raise ValueError('Duplicate or unsafe id')
        ids.add(item['id'])
        if not isinstance(item.get('text'),str) or not item['text'].strip() or len(item['text'])>2000:
            raise ValueError('Invalid item text')
        factor=item.get('durationFactor',1.0)
        if type(factor) not in (int,float) or not 0.8<=factor<=1.3:
            raise ValueError('Invalid speaking duration')
    cancel=Path(args.cancel_file).resolve() if args.cancel_file else None
    output.mkdir(parents=True,exist_ok=True)
    # Do not inherit another application's Numba/temporary cache directories.
    for name, folder in [('NUMBA_CACHE_DIR','numba'),('MPLCONFIGDIR','matplotlib'),('TMP','temp'),('TEMP','temp'),('TMPDIR','temp')]:
        cache = BASE / 'cache' / folder
        cache.mkdir(parents=True, exist_ok=True)
        os.environ[name] = str(cache)
    os.environ.update(HF_HUB_OFFLINE='1',TRANSFORMERS_OFFLINE='1',TOKENIZERS_PARALLELISM='false',
                      HF_HOME=str(BASE/'cache'/'huggingface'),MODELSCOPE_CACHE=str(BASE/'cache'/'modelscope'),
                      NLTK_DATA=str(BASE/'cache'/'nltk'),PYTHONUTF8='1')
    # Upstream uses relative helper cache paths; keep them in this isolated source directory.
    os.chdir(SOURCE);sys.path.insert(0,str(SOURCE))
    identity={'engine':'IndexTTS-2.5','sourceCommit':SOURCE_COMMIT,'referenceSha256':sha(reference),
              'language':args.language,'bf16':True,'seed':args.seed,'normalization':False,
              'sampling':{'do_sample':True,'top_p':.8,'top_k':30,'temperature':.8,'num_beams':3,
                          'length_penalty':0.,'repetition_penalty':10.}}
    model=None
    failed=0; completed=0
    for item in items:
        if cancel and cancel.exists():
            emit({'status':'cancelled','completed':completed,'total':len(items)});return 130
        item_id=item['id'];wav=output/f'{item_id}.wav';meta=output/f'{item_id}.json'
        spoken=synthesis_text(item['text'],args.language)
        item_identity={**identity,'textSha256':hashlib.sha256(spoken.encode('utf-8')).hexdigest()}
        factor=item.get('durationFactor',1.0)
        if factor!=1.0:
            item_identity['durationFactor']=factor
        if args.resume and wav.exists() and meta.exists():
            try:
                previous=json.loads(meta.read_text(encoding='utf-8'))
                metrics=validate_wav(wav)
                if previous.get('identity')==item_identity and previous.get('audio',{}).get('sha256')==metrics['sha256']:
                    emit({'id':item_id,'status':'skipped','path':str(wav),**metrics});completed+=1;continue
            except (ValueError,OSError,RuntimeError): pass
        if model is None:
            emit({'status':'loading','engine':'IndexTTS-2.5'})
            started=time.perf_counter()
            with contextlib.redirect_stdout(sys.stderr):
                import torch, numpy as np, random
                from indextts.infer_v2_5 import IndexTTS2
                from omegaconf import OmegaConf
                if str(OmegaConf.load(MODEL/'config.yaml').version)!='2.5': raise ValueError('Expected official IndexTTS-2.5 model')
                if not torch.cuda.is_available(): raise RuntimeError('CUDA unavailable; select the isolated CUDA Python runtime')
                torch.set_num_threads(max(1,args.threads))
                model=IndexTTS2(cfg_path=str(MODEL/'config.yaml'),model_dir=str(MODEL),device='cuda:0',
                                use_bf16=True,use_cuda_kernel=False,use_deepspeed=False,
                                use_accel=False,use_torch_compile=False,use_qwen_emo=False)
            emit({'status':'ready','loadSeconds':time.perf_counter()-started,'device':torch.cuda.get_device_name(0)})
        started=time.perf_counter();tmp=output/f'{item_id}.generating.wav'
        emit({'id':item_id,'status':'generating'})
        try:
            # Stable per-item seed makes resume independent of earlier items.
            seed=(args.seed+int(hashlib.sha256(item_id.encode()).hexdigest()[:8],16))%(2**31)
            random.seed(seed);np.random.seed(seed);torch.manual_seed(seed);torch.cuda.manual_seed_all(seed)
            torch.cuda.reset_peak_memory_stats()
            with contextlib.redirect_stdout(sys.stderr):
                model.infer(spk_audio_prompt=str(reference),text=spoken,lang=args.language,output_path=str(tmp),
                            verbose=False,use_random=False,text_normalization=False,duration_factor=factor,**identity['sampling'])
            torch.cuda.synchronize()
            generation=time.perf_counter()-started
            audio=validate_wav(tmp)
            tmp.replace(wav)
            record={'id':item_id,'status':'complete','identity':item_identity,'audio':audio,
                    'generationSeconds':generation,'rtf':generation/audio['seconds'],
                    'cudaPeakAllocatedBytes':torch.cuda.max_memory_allocated(),
                    'cudaPeakReservedBytes':torch.cuda.max_memory_reserved()}
            meta.write_text(json.dumps(record,ensure_ascii=False,indent=2),encoding='utf-8')
            emit({'id':item_id,'status':'complete','path':str(wav),**audio,'generationSeconds':generation})
            completed+=1
        except Exception as ex:
            failed+=1
            emit({'id':item_id,'status':'failed','error':str(ex),'generationSeconds':time.perf_counter()-started})
            traceback.print_exc(file=sys.stderr)
            if 'out of memory' in str(ex).lower(): break
    emit({'status':'finished','completed':completed,'failed':failed,'total':len(items)})
    return 1 if failed else 0

if __name__=='__main__':
    for stream in (sys.stdout,sys.stderr):
        if hasattr(stream,'reconfigure'): stream.reconfigure(encoding='utf-8',errors='replace')
    try: sys.exit(main())
    except Exception as ex:
        emit({'status':'fatal','error':str(ex)});traceback.print_exc(file=sys.stderr);sys.exit(1)
