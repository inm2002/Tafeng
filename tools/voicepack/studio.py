"""Loopback workbench. Projects survive restarts; native model processes belong to this host."""
from __future__ import annotations
import argparse, ctypes, hashlib, json, math, os, re, secrets, shutil, subprocess, threading, time, uuid, webbrowser
import tempfile, zipfile
import studio_shelf as shelf
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlparse, quote, unquote
from pack_core import LANGUAGES, library_items, build_package, master_audio, compose, utf16_length
from pack_core import speech_rhythm, synthesis_items, NAV_KEYS, LEGACY_NAV_WORDS, navigation_sentences

HERE=Path(__file__).resolve().parent
WORK=HERE/"projects"
CONFIG=HERE/"index-runtime/runtime-config.json"
TOKEN=secrets.token_urlsafe(24)
LOCK=threading.RLock()
ACTIVE={"starting","generating","packaging","stopping"}
STATE={"status":"idle","completed":0,"total":0,"message":"选择参考音频，先做一组试听。"}
CURRENT=None
WORKER=None
SESSION_LOCK=None
LAST_CHECKPOINT=0.0

def runtime():
    try:
        config=json.loads(CONFIG.read_text(encoding="utf-8-sig"))
        command=config.get("command") or []
        if not config.get("ready") or not command:
            return {**config,"ready":False,"issue":"请根据工作室使用说明配置 IndexTTS-2.5。"}
        if not isinstance(command, list) or not all(isinstance(part, str) for part in command):
            raise ValueError("invalid command")
        command = [str((CONFIG.parent / part).resolve()) if index == 0 or part.endswith(".py") else part
                   for index, part in enumerate(command)]
        config["command"] = command
        if not Path(command[0]).is_file() or any(not Path(part).is_file() for part in command if part.endswith(".py")):
            return {**config,"ready":False,"issue":"找不到制作程序，请检查 index-runtime/runtime-config.json 中的路径。"}
        source = CONFIG.parent/"source"
        if not (source/"indextts/infer_v2_5.py").is_file() or not (source/"LICENSE").is_file():
            return {**config,"ready":False,"issue":"请按运行器说明准备 IndexTTS-2.5 源码及随附许可。"}
        model=CONFIG.parent/"models"/"IndexTTS-2.5"
        for name in ("config.yaml", "gpt.pth", "s2mel.pth", "codec.pth", "feat1.pt", "feat2.pt",
                     "wav2vec2bert_stats.pt", "multilingual_zh_ja_yue_char_del.tiktoken",
                     "hf_cache/w2v-bert-2.0/config.json", "hf_cache/w2v-bert-2.0/preprocessor_config.json",
                     "hf_cache/w2v-bert-2.0/model.safetensors", "hf_cache/campplus_cn_common.bin",
                     "hf_cache/bigvgan/config.json", "hf_cache/bigvgan/bigvgan_generator.pt"):
            if not (model/name).is_file():
                return {**config,"ready":False,"issue":f"模型目录缺少 {name}，请按运行器说明补齐。"}
        return config
    except FileNotFoundError:
        return {"ready":False,"command":[],"issue":"尚未配置合成引擎。可直接管理已有语音包，制作新声音请先查看使用说明。"}
    except (OSError,ValueError,AttributeError,TypeError):
        return {"ready":False,"command":[],"issue":"无法读取制作配置，请检查 index-runtime/runtime-config.json。"}

def ffmpeg():
    candidates=[HERE/"bin/ffmpeg.exe"]
    try:
        configured=json.loads(CONFIG.read_text(encoding="utf-8-sig")).get("ffmpeg")
        if configured:
            candidates.append(CONFIG.parent/configured)
    except (OSError, ValueError, TypeError, AttributeError):
        pass
    path=shutil.which("ffmpeg")
    if path:candidates.append(Path(path))
    return next((p for p in candidates if p.is_file()),None)

def atomic_json(path,data):
    temporary=path.with_suffix(path.suffix+".tmp")
    temporary.write_text(json.dumps(data,ensure_ascii=False,indent=2),encoding="utf-8")
    # Windows readers can briefly hold the old file without delete sharing.
    for attempt in range(8):
        try:
            temporary.replace(path)
            return
        except PermissionError:
            if os.name!="nt" or attempt==7:
                raise
            time.sleep(min(.35,.025*2**attempt))

def project_path(identity):
    if not isinstance(identity,str) or not re.fullmatch(r"[a-f0-9]{32}",identity):raise ValueError("制作项目不存在")
    return WORK/identity

def update(**kwargs):
    global LAST_CHECKPOINT
    with LOCK:
        previous=STATE.get("status")
        STATE.update(kwargs,updatedAt=time.time())
        now=time.monotonic()
        if STATE.get("projectId") and (STATE["status"]!=previous or now-LAST_CHECKPOINT>=1):
            atomic_json(project_path(STATE["projectId"])/"state.json",STATE)
            LAST_CHECKPOINT=now

