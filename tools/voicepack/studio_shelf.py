"""Immutable finished packages and their local library metadata."""
import hashlib
import io
import json
from pathlib import Path
import re
import shutil
import stat
import tempfile
import threading
import time
import wave
import zipfile
from decimal import Decimal
from pack_core import NAV_DIRECTIONS, compose_plan, number_ids, plan_metrics, validate_value

MAX_BYTES = 256 * 1024 * 1024
LOCK = threading.RLock()


def read_meta(folder):
    return json.loads((folder / "library.json").read_text(encoding="utf-8"))


def entries(root):
    if not root.is_dir():
        return []
    rows = []
    for folder in root.iterdir():
        if re.fullmatch("[a-f0-9]{64}", folder.name):
            try:
                record=read_meta(folder)
                if (record["key"]==folder.name and isinstance(record["name"],str)
                    and isinstance(record["revision"],int) and isinstance(record["added"],(float,int))
                    and isinstance(record["packId"],str) and (folder/"package.tfvoice").is_file()):
                    rows.append(record)
            except (ValueError,OSError,KeyError,TypeError):
                continue
    return sorted(rows, key=lambda row: row["added"], reverse=True)


def locate(root, key):
    if not isinstance(key, str) or not re.fullmatch("[a-f0-9]{64}", key):
        raise ValueError("找不到这个语音包")
    path = root / key
    if not path.is_dir():
        raise ValueError("找不到这个语音包")
    return path


def add(root, source, project=None):
    root.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix=".check-", dir=root) as tmp:
        folder = Path(tmp) / "ready"
        folder.mkdir()
        package = folder / "package.tfvoice"
        shutil.copyfile(source, package)
        if not 0 < package.stat().st_size <= MAX_BYTES:
            raise ValueError("请选择 256 MB 以内的语音包")
        try:
            with zipfile.ZipFile(package) as archive:
                members = archive.infolist()
                names = {entry.filename for entry in members}
                if not 2 <= len(members) <= 6001 or len({s.lower() for s in names}) != len(members):
                    raise ValueError("语音包目录不完整")
                if sum(e.file_size for e in members) > MAX_BYTES or any(
                    stat.S_ISLNK(e.external_attr >> 16) or e.flag_bits & 1 or e.compress_type not in
                    (zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED) for e in members
                ):
                    raise ValueError("语音包大小或格式不受支持")
                if archive.getinfo("manifest.json").file_size > 2 * 1024 * 1024:
                    raise ValueError("语音包索引过大")
                raw = archive.read("manifest.json")
                manifest = json.loads(raw)
                # A new export timestamp or JSON formatting does not change the release.
                identity={k:v for k,v in manifest.items() if k!="createdAt"}
                key = hashlib.sha256(json.dumps(identity,sort_keys=True,separators=(",",":"),ensure_ascii=False).encode()).hexdigest()
                pack_id, name, locale = (manifest[k] for k in ("id", "name", "locale"))
                if (manifest["format"] != "tafeng.voicepack" or manifest["version"] != 1
                    or not re.fullmatch(r"[a-z0-9][a-z0-9._-]{0,79}", pack_id)
                    or not isinstance(name, str) or not name.strip() or len(name.encode("utf-16-le")) > 80
                    or any(ord(c) < 32 for c in name) or not re.fullmatch(r"[A-Za-z]{2,8}(?:-[A-Za-z0-9]{1,8})*", locale)
                    or (manifest["sampleRate"], manifest["channels"], manifest["encoding"]) != (24000, 1, "pcm_s16le")):
                    raise ValueError("语音包版本或声音信息不受支持")
                chinese = locale.split("-")[0].lower() == "zh"
                scheme = manifest.get("numberScheme","zh-hierarchical-v1" if chinese else "")
                preview_kind = manifest["previewKind"]
                if (scheme not in ("zh-hierarchical-v1","whole-number-v1") or not chinese and scheme!="whole-number-v1"
                    or preview_kind not in ("composed","recorded") or chinese and preview_kind!="composed"):
                    raise ValueError("这个语音包的数词或试听格式不受支持")
                clips = manifest["clips"]
                rhythm=manifest.get("rhythm")
                if rhythm is not None and any(type(rhythm[k]) is not int or not 0 <= rhythm[k] <= limit
                        for k,limit in (("labelPauseMs",300),("clausePauseMs",1200))):
                    raise ValueError("停顿设置超出支持范围")
                coverage = manifest["coverage"]
                if (type(coverage.get("numberMax")) is not int or not 0 <= coverage["numberMax"] <= 9999
                    or coverage.get("decimalPlaces") not in (0,1) or not isinstance(coverage.get("metrics"),list)
                    or not set(coverage["metrics"]) <= {"distance","speed","power","heart_rate","cadence","duration"}
                    or not isinstance(coverage.get("events"),list)):
                    raise ValueError("语音包的播报范围无效")
                if (len(clips) != len(names)-1 or len({c["id"] for c in clips}) != len(clips)
                    or {c["path"] for c in clips} != names-{"manifest.json"} or manifest["previewClipId"] != "preview.summary"):
                    raise ValueError("声音片段与索引不一致")
                for clip in clips:
                    path = clip["path"]
                    if (not re.fullmatch(r"audio/[A-Za-z0-9][A-Za-z0-9_.-]{0,95}\.wav", path) or ".." in path
                        or not re.fullmatch(r"[a-z][a-z0-9_.]{0,79}", clip["id"])
                        or archive.getinfo(path).file_size > 24000 * 2 * 30 + 65536):
                        raise ValueError("声音片段名称或大小无效")
                    audio = archive.read(path)
                    if hashlib.sha256(audio).hexdigest() != clip["sha256"]:
                        raise ValueError("声音片段校验失败，请重新选择原文件")
                    with wave.open(io.BytesIO(audio)) as wav:
                        if (wav.getnchannels(), wav.getsampwidth(), wav.getframerate(), wav.getnframes()) != (1, 2, 24000, clip["frames"]) or not 1 <= wav.getnframes() <= 720000:
                            raise ValueError("声音片段格式有误")
                        if len(wav.readframes(wav.getnframes())) != 2*wav.getnframes():
                            raise ValueError("声音片段不完整，请重新导出")
                    if clip["id"] == manifest["previewClipId"]:
                        (folder / "preview.wav").write_bytes(audio)
                if not (folder / "preview.wav").is_file():
                    raise ValueError("语音包缺少试听片段")
        except (KeyError, TypeError, AttributeError, zipfile.BadZipFile, wave.Error, EOFError, RuntimeError) as err:
            raise ValueError("无法读取语音包，请选择完整的 .tfvoice 文件") from err
        with LOCK:
            dest = root / key
            if dest.is_dir():
                return read_meta(dest), False
            revision = 1 + max((row["revision"] for row in entries(root) if row["packId"] == pack_id), default=0)
            meta = dict(key=key, name=name, locale=locale, packId=pack_id, project=project,
                        revision=revision, added=time.time(), bytes=package.stat().st_size, archived=False,
                        previewKind=manifest.get("previewKind","composed"))
            (folder / "library.json").write_text(json.dumps(meta, ensure_ascii=False), encoding="utf-8")
            folder.rename(dest)
            return meta, True