def stored_project(project):
    meta=json.loads((project/"project.json").read_text(encoding="utf-8"))
    state={}
    for filename in ("state.json","result.json"):
        try:state=json.loads((project/filename).read_text(encoding="utf-8"));break
        except (OSError,ValueError):pass
    state.update(projectId=project.name,name=meta["name"],locale=meta["locale"],referenceLanguage=meta.get("referenceLanguage","unspecified"),archived=bool(meta.get("archived")))
    state["referenceSource"]=meta.get("referenceSource","")
    state.setdefault("kind","full")  # Older projects were already complete-library jobs.
    if state.get("status") in ACTIVE or not state.get("status"):
        state.update(status="interrupted",canResume=True,message="上次制作已中断，完成的片段已保留。可继续制作。")
    state.setdefault("completed",0);state.setdefault("total",0);state.setdefault("updatedAt",project.stat().st_mtime)
    return state

def projects():
    found=[]
    for folder in WORK.iterdir():
        if not folder.is_dir() or not re.fullmatch(r"[a-f0-9]{32}",folder.name):continue
        try:
            found.append(dict(STATE) if WORKER and WORKER.is_alive() and STATE.get("projectId")==folder.name else stored_project(folder))
        except (OSError,ValueError,KeyError):continue
    return sorted(found,key=lambda s:s.get("updatedAt",0),reverse=True)

def restore():
    candidates=[p for p in projects() if not p.get("archived")]
    if candidates:STATE.clear();STATE.update(candidates[0])

def shelf_publish(package, project_id):
    return shelf.add(WORK/"packages", package, project_id)

def refresh_recipe(project, locale):
    old_items=json.loads((project/"items.json").read_text(encoding="utf-8"))
    template=library_items(any(i["id"]=="n.999" for i in old_items),locale)
    template_by_id={i["id"]:i for i in template}
    legacy_ja={"label.distance":"走行距離","label.speed":"平均速度","label.power":"パワー",
               "label.heart_rate":"心拍数","label.cadence":"ケイデンス","label.duration":"走行時間",
               "unit.kmh":"キロメートル毎時","unit.bpm":"拍毎分","unit.rpm":"回転毎分"}
    legacy={"event.nav."+key: word for key,word in zip(NAV_KEYS,LEGACY_NAV_WORDS[locale])}
    if locale=="ja-JP":
        legacy.update(legacy_ja)
    previous=json.loads((HERE/"previous-prompts.json").read_text(encoding="utf-8")).get(locale,{})
    old={item["id"]:item for item in old_items}
    def use_template(item):
        key=item["id"]
        saved=old.get(key)
        if saved is None:
            return {**item,"templateText":item["text"]}
        defaults=(previous.get(key),legacy.get(key),saved.get("templateText"))
        text=item["text"] if saved["text"] in defaults else saved["text"]
        return {**item,**saved,"text":text,"templateText":item["text"]}
    items=[use_template(item) for item in template if item["group"]!="导航整句"]
    items.extend(use_template(item) for item in navigation_sentences(items,locale))
    items.extend(item for item in old_items if item["id"] not in template_by_id)
    atomic_json(project/"items.json",items)
    atomic_json(project/"trial-items.json",trial_items(items,locale))

def catalog_edit(request):
    key=request.get("id")
    is_pack=request.get("kind")=="package"
    with shelf.LOCK:
        folder=shelf.locate(WORK/"packages", key) if is_pack else project_path(key)
        if not is_pack and key==STATE.get("projectId") and STATE.get("status") in ACTIVE:
            raise ValueError("请在本次制作完成或暂停后整理这个项目")
        target=folder/("library.json" if is_pack else "project.json")
        record=json.loads(target.read_text(encoding="utf-8"))
        if "name" in request:
            name=request["name"]
            if not isinstance(name,str) or not name.strip() or utf16_length(name.strip())>40 or any(ord(c)<32 for c in name):
                raise ValueError("名称可填写 1–40 字")
            record["name"]=name.strip()
        if "archived" in request:
            if not isinstance(request["archived"],bool):raise ValueError("归档状态无效")
            record["archived"]=request["archived"]
        atomic_json(target,record)
        if not is_pack and key==STATE.get("projectId"):
            if record.get("archived"):STATE.clear();STATE.update(status="idle")
            else:STATE.update(name=record["name"])

class OwnedProcess:
    """KILL_ON_JOB_CLOSE also handles a Windows console close or host crash."""
    def __init__(self,command):
        self.job=None;self.process=None;self.lock=threading.Lock()
        if os.name=="nt":
            from ctypes import wintypes as w
            class Basic(ctypes.Structure):
                _fields_=[("ProcessTime",ctypes.c_int64),("JobTime",ctypes.c_int64),("Flags",w.DWORD),
                    ("MinWorkingSet",ctypes.c_size_t),("MaxWorkingSet",ctypes.c_size_t),("ProcessLimit",w.DWORD),
                    ("Affinity",ctypes.c_size_t),("Priority",w.DWORD),("Scheduling",w.DWORD)]
            class Io(ctypes.Structure):
                _fields_=[(name,ctypes.c_uint64) for name in ("ReadCount","WriteCount","OtherCount","ReadBytes","WriteBytes","OtherBytes")]
            class Extended(ctypes.Structure):
                _fields_=[("Basic",Basic),("Io",Io),("ProcessMemory",ctypes.c_size_t),("JobMemory",ctypes.c_size_t),
                    ("PeakProcessMemory",ctypes.c_size_t),("PeakJobMemory",ctypes.c_size_t)]
            self.kernel=ctypes.WinDLL("kernel32",use_last_error=True)
            self.kernel.CreateJobObjectW.argtypes=[ctypes.c_void_p,w.LPCWSTR];self.kernel.CreateJobObjectW.restype=w.HANDLE
            self.kernel.SetInformationJobObject.argtypes=[w.HANDLE,ctypes.c_int,ctypes.c_void_p,w.DWORD]
            self.kernel.AssignProcessToJobObject.argtypes=[w.HANDLE,w.HANDLE]
            self.kernel.CloseHandle.argtypes=[w.HANDLE]
            self.job=self.kernel.CreateJobObjectW(None,None)
            info=Extended();info.Basic.Flags=0x2000
            if not self.job or not self.kernel.SetInformationJobObject(self.job,9,ctypes.byref(info),ctypes.sizeof(info)):
                self.close();raise OSError("无法建立受控模型进程，请重新启动工具")
        try:
            self.process=subprocess.Popen(command,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True,
                encoding="utf-8",errors="replace",cwd=HERE,creationflags=getattr(subprocess,"CREATE_NO_WINDOW",0),start_new_session=os.name!="nt")
            if self.job and not self.kernel.AssignProcessToJobObject(self.job,int(self.process._handle)):
                self.process.kill();self.process.wait(timeout=10);raise OSError("系统无法安全托管模型进程，已停止启动")
        except BaseException:self.close();raise

    def close(self):
        with self.lock:
            if self.job:self.kernel.CloseHandle(self.job);self.job=None
            if self.process and self.process.poll() is None:
                if os.name!="nt":
                    import signal
                    try:os.killpg(self.process.pid,signal.SIGTERM)
                    except ProcessLookupError:pass
                else:self.process.kill()

TRIAL_SENTENCES={
 "zh-CN":["已骑行十二点五公里，平均时速二十八公里。","功率二百一十八瓦，心率每分钟一百四十六次。","前方五十米，右转。"],
 "en-US":["Distance, twelve point five kilometers. Average speed, twenty-eight kilometers per hour.","Power, two hundred eighteen watts. Heart rate, one hundred forty-six beats per minute.","In fifty meters, turn right."],
 "ja-JP":["走行距離、十二点五キロ。平均時速、二十八キロ。","パワー、二百十八ワット。心拍数、毎分百四十六拍。","五十メートル先、右へ。"],
 "es-ES":["Distancia doce coma cinco kilómetros. Velocidad media veintiocho kilómetros por hora.","Potencia doscientos dieciocho vatios. Frecuencia cardíaca ciento cuarenta y seis latidos por minuto.","Recorrido en pausa. Continúa cuando estés listo."],
 "ar-SA":["المسافة اثنا عشر فاصلة خمسة كيلومتر. متوسط السرعة ثمانية وعشرون كيلومتر في الساعة.","القدرة مئتان وثمانية عشر واط. معدل ضربات القلب مئة وست وأربعون نبضة في الدقيقة.","تم إيقاف الرحلة مؤقتا. تابع عندما تكون مستعدا."]}

def trial_items(items,locale):
    wanted={"n.28","n.218","n.146","label.distance","unit.km"}
    wanted.update({"n.12", "decimal.5", "label.heart_rate", "unit.bpm", "label.power", "unit.watt"} if locale=="zh-CN" else {"n.12_5"})
    if any(item["id"]=="phrase.distance.12_5" for item in items):
        wanted.remove("n.28")
        wanted.add("phrase.distance.12_5")
    wanted.update({"label.power","unit.watt","label.heart_rate","unit.bpm","value.heart_rate.146",
                   "lead.distance","lead.power","lead.heart_rate"})
    if locale=="ja-JP":
        wanted.update({"time.minute.1","time.minute.8","value.power.218"})
    return [i for i in items if i["id"] in wanted]+[{"id":f"trial.sentence.{i}","text":s,"group":"整句试听"} for i,s in enumerate(TRIAL_SENTENCES[locale],1)]

def assert_idle():
    if STATE.get("status") in ACTIVE or (WORKER and WORKER.is_alive()):raise ValueError("已有制作任务，请等待或停止后再开始")