def prompts(root, key):
    with zipfile.ZipFile(locate(root,key)/"package.tfvoice") as archive:
        manifest=json.loads(archive.read("manifest.json"))
    # Read the selected file: older versions and authored takes can differ from today's template.
    return {"coverage":manifest["coverage"], "texts":{clip["id"]:clip.get("text","") for clip in manifest["clips"]
            if clip["id"].startswith(("event.","phrase."))}}


def sample(root, key, metric, value, event=None):
    folder = locate(root,key)
    with zipfile.ZipFile(folder/"package.tfvoice") as archive, tempfile.TemporaryDirectory(dir=root) as tmp:
        manifest=json.loads(archive.read("manifest.json"))
        coverage=manifest["coverage"]
        clips={clip["id"]:clip["path"] for clip in manifest["clips"]}
        scheme=manifest.get("numberScheme","zh-hierarchical-v1")
        if event is not None:
            if not isinstance(event, str) or event not in coverage.get("events", []):
                raise ValueError("这个语音包没有这条提醒，骑行中会使用系统声音")
            clip_id="event." + event
            if clip_id not in clips:
                raise ValueError("这个语音包缺少提醒片段")
            if not event.startswith("nav.") or event[4:] not in NAV_DIRECTIONS:
                return archive.read(clips[clip_id])
            plan=[]
            if value:
                if not re.fullmatch(r"[1-9][0-9]{0,3}",value) or int(value)>coverage["numberMax"]:
                    raise ValueError("请输入语音包支持的整米数，或留空试听临近转弯")
                sentence=f"phrase.{event}.{value}"
                if sentence in clips:
                    return archive.read(clips[sentence])
                lead=f"phrase.nav.ahead.{value}"
                ids=([lead] if lead in clips else
                     ["event.nav.ahead", *number_ids(value,set(clips),scheme), "event.nav.meters"])
                plan=[(part,0) for part in ids]
                plan[-1]=(ids[-1],140)
            plan.append((clip_id,0))
        else:
            if not isinstance(value,str) or len(value)>6:
                raise ValueError("请输入 0–9999 的数值，最多保留一位小数")
            if metric=="duration" and not re.fullmatch(r"(?:0|[1-9][0-9]{0,3})",value):
                raise ValueError("骑行时长请输入 0–9999 的整分钟数")
            validate_value(value)
            if (metric not in coverage["metrics"] or int(Decimal(value))>coverage["numberMax"]
                or ("." in value and not coverage["decimalPlaces"])):
                raise ValueError("这个包未覆盖这条读数，手机会使用备用声音")
            try:
                if metric=="duration":
                    # Match the app: prefer the recorded number and inflected time unit together.
                    whole=f"time.minute.{value}"
                    parts=[whole] if whole in clips else [*number_ids(value,set(clips),scheme),"unit.minute"]
                    pause=(manifest.get("rhythm") or {}).get("labelPauseMs",30)
                    plan=[("label.duration",pause),*((part,0) for part in parts)]
                else:
                    plan=plan_metrics([(metric,value)],set(clips),scheme,manifest.get("rhythm"))
            except ValueError as exc:raise ValueError("这个包未覆盖这条读数，手机会使用备用声音") from exc
        paths={}
        for index,clip in enumerate(dict.fromkeys(part for part,_ in plan)):
            if clip not in clips:raise ValueError("这个包缺少所需片段")
            dest=Path(tmp)/f"{index}.wav"
            dest.write_bytes(archive.read(clips[clip]))
            paths[clip]=dest
        output=Path(tmp)/"sample.wav"
        compose_plan(paths,plan,output)
        return output.read_bytes()