def start_job(project,kind):
    global WORKER
    assert_idle()
    (project/"cancel.request").unlink(missing_ok=True)
    meta=json.loads((project/"project.json").read_text(encoding="utf-8"))
    total=len(json.loads((project/("trial-items.json" if kind=="trial" else "items.json")).read_text(encoding="utf-8")))
    STATE.clear()
    update(status="starting",kind=kind,canResume=False,completed=0,total=total,startedAt=time.time(),projectId=project.name,name=meta["name"],
        locale=meta["locale"],referenceLanguage=meta.get("referenceLanguage","unspecified"),
        message="正在准备少量试听…" if kind=="trial" else "正在准备完整语音包…")
    WORKER=threading.Thread(target=run_job,args=(project,kind),daemon=True);WORKER.start()

def launch_generator(command,cancel):
    global CURRENT
    # Publish state and process ownership atomically with request_cancel(). Otherwise a stop
    # received after the file check could be overwritten by "generating" and lose its deadline.
    with LOCK:
        if cancel.exists():raise InterruptedError("制作已停止，已完成的片段保留。")
        update(status="generating",message="正在加载模型。首次加载可能需要一些时间。")
        child=OwnedProcess(command)
        CURRENT=child
        return child

def run_job(project,kind):
    global CURRENT,WORKER
    child=None;cancel=project/"cancel.request"
    try:
        meta=json.loads((project/"project.json").read_text(encoding="utf-8"));cfg=runtime()
        if not cfg.get("ready") or not cfg.get("command"):raise ValueError("IndexTTS-2.5 尚未准备完成，请查看使用说明。")
        converter=ffmpeg()
        if converter is None:raise ValueError("未找到 FFmpeg，请按使用说明配置。")
        items_file=project/("trial-items.json" if kind=="trial" else "items.json")
        items=json.loads(items_file.read_text(encoding="utf-8"))
        rhythm=speech_rhythm(meta["locale"],meta.get("pace","normal"))
        # Previously saved projects preserve their original rhythms until a new audition is requested.
        if "pace" not in meta:
            rhythm["labelPauseMs"]=30
        run_items=project/(kind+"-synthesis.json")
        atomic_json(run_items,synthesis_items(items,rhythm))
        params={"reference":str(project/"reference.wav"),"items":str(run_items),"output":str(project/"generated"),"cancel":str(cancel),"language":meta["locale"].split("-")[0].upper()}
        command=[str(s).format(**params) for s in cfg["command"]]
        child=launch_generator(command,cancel)
        done=set()
        durations=[]
        item_names={item["id"]:item["text"] for item in items}
        failure=""
        with (project/"generation.log").open("a",encoding="utf-8") as log:
            for line in child.process.stdout:
                log.write(line);log.flush()
                try:
                    event=json.loads(line)
                    if not isinstance(event,dict):
                        continue
                    if event.get("status") in ("fatal","failed") and not failure:
                        failure=str(event.get("error","")).lower()
                    if event.get("status")=="generating" and not cancel.exists():
                        update(currentText=item_names.get(event.get("id"),""))
                    if event.get("id") and event.get("status") in ("complete","skipped"):
                        done.add(event["id"])
                        seconds=event.get("generationSeconds")
                        if event.get("status")=="complete" and isinstance(seconds,(float,int)) and seconds>0:
                            durations.append(seconds)
                        estimate=sum(durations[-20:])/min(len(durations),20)*(len(items)-len(done)) if len(durations)>=3 else None
                        update(completed=len(done),estimateSeconds=estimate,message=f"正在制作 {len(done)} / {len(items)} 个片段" if not cancel.exists() else "正在停止，完成的片段将保留…")
                except (ValueError,TypeError):pass
        code=child.process.wait()
        if cancel.exists():raise InterruptedError("制作已停止，已完成的片段保留，可继续制作。")
        if code!=0:
            if "out of memory" in failure:
                raise ValueError("显存不足。请关闭其他占用显卡的程序，再点「继续制作」。")
            if "cuda unavailable" in failure:
                raise ValueError("合成引擎无法使用显卡。请检查 NVIDIA 驱动及工作室的运行环境，然后继续制作。")
            if any(text in failure for text in ("no space left","disk full","not enough space","磁盘空间不足")):
                raise ValueError("保存空间不足。请为工作室所在磁盘腾出空间，然后继续制作。")
            raise ValueError("生成中断，进度已保存。可以继续制作，详细原因见本项目的 generation.log。")
        update(status="packaging",completed=0,total=len(items),currentText="",estimateSeconds=None,message="正在检查声音片段…")
        def progress(done_count,total_count):
            update(completed=done_count,total=total_count,message=f"正在检查与整理 {done_count} / {total_count} 个片段")
        def check_cancelled():
            if cancel.exists():raise InterruptedError("制作已停止，完成的片段已保留。")
        if kind=="trial":
            paths={};previews=[]
            for index,item in enumerate(items):
                if cancel.exists():raise InterruptedError("试听制作已停止，完成的片段已保留。")
                target=project/"trial-mastered"/(item["id"]+".wav")
                master_audio(project/"generated"/(item["id"]+".wav"),target,converter)
                paths[item["id"]]=target
                previews.append({"text":item["text"],"group":item["group"],"url":f"/file/{project.name}/trial-mastered/{target.name}"})
                progress(index+1,len(items))
            stitched=project/"trial-mastered/distance-composed.wav"
            scheme="zh-hierarchical-v1" if meta["locale"]=="zh-CN" else "whole-number-v1"
            compose(paths,[("distance","12.5")],stitched,scheme,rhythm)
            previews.sort(key=lambda p:p["group"]!="整句试听")
            distance_text="12.5 公里 · 常用整句" if "phrase.distance.12_5" in paths else "12.5 公里 · 数值拼接"
            previews.insert(3,{"text":distance_text,"group":"手机播报","url":f"/file/{project.name}/trial-mastered/{stitched.name}"})
            # Old resumable trial plans do not include these four labels/units.
            if {'label.power','unit.watt','n.218','label.heart_rate','unit.bpm','n.146'} <= paths.keys():
                metrics_sample = project/'trial-mastered/metrics-composed.wav'
                compose(paths, [('power','218'), ('heart_rate','146')], metrics_sample,scheme,rhythm)
                previews.insert(4, {'text':'功率 218 W、心率 146 bpm', 'group':'拼接试听',
                                    'url':f'/file/{project.name}/trial-mastered/{metrics_sample.name}'})
            update(status="trial_ready",message="试听已完成。确认音色、数字与衔接后，再制作完整语音包。",canResume=False,
                previews=previews,pace=meta.get("pace","normal"),fullCount=len(json.loads((project/"items.json").read_text(encoding="utf-8"))))
        else:
            generator={"engine":"IndexTTS-2.5","revision":cfg.get("sourceCommit",""),"referenceSha256":hashlib.sha256((project/"reference.wav").read_bytes()).hexdigest(),"referenceLanguage":meta.get("referenceLanguage","unspecified")}
            if meta.get("referenceSource"):generator["referenceSource"]=meta["referenceSource"]
            generator["rhythm"]=rhythm
            prior=[entry["revision"] for entry in shelf.entries(WORK/"packages") if entry["packId"]==meta["packId"]]
            manifest_file=project/"manifest.json"
            if manifest_file.exists(): prior.append(json.loads(manifest_file.read_text(encoding="utf-8")).get("revision",1))
            revision=max(prior,default=0)+1
            package=build_package(project,meta["name"],meta["packId"],items,generator,converter,meta["locale"],progress=progress,cancelled=check_cancelled,revision=revision)
            collection_issue=""
            try:shelf_publish(package, project.name)
            except OSError:
                collection_issue="成品已保存在项目中，暂时无法加入成品库。可以先导出，检查磁盘空间后再从制作项目加入。"
            update(status="completed",completed=len(items),total=len(items),message="语音包已完成。试听实际拼接的播报，再导出到手机。",
                download=f"/file/{project.name}/{package.name}",preview=f"/file/{project.name}/mastered/preview.summary.wav",bytes=package.stat().st_size,canResume=False,collectionIssue=collection_issue)
            atomic_json(project/"result.json",STATE)
    except Exception as e:
        update(status="cancelled" if cancel.exists() or isinstance(e,InterruptedError) else "failed",message=str(e)[:300],canResume=True)
    finally:
        if child:
            child.close()
            try:child.process.wait(timeout=10)
            except (subprocess.TimeoutExpired,AttributeError):pass
            if child.process and child.process.stdout:child.process.stdout.close()
        with LOCK:
            if CURRENT is child:CURRENT=None
            WORKER=None

def request_cancel():
    if STATE.get("status") not in ACTIVE:return
    identity=STATE["projectId"]
    project_path(identity).joinpath("cancel.request").touch()
    update(status="stopping",message="正在停止，完成的片段将保留…",canResume=False)
    def bounded_stop():
        with LOCK:
            if CURRENT and STATE.get("projectId")==identity and STATE.get("status")=="stopping":CURRENT.close()
    timer=threading.Timer(30,bounded_stop);timer.daemon=True;timer.start()

class Handler(BaseHTTPRequestHandler):
    server_version="TafengVoiceStudio/2"
    def log_message(self,*args):pass
    def safe_request(self,mutate=False):
        expected=f"127.0.0.1:{self.server.server_port}"
        return self.headers.get("Host","")==expected and self.headers.get("Origin") in (None,"http://"+expected) and (not mutate or self.headers.get("X-Tafeng-Token")==TOKEN)
    def send(self,status,data,kind="application/json; charset=utf-8",filename=None):
        self.send_response(status);self.send_header("Content-Type",kind);self.send_header("Content-Length",str(len(data)))
        self.send_header("Cache-Control","no-store");self.send_header("X-Content-Type-Options","nosniff")
        if filename:self.send_header("Content-Disposition","attachment; filename*=UTF-8''"+quote(filename))
        self.end_headers()
        try:self.wfile.write(data)
        except (BrokenPipeError,ConnectionResetError):pass
    def json(self,data,status=200):self.send(status,json.dumps(data,ensure_ascii=False).encode())
    def do_GET(self):
        if not self.safe_request():self.json({"error":"仅接受本机访问"},403);return
        path=unquote(urlparse(self.path).path)
        if path=="/":self.send(200,(HERE/"studio.html").read_text(encoding="utf-8").replace("{{TOKEN}}",TOKEN).encode(),"text/html; charset=utf-8")
        elif path in ("/guide", "/guide.txt"):
            guide = (HERE / "README.md").read_text(encoding="utf-8")
            page = ("<!doctype html><html lang='zh-CN'><meta charset='utf-8'>"
                    "<meta name='viewport' content='width=device-width, initial-scale=1'>"
                    "<title>踏风语音工作室 · 使用指南</title>"
                    "<style>body{max-width:48rem;margin:2rem auto;padding:0 1.2rem;"
                    "font:1rem/1.8 system-ui,sans-serif;color:#25352c;background:#faf9f5}"
                    "h2{margin-top:2rem}li{margin:.7rem 0}a{color:#315b44}"
                    "pre{padding:1rem;overflow:auto;background:#eeeee7}"
                    "code{overflow-wrap:anywhere}img{max-width:100%;height:auto}</style><main>" + guide + "</main></html>")
            self.send(200, page.encode(), "text/html; charset=utf-8")
        elif path in ("/studio-guide.webp", "/studio-library.gif", "/tafeng-icon.png"):
            kind = {".gif":"image/gif", ".webp":"image/webp", ".png":"image/png"}[Path(path).suffix]
            self.send(200, (HERE / path[1:]).read_bytes(), kind)
        elif path in ("/FORMAT.md", "/index-runtime/README.md"):
            self.send(200, (HERE / path[1:]).read_bytes(), "text/plain; charset=utf-8")
        elif path in ("/studio.css","/studio.js","/catalog.js"):
            asset,kind={"/studio.css":("studio.css","text/css"),"/studio.js":("studio.js","application/javascript"),"/catalog.js":("catalog.js","application/javascript")}[path]
            self.send(200,(HERE/asset).read_bytes(),kind+"; charset=utf-8")
        elif path=="/api/state":
            with LOCK:data=dict(STATE)
            config=runtime()
            data.update(engineReady=config.get("ready",False),engineIssue=config.get("issue"),ffmpegReady=ffmpeg() is not None,languages=LANGUAGES);self.json(data)
        elif path=="/api/projects":
            with LOCK:
                fields=("projectId","name","locale","status","canResume","updatedAt","archived","preview","download","previews","referenceLanguage","referenceSource")
                rows=[{key:p.get(key) for key in fields} for p in projects()]
            self.json({"projects":rows})
        elif path=="/api/packages":
            with shelf.LOCK:rows=shelf.entries(WORK/"packages")
            self.json({"packages":rows})
        elif re.fullmatch(r"/packages/[a-f0-9]{64}/prompts",path):
            try:self.json(shelf.prompts(WORK/"packages",path.split("/")[2]))
            except (OSError,ValueError,KeyError,zipfile.BadZipFile):self.json({"error":"无法读取语音包的播报清单"},404)
        elif re.fullmatch(r"/packages/[a-f0-9]{64}/(preview|download)",path):
            _,_,key,action=path.split("/")
            try:
                folder=shelf.locate(WORK/"packages", key)
                meta=shelf.read_meta(folder)
                filename=re.sub(r'[<>:"/\\|?*\x00-\x1f]',"_",meta["name"]).strip(" .") or "语音包"
                self.send_file(folder/("preview.wav" if action=="preview" else "package.tfvoice"),
                    "audio/wav" if action=="preview" else "application/octet-stream",
                    None if action=="preview" else f"{filename}-{meta['locale']}-v{meta['revision']}.tfvoice")
            except (OSError,ValueError):self.json({"error":"成品文件不可用"},404)
        elif path.startswith("/file/"):
            target=(WORK/path[len("/file/"):]).resolve()
            if not target.is_relative_to(WORK.resolve()) or target.suffix not in (".wav",".tfvoice") or not target.is_file():self.json({"error":"文件不存在"},404);return
            filename=None
            if target.suffix==".tfvoice":
                try:
                    meta=json.loads((target.parent/"project.json").read_text(encoding="utf-8"))
                    display=re.sub(r'[<>:"/\\|?*\x00-\x1f]',"_",meta["name"]).strip(" .")
                    filename=f"{display or '踏风语音'}-{meta['locale']}.tfvoice"
                except (ValueError,OSError,KeyError):filename=target.name
            self.send_file(target,"audio/wav" if target.suffix==".wav" else "application/octet-stream",filename)
        else:self.json({"error":"页面不存在"},404)
    def send_file(self,path,kind,filename):
        with path.open("rb") as source:
            self.send_response(200);self.send_header("Content-Type",kind)
            self.send_header("Content-Length",str(os.fstat(source.fileno()).st_size))
            self.send_header("X-Content-Type-Options","nosniff")
            if filename:self.send_header("Content-Disposition","attachment; filename*=UTF-8''"+quote(filename))
            self.end_headers()
            try:shutil.copyfileobj(source,self.wfile,128*1024)
            except (BrokenPipeError,ConnectionResetError):pass
    def do_POST(self):
        if not self.safe_request(True):self.json({"error":"请求来源不正确，请重新打开工具"},403);return
        try:
            length=int(self.headers.get("Content-Length","0"))
            path=urlparse(self.path).path
            if path=="/api/import-package":
                if not 0<length<=shelf.MAX_BYTES:raise ValueError("请选择 256 MB 以内的语音包")
                with tempfile.TemporaryDirectory(dir=WORK) as tmp:
                    source=Path(tmp)/"upload.tfvoice"
                    with source.open("wb") as out:
                        remaining=length
                        while remaining:
                            chunk=self.rfile.read(min(128*1024,remaining))
                            if not chunk:raise ValueError("语音包传输中断")
                            out.write(chunk);remaining-=len(chunk)
                    item,added=shelf.add(WORK/"packages",source)
                self.json({"package":item,"added":added});return
            if not 0<length<=20*1024*1024:raise ValueError("文件过大或请求为空，参考音频请控制在 20 MB 内")
            data=self.rfile.read(length)
            if path=="/api/reference":self.import_reference(data);return
            request=json.loads(data)
            if not isinstance(request,dict):raise ValueError("请求内容不正确，请重新打开工具")
            if path=="/api/package-sample":
                audio=shelf.sample(WORK/"packages",request.get("key"),request.get("metric"),request.get("value"),request.get("event"))
                self.send(200,audio,"audio/wav");return
            if path=="/api/collect":
                project=project_path(request["projectId"])
                meta=json.loads((project/"project.json").read_text(encoding="utf-8"))
                if not re.fullmatch(r"[a-z0-9][a-z0-9._-]{0,79}",meta["packId"]):raise ValueError("项目标识无效")
                item,added=shelf_publish(project/(meta["packId"]+".tfvoice"),project.name)
                self.json({"package":item,"added":added});return
            with LOCK:
                if path in ("/api/build","/api/resume","/api/cancel") and request.get("projectId",STATE.get("projectId"))!=STATE.get("projectId"):
                    raise ValueError("当前项目已切换，请重新打开要操作的声音。")
                if path=="/api/create":
                    assert_idle()
                    if not runtime().get("ready"):raise ValueError("IndexTTS-2.5 引擎尚未准备好")
                    name=str(request.get("name","")).strip();locale=request.get("locale");reference=request.get("reference","")
                    ref_language=request.get("referenceLanguage","unspecified")
                    pace=request.get("pace","auto")
                    speech_rhythm(locale,pace)
                    ref_source=str(request.get("referenceSource","")).strip()
                    if not name or utf16_length(name)>40 or any(ord(c)<32 for c in name):raise ValueError("请填写 1–40 字的声音名称")
                    if utf16_length(ref_source)>60 or any(ord(c)<32 for c in ref_source):raise ValueError("来源署名请控制在 60 字以内，不含换行")
                    if locale not in LANGUAGES or ref_language not in ("ja","zh","en","es","ar","unspecified"):raise ValueError("请选择参考语言和播报语言")
                    if not isinstance(reference,str) or not re.fullmatch(r"[a-f0-9]{32}",reference):raise ValueError("请先导入参考音频")
                    src=WORK/"incoming"/(reference+".reference.wav")
                    if not src.is_file():raise ValueError("参考音频已失效，请重新选择")
                    items=library_items(bool(request.get("extended")),locale)
                    project=WORK/uuid.uuid4().hex;project.mkdir(parents=True);shutil.copy2(src,project/"reference.wav")
                    meta={"name":name,"locale":locale,"packId":"voice-"+project.name[:12]+"-"+locale.lower(),"referenceLanguage":ref_language,"referenceSource":ref_source,"pace":pace}
                    atomic_json(project/"project.json",meta);atomic_json(project/"items.json",items)
                    atomic_json(project/"trial-items.json",trial_items(items,locale));start_job(project,"trial")
                elif path=="/api/pace":
                    assert_idle()
                    if STATE.get("status")!="trial_ready" or request.get("projectId")!=STATE.get("projectId"):
                        raise ValueError("请打开已完成试听的项目，再调整节奏")
                    project=project_path(STATE["projectId"])
                    meta=json.loads((project/"project.json").read_text(encoding="utf-8"))
                    pace=request.get("pace")
                    speech_rhythm(meta["locale"],pace)
                    refresh_recipe(project,meta["locale"])
                    atomic_json(project/"project.json",{**meta,"pace":pace})
                    start_job(project,"trial")
                elif path=="/api/build":
                    assert_idle()
                    if STATE.get("status")!="trial_ready":raise ValueError("请先完成试听，再制作完整语音包")
                    start_job(project_path(STATE["projectId"]),"full")
                elif path=="/api/cancel":request_cancel()
                elif path=="/api/resume":
                    assert_idle()
                    if not STATE.get("canResume"):raise ValueError("暂无可继续的任务")
                    start_job(project_path(STATE["projectId"]),STATE.get("kind","full"))
                elif path=="/api/catalog-edit":catalog_edit(request)
                elif path=="/api/revise":
                    assert_idle()
                    project=project_path(request.get("projectId"))
                    previous=stored_project(project)
                    if previous.get("archived") or previous["status"]!="completed":
                        raise ValueError("请先打开一个已完成的制作项目")
                    meta=json.loads((project/"project.json").read_text(encoding="utf-8"))
                    pack_id=meta["packId"]
                    if not re.fullmatch(r"[a-z0-9][a-z0-9._-]{0,79}",pack_id):raise ValueError("作品标识无效")
                    shelf_publish(project/(pack_id+".tfvoice"),project.name)
                    refresh_recipe(project,meta["locale"])
                    start_job(project,"trial")
                elif path=="/api/open":
                    assert_idle();restored=stored_project(project_path(request.get("projectId")));STATE.clear();STATE.update(restored)
                else:raise ValueError("未知操作")
            self.json({"ok":True})
        except (ValueError,OSError,KeyError,subprocess.SubprocessError) as e:self.json({"error":str(e)[:300]},400)
    def import_reference(self,data):
        suffix=Path(unquote(self.headers.get("X-Filename","reference.wav"))).suffix.lower()
        if suffix not in (".wav",".mp3",".m4a",".flac",".ogg"):raise ValueError("请选择 WAV、MP3、M4A、FLAC 或 OGG 音频")
        # With no selection retain the original 1–30 s validation. Only trim
        # when a user has explicitly chosen an excerpt in the studio.
        start=self.headers.get("X-Clip-Start")
        length=self.headers.get("X-Clip-Length")
        if start is not None or length is not None:
            try:
                start=float(start);length=float(length)
            except (TypeError,ValueError):
                raise ValueError("请填写有效的片段起点和时长") from None
            if not math.isfinite(start) or not math.isfinite(length) or start<0 or not 1<=length<=30:
                raise ValueError("请选择 1–30 秒的片段，并检查起点")
        converter=ffmpeg()
        if converter is None:raise ValueError("未找到 FFmpeg")
        token=uuid.uuid4().hex;folder=WORK/"incoming";folder.mkdir(parents=True,exist_ok=True)
        original=folder/(token+suffix);target=folder/(token+".reference.wav")
        try:
            original.write_bytes(data)
            seek=["-ss",str(start)] if start is not None else []
            probe=subprocess.run([str(converter),"-v","error","-nostdin","-y",*seek,"-i",str(original),"-t",str(length or 31),"-ac","1","-ar","24000","-c:a","pcm_s16le",str(target)],capture_output=True,timeout=45,creationflags=getattr(subprocess,"CREATE_NO_WINDOW",0))
            if probe.returncode:raise ValueError("音频无法读取，请换一个文件")
            import wave
            with wave.open(str(target),"rb") as w:seconds=w.getnframes()/w.getframerate()
            if not 1<=seconds<=30:raise ValueError("参考音频应为 1–30 秒，请先选取清晰的单人片段")
            self.json({"reference":token,"seconds":seconds})
        except BaseException:target.unlink(missing_ok=True);raise
        finally:original.unlink(missing_ok=True)

def acquire_instance_lock():
    global SESSION_LOCK
    SESSION_LOCK=(WORK/".studio.lock").open("a+b");SESSION_LOCK.seek(0);SESSION_LOCK.write(b"0");SESSION_LOCK.flush();SESSION_LOCK.seek(0)
    if os.name=="nt":
        import msvcrt
        msvcrt.locking(SESSION_LOCK.fileno(),msvcrt.LK_NBLCK,1)
    else:
        import fcntl
        fcntl.flock(SESSION_LOCK,fcntl.LOCK_EX|fcntl.LOCK_NB)

def main():
    global WORK
    parser=argparse.ArgumentParser();parser.add_argument("--port",type=int,default=18769)
    parser.add_argument("--no-browser",action="store_true");parser.add_argument("--work-dir",type=Path,default=WORK);args=parser.parse_args()
    WORK=args.work_dir.resolve();WORK.mkdir(parents=True,exist_ok=True);url=f"http://127.0.0.1:{args.port}"
    try:acquire_instance_lock()
    except OSError:
        print("语音工作室已在运行，请返回已有窗口。",flush=True)
        if not args.no_browser:webbrowser.open(url)
        return 0
    restore();server=ThreadingHTTPServer(("127.0.0.1",args.port),Handler)
    print("踏风语音工作室："+url,flush=True)
    if not args.no_browser:webbrowser.open(url)
    try:server.serve_forever()
    except KeyboardInterrupt:pass
    finally:
        with LOCK:request_cancel();child=CURRENT
        if child:child.close()
        server.server_close()
        if WORKER:WORKER.join(timeout=12)
        SESSION_LOCK.close()
    return 0

if __name__=="__main__":raise SystemExit(main())
