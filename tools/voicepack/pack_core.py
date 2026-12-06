"""Portable voice-library planning, PCM mastering and deterministic packaging."""
from __future__ import annotations
import array
import hashlib
import json
import math
import re
import subprocess
import sys
import wave
import zipfile
from datetime import datetime, timezone
from decimal import Decimal
from pathlib import Path

legacy_vendor = Path(__file__).resolve().parent/"vendor"
if legacy_vendor.is_dir():
    sys.path.append(str(legacy_vendor))

RATE = 24000
def utf16_length(text: str) -> int:
    """Match Android String.length and HTML maxlength, including non-BMP characters."""
    return len(text.encode("utf-16-le")) // 2

PREVIEW = "已骑行12.5公里。平均时速28公里。功率218瓦。心率每分钟146次。"
DIGITS = "零一二三四五六七八九"
LABELS = {"distance":"已骑行", "speed":"平均时速", "power":"功率", "heart_rate":"心率每分钟", "cadence":"踏频每分钟", "duration":"骑行时间"}
UNITS = {"km":"公里", "kmh":"公里", "watt":"瓦", "bpm":"次", "rpm":"转", "hour":"小时", "minute":"分钟", "second":"秒"}
EVENTS = {"ride.started":"开始骑行", "ride.paused":"骑行已暂停", "ride.resumed":"继续骑行", "ride.finished":"骑行已结束", "lap":"已计圈", "power.disconnected":"功率计已断开", "heart_rate.disconnected":"心率设备已断开",
          "cadence.low":"踏频偏低", "cadence.high":"踏频偏高", "power.battery_low":"功率计电量低", "heart_rate.battery_low":"心率设备电量低"}
METRIC_UNIT = {"distance":"km", "speed":"kmh", "power":"watt", "heart_rate":"bpm", "cadence":"rpm"}
LANGUAGES = {"zh-CN":"中文", "en-US":"English", "ja-JP":"日本語", "es-ES":"Español", "ar-SA":"العربية"}
# Foreign-language packs use complete numbers, never Chinese number-composition rules.
TRANSLATIONS = {
 "en-US": (["Distance", "Average speed", "Power", "Heart rate", "Cadence", "Ride time"], ["kilometers", "kilometers per hour", "watts", "beats per minute", "revolutions per minute", "hours", "minutes", "seconds"], ["Ride started", "Ride paused", "Ride resumed", "Ride finished", "Lap recorded", "Power meter disconnected", "Heart rate sensor disconnected", "Cadence below target", "Cadence above target", "Power meter battery low", "Heart rate sensor battery low"]),
 "ja-JP": (["走行距離", "平均時速", "パワー", "心拍数、毎分", "ケイデンス、毎分", "走行時間"], ["キロ", "キロ", "ワット", "拍", "回転", "時間", "分", "秒"], ["ライド開始", "一時停止", "ライド再開", "ライド終了", "ラップを記録", "パワーメーターの接続が切れました", "心拍センサーの接続が切れました", "ケイデンスを上げて", "ケイデンスを下げて", "パワーメーター、電池残量わずか", "心拍センサー、電池残量わずか"]),
 "es-ES": (["Distancia", "Velocidad media", "Potencia", "Frecuencia cardíaca", "Cadencia", "Tiempo de recorrido"], ["kilómetros", "kilómetros por hora", "vatios", "latidos por minuto", "revoluciones por minuto", "horas", "minutos", "segundos"], ["Recorrido iniciado", "Recorrido en pausa", "Recorrido reanudado", "Recorrido terminado", "Vuelta registrada", "Medidor de potencia desconectado", "Sensor de frecuencia cardíaca desconectado", "Cadencia por debajo del objetivo", "Cadencia por encima del objetivo", "Batería baja del potenciómetro", "Batería baja del sensor de frecuencia cardíaca"]),
 "ar-SA": (["المسافة", "متوسط السرعة", "القدرة", "معدل ضربات القلب", "معدل دوران الدواسات", "مدة الرحلة"], ["كيلومتر", "كيلومتر في الساعة", "واط", "نبضة في الدقيقة", "دورة في الدقيقة", "ساعة", "دقيقة", "ثانية"], ["بدأت الرحلة", "تم إيقاف الرحلة مؤقتا", "تم استئناف الرحلة", "انتهت الرحلة", "تم تسجيل اللفة", "تم فصل مقياس القدرة", "تم فصل مستشعر ضربات القلب", "معدل دوران الدواسات أقل من الهدف", "معدل دوران الدواسات أعلى من الهدف", "بطارية مقياس القدرة منخفضة", "بطارية مستشعر ضربات القلب منخفضة"])
}

NAV_KEYS = ("ahead", "meters", "left", "right", "bend_left", "bend_right", "offroute", "further", "rejoin", "arrived")
LEGACY_NAV_WORDS = {
    "zh-CN": ("前方", "米", "左转", "右转", "路线向左弯", "路线向右弯", "已偏离路书，请查看路线。", "仍在偏离路书，请查看地图。", "已回到路线上。", "已到达路书终点。"),
    "ja-JP": ("この先", "メートル", "左折です", "右折です", "左カーブです", "右カーブです", "コースを外れました。ルートを確認してください。", "コースからさらに離れています。地図を確認してください。", "コースに戻りました。", "目的地に到着しました。"),
    "en-US": ("Ahead", "meters", "turn left", "turn right", "bear left", "bear right", "Off course. Check the route.", "Still moving away from the route. Check the map.", "Back on course.", "You have reached the end of the route."),
    "es-ES": ("Más adelante", "metros", "gira a la izquierda", "gira a la derecha", "curva a la izquierda", "curva a la derecha", "Te has desviado. Revisa la ruta.", "Sigues alejándote de la ruta. Consulta el mapa.", "Has vuelto a la ruta.", "Has llegado al final de la ruta."),
    "ar-SA": ("أمامك", "متر", "انعطف يسارا", "انعطف يمينا", "منعطف إلى اليسار", "منعطف إلى اليمين", "خرجت عن المسار. تحقق من الطريق.", "ما زلت تبتعد عن المسار. تحقق من الخريطة.", "عدت إلى المسار.", "وصلت إلى نهاية المسار.")
}

NAV_WORDS = {
    **LEGACY_NAV_WORDS,
    "zh-CN": ("前方", "米", "左转", "右转", "沿路向左转弯", "沿路向右转弯",
              "已偏离路线。", "请返回原路线。", "已回到原路线。", "已到达终点。"),
    "ja-JP": ("この先", "メートル", "左へ", "右へ", "左カーブ", "右カーブ",
              "ルートを外れました。", "元のルートへ。", "ルートに戻りました。", "目的地に到着。"),
    "en-US": ("In", "meters", "Turn left", "Turn right", "Follow the bend to the left", "Follow the bend to the right",
              "Off course.", "Return to the route.", "Back on course.", "You’ve reached the end of the route."),
}

JUNCTION_KEYS = ("straight", "sharp_left", "sharp_right", "uturn", "fork_left", "fork_right", "roundabout", "exit_roundabout")
JUNCTION_WORDS = {
    "zh-CN": ("直行", "向左急转", "向右急转", "掉头", "岔路口靠左", "岔路口靠右", "进入环岛", "驶出环岛", "进入环岛，从第{}个出口驶出"),
    "en-US": ("Continue straight", "Make a sharp left", "Make a sharp right", "Make a U-turn", "Keep left at the fork", "Keep right at the fork", "Enter the roundabout",
              "Exit the roundabout", "At the roundabout, take the {} exit"),
    "ja-JP": ("直進", "大きく左へ", "大きく右へ", "Uターン", "分岐は左へ", "分岐は右へ", "ラウンドアバウトへ",
              "ラウンドアバウトを出ます", "ラウンドアバウト、{}の出口へ"),
    "es-ES": ("Sigue recto", "Gira en ángulo cerrado a la izquierda", "Gira en ángulo cerrado a la derecha", "Da la vuelta", "Mantente a la izquierda en la bifurcación", "Mantente a la derecha en la bifurcación",
              "Entra en la rotonda", "Sal de la rotonda", "En la rotonda, toma la salida número {}"),
    "ar-SA": ("تابع مباشرة", "انعطف يسارا بحدة", "انعطف يمينا بحدة", "استدر للخلف", "الزم اليسار عند التفرع", "الزم اليمين عند التفرع", "ادخل الدوار",
              "اخرج من الدوار", "عند الدوار اسلك المخرج رقم {}"),
}
NAV_DIRECTIONS = {"left", "right", "bend_left", "bend_right", *JUNCTION_KEYS,
                  *(f"roundabout_{n}" for n in range(1, 31))}

def navigation_sentences(items, locale):
    texts = {item["id"]:item["text"] for item in items}
    separator = {"zh-CN":"，", "ja-JP":"、", "ar-SA":"، "}.get(locale,", ")
    end = "。" if locale in ("zh-CN","ja-JP") else "."
    sentences = []
    for meters in (50,100):
        for direction in ("left", "right", "bend_left", "bend_right", *JUNCTION_KEYS):
            lead = texts[f"phrase.nav.ahead.{meters}"].rstrip("。.，,、")
            action = texts["event.nav."+direction].rstrip("。.")
            if locale == "en-US" and action:
                action = action[0].lower() + action[1:]
            sentences.append({"id":f"phrase.nav.{direction}.{meters}", "text":lead+separator+action+end,
                              "group":"导航整句"})
    return sentences

def navigation_items(locale):
    items = [{"id": "event.nav." + key, "text": phrase, "group": "路书导航"}
             for key, phrase in zip(NAV_KEYS, NAV_WORDS[locale], strict=True)]
    words = JUNCTION_WORDS[locale]
    items.extend({"id": "event.nav." + key, "text": phrase, "group": "路书导航"}
                 for key, phrase in zip(JUNCTION_KEYS, words[:-1], strict=True))
    # Record the instruction as a sentence: the ordinal's word order and pronunciation vary by locale.
    for exit_number in range(1, 31):
        number = integer_text(exit_number) if locale == "zh-CN" else str(exit_number)
        if locale == "en-US":
            from num2words import num2words
            number = num2words(exit_number, lang="en", to="ordinal")
        elif locale == "ja-JP":
            common_exits = ("一つ目", "二つ目", "三つ目", "四つ目", "五つ目")
            number = (common_exits[exit_number-1] if exit_number <= len(common_exits)
                      else foreign_number_text(str(exit_number), locale) + "番目")
        items.append({"id": f"event.nav.roundabout_{exit_number}", "text": words[-1].format(number), "group": "环岛出口"})
    # Record the distance in one breath, with the preposition in its natural position.
    patterns = {"zh-CN": "前方{}米", "ja-JP": "{}メートル先", "en-US": "In {} meters",
                "es-ES": "En {} metros", "ar-SA": "بعد {} متر"}
    for meters in range(10, 211, 10):
        number = integer_text(meters) if locale == "zh-CN" else foreign_number_text(str(meters), locale)
        items.append({"id": f"phrase.nav.ahead.{meters}", "text": patterns[locale].format(number), "group": "导航距离预告"})
    segment_words = {
        "zh-CN": ("进入赛段，开始计时。","赛段完成。"),
        "ja-JP": ("セグメント開始。","セグメント終了。"),
        "en-US": ("Segment started.","Segment complete."),
        "es-ES": ("Inicio del segmento.","Segmento completado."),
        "ar-SA": ("بدأ توقيت المقطع.","اكتمل المقطع."),
    }
    for key,text in zip(("start","finish"),segment_words[locale],strict=True):
        items.append({"id":"event.segment."+key,"text":text,"group":"个人赛段"})
    joined, interrupted = {
        "zh-CN": ("已进入路线。", "赛段计时已中断。"),
        "ja-JP": ("ルート案内開始。", "セグメント計測中断。"),
        "en-US": ("You're on the route.", "Segment timing stopped."),
        "es-ES": ("Ya estás en la ruta.", "Cronometraje del segmento interrumpido."),
        "ar-SA": ("أنت الآن على المسار.", "توقف توقيت المقطع."),
    }[locale]
    items.append({"id":"event.nav.joined", "text":joined, "group":"路书导航"})
    items.append({"id":"event.segment.interrupted", "text":interrupted, "group":"个人赛段"})
    return items + navigation_sentences(items,locale)

COMMON_VALUES = {"distance": (5, 10, 12.5, 20, 50, 100), "speed": (20, 25, 28, 30),
                 "power": (100, 150, 200, 250), "heart_rate": (120, 130, 140, 150, 160),
                 "cadence": (70, 80, 90, 100)}

def speech_rhythm(locale, pace):
    if pace not in ("auto","normal","relaxed"):
        raise ValueError("请选择可用的播报节奏")
    relaxed = pace=="relaxed" or (pace=="auto" and locale=="ja-JP")
    return {"durationFactor": 1.10 if relaxed else 1.0,
            "clausePauseMs": 270 if relaxed else 200,
            "labelPauseMs": 15 if locale=="ja-JP" else 30}

def synthesis_items(items, rhythm):
    # Leave short number recordings alone when only sentence pace has changed.
    return [{**item, "durationFactor": rhythm["durationFactor"]}
            if item["id"].startswith(("phrase.","event.","trial.sentence.")) else item for item in items]

def integer_text(n: int, leading: bool = True) -> str:
    if not 0 <= n <= 9999: raise ValueError("数值须在 0–9999 之间")
    if n < 10: return DIGITS[n]
    for unit, label in ((1000,"千"),(100,"百"),(10,"十")):
        if n >= unit:
            q, rem = divmod(n, unit)
            head = ("" if unit == 10 and q == 1 and leading else DIGITS[q]) + label
            return head + (("零" if rem and rem < unit // 10 else "") + integer_text(rem, False) if rem else "")
    raise AssertionError(n)

def foreign_number_text(value: str, locale: str) -> str:
    try:
        from num2words import num2words
    except ImportError as error:
        raise ValueError("外语数词需要 num2words。请按使用说明安装 requirements-studio.txt 中的依赖。") from error
    lang=locale.split("-")[0]
    if "." in value and lang=="ar":
        whole,decimal=value.split(".")
        return num2words(int(whole),lang="ar")+" فاصلة "+" ".join(num2words(int(d),lang="ar") for d in decimal)
    return num2words(value,lang=lang)

def library_items(extended: bool = False, locale: str = "zh-CN") -> list[dict]:
    if locale not in LANGUAGES: raise ValueError("不支持的制作语言")
    if locale != "zh-CN":
        labels,units,events=TRANSLATIONS[locale]
        items=[{"id":f"n.{n}","text":foreign_number_text(str(n),locale),"group":"完整数值"} for n in range(1000 if extended else 300)]
        items += [{"id":f"n.{n}_{d}","text":foreign_number_text(f"{n}.{d}",locale),"group":"完整小数"} for n in range(100) for d in range(1,10)]
        items += [{"id":f"label.{k}","text":v,"group":"指标"} for k,v in zip(LABELS,labels)]
        items += [{"id":f"unit.{k}","text":v,"group":"单位"} for k,v in zip(UNITS,units)]
        items += [{"id":f"event.{k}","text":v,"group":"提示"} for k,v in zip(EVENTS,events)]
        if locale=="ja-JP":
            items.append({"id":"value.power.218","text":"二百十八ワット","group":"数值连读"})
            for metric,values in COMMON_VALUES.items():
                for value in values:
                    suffix=str(value).replace(".","_")
                    label=labels[list(LABELS).index(metric)]
                    unit=units[list(UNITS).index(METRIC_UNIT[metric])]
                    spoken=foreign_number_text(str(value),locale)
                    items.append({"id":f"phrase.{metric}.{suffix}","text":f"{label}{spoken}{unit}。","group":"常用整句"})
            # The counter changes the reading of the preceding number (e.g. 一分 / いっぷん).
            for unit,word,count in (("minute","分",60),("hour","時間",25),("second","秒",60)):
                for n in range(count):
                    items.append({"id":f"time.{unit}.{n}","text":foreign_number_text(str(n),locale)+word,"group":"时长连读"})
        elif locale in ("en-US","es-ES"):
            # Produce inflected singular readings together, including Spanish un (not uno).
            singles=(["one kilometer","one kilometer per hour","one watt","one beat per minute","one revolution per minute"]
                     if locale=="en-US" else ["un kilómetro","un kilómetro por hora","un vatio","un latido por minuto","una revolución por minuto"])
            items += [{"id":f"value.{metric}.1","text":word,"group":"数值连读"} for metric,word in zip(METRIC_UNIT,singles)]
            times=["one hour","one minute","one second"] if locale=="en-US" else ["una hora","un minuto","un segundo"]
            items += [{"id":f"time.{unit}.1","text":word,"group":"时长连读"} for unit,word in zip(("hour","minute","second"),times)]
        elif locale=="ar-SA":
            # Use an idiomatic unit-bearing heading followed by a standalone number.
            headers=["المسافة بالكيلومترات","متوسط السرعة بالكيلومترات في الساعة","القدرة بالواط","معدل ضربات القلب بالنبضات في الدقيقة","معدل دوران الدواسات بالدورات في الدقيقة"]
            items += [{"id":f"lead.{metric}","text":word,"group":"带单位指标"} for metric,word in zip(METRIC_UNIT,headers)]
        return items + navigation_items(locale)
    items = [{"id":f"n.{n}","text":integer_text(n),"group":"数值"} for n in range(1000 if extended else 300)]
    items += [{"id":f"{p}.{n}","text":DIGITS[n]+suffix,"group":"数值补全"} for p,suffix in (("h","百"),("k","千")) for n in range(1,10)]
    items += [{"id":f"tail.{n}","text":integer_text(n,False),"group":"数值补全"} for n in range(10,20)]
    items += [{"id":f"decimal.{n}","text":"点"+DIGITS[n],"group":"小数"} for n in range(10)]
    items += [{"id":f"label.{k}","text":v,"group":"指标"} for k,v in LABELS.items()]
    items += [{"id":f"unit.{k}","text":v,"group":"单位"} for k,v in UNITS.items()]
    items += [{"id":f"event.{k}","text":v,"group":"提示"} for k,v in EVENTS.items()]
    # One take per common reading. Older apps still play these values with the base number library.
    for metric, values in COMMON_VALUES.items():
        for value in values:
            whole, _, decimal = str(value).partition(".")
            spoken = integer_text(int(whole)) + ("点" + DIGITS[int(decimal)] if decimal else "")
            with_unit = spoken + UNITS[METRIC_UNIT[metric]]
            suffix = str(value).replace(".", "_")
            phrase = LABELS[metric] + with_unit
            items.append({"id": f"phrase.{metric}.{suffix}", "text": phrase, "group": "常用整句"})
    items.append({"id":"value.heart_rate.146","text":"一百四十六次","group":"数值连读"})
    return items + navigation_items(locale)

def validate_value(value: str) -> None:
    if not re.fullmatch(r"(?:0|[1-9][0-9]{0,3})(?:\.[0-9])?", value): raise ValueError("只支持 0–9999 和一位小数")
    if Decimal(value)>9999:raise ValueError("数值超出 9999")

def number_ids(value: str, available: set[str], scheme: str = "zh-hierarchical-v1") -> list[str]:
    validate_value(value)
    if scheme == "whole-number-v1":
        key="n."+format(Decimal(value).normalize(),"f").replace(".","_")
        if key not in available: raise ValueError("该语言包未包含这个完整数值")
        return [key]
    if scheme != "zh-hierarchical-v1": raise ValueError("不支持的数值规则")
    whole, _, decimal = value.partition(".")
    n = int(whole)
    def integer(n, leading=True):
        direct = f"n.{n}"
        if direct in available and (leading or not 10 <= n <= 19): return [direct]
        if n < 10: return [direct]
        if n < 20: return [f"n.{n}" if leading else f"tail.{n}"]
        if n < 100: return [direct]
        unit,prefix = (1000,"k") if n >= 1000 else (100,"h")
        q,r = divmod(n, unit)
        return [f"{prefix}.{q}"] + ((["n.0"] if r < unit // 10 else []) + integer(r,False) if r else [])
    ids = integer(n) + ([f"decimal.{decimal}"] if decimal else [])
    missing = set(ids)-available
    if missing: raise ValueError("缺少片段："+", ".join(sorted(missing)))
    return ids

def plan_metrics(metrics: list[tuple[str,str]], available: set[str], scheme: str = "zh-hierarchical-v1",
                 rhythm=None) -> list[tuple[str|None,int]]:
    label_pause=(rhythm or {}).get("labelPauseMs",30)
    clause_pause=(rhythm or {}).get("clausePauseMs",200)
    result=[]
    for metric, value in metrics:
        if metric not in METRIC_UNIT: raise ValueError("不支持的指标")
        validate_value(value)
        prefix, unit = f"label.{metric}", f"unit.{METRIC_UNIT[metric]}"
        phrase = f"phrase.{metric}.{value.replace('.', '_')}"
        if phrase in available:
            result.append((phrase, clause_pause))
            continue
        lead=f"lead.{metric}"
        if lead in available:
            ids=number_ids(value,available,scheme)
            result.append((lead,label_pause))
            result.extend((clip,0) for clip in ids)
            result[-1]=(ids[-1],clause_pause)
            continue
        if prefix not in available: raise ValueError("缺少指标片段")
        result += [(prefix,label_pause)]
        full = f"value.{metric}.{value.replace('.', '_')}"
        if full in available: result += [(full,clause_pause)]
        else:
            if unit not in available: raise ValueError("缺少单位片段")
            ids = number_ids(value,available,scheme)
            result += [(s,0) for s in ids]
            result += [(unit,clause_pause)]
    if result: result[-1]=(result[-1][0],0)
    return result

def read_pcm(path:Path) -> array.array:
    with wave.open(str(path),"rb") as w:
        if (w.getframerate(),w.getnchannels(),w.getsampwidth(),w.getcomptype()) != (RATE,1,2,"NONE"): raise ValueError(f"音频格式不正确: {path.name}")
        raw=w.readframes(w.getnframes())
    a=array.array("h",raw)
    if sys.byteorder != "little": a.byteswap()
    if not a or len(a)>RATE*30: raise ValueError("音频长度不正确")
    return a

def write_pcm(path:Path, pcm:array.array):
    path.parent.mkdir(parents=True,exist_ok=True)
    data=array.array("h",pcm)
    if sys.byteorder!="little": data.byteswap()
    with wave.open(str(path),"wb") as w:
        w.setnchannels(1);w.setsampwidth(2);w.setframerate(RATE);w.writeframes(data.tobytes())

def master_audio(source:Path, target:Path, ffmpeg:Path) -> dict:
    target.parent.mkdir(parents=True,exist_ok=True)
    converted=target.with_suffix(".convert.wav")
    subprocess.run([str(ffmpeg),"-v","error","-nostdin","-y","-i",str(source),"-ac","1","-ar",str(RATE),"-c:a","pcm_s16le",str(converted)],check=True,capture_output=True,timeout=45,creationflags=getattr(subprocess,"CREATE_NO_WINDOW",0))
    pcm=read_pcm(converted);converted.unlink();original_frames=len(pcm)
    frame=240
    rms=[math.sqrt(sum(x*x for x in pcm[i:i+frame])/len(pcm[i:i+frame])) for i in range(0,len(pcm),frame)]
    threshold=max(6.0,max(rms)*0.012)
    active=[i for i,v in enumerate(rms) if v>threshold]
    if not active: raise ValueError(f"空白音频: {source.name}")
    start=max(0,active[0]*frame-1200);end=min(len(pcm),(active[-1]+1)*frame+1440)
    pcm=pcm[start:end]
    peak=max(abs(x) for x in pcm)
    mean=math.sqrt(sum(x*x for x in pcm)/len(pcm))
    gain=min(10**(-23/20)*32768/max(mean,1),10**(-2/20)*32768/max(peak,1),4.0)
    fade=min(72,len(pcm)//8)
    out=array.array("h",(round(x*gain*min(1,(i+1)/fade,(len(pcm)-i)/fade)) for i,x in enumerate(pcm)))
    write_pcm(target,out)
    return {"frames":len(out),"duration":len(out)/RATE,"gainDb":20*math.log10(gain),"trimStartMs":start/RATE*1000,"trimEndMs":(original_frames-end)/RATE*1000,"peak":max(abs(x) for x in out)/32768}

def compose(paths:dict[str,Path], metrics:list[tuple[str,str]], target:Path, scheme:str="zh-hierarchical-v1", rhythm=None) -> list[dict]:
    return compose_plan(paths, plan_metrics(metrics,set(paths),scheme,rhythm), target)

def compose_plan(paths, segments, target):
    from pack_dsp import Joiner, prepare
    mix = Joiner()
    cache = {}
    raw_frames = {}
    total = 0
    for clip, pause in segments:
        if clip not in cache:
            source = read_pcm(paths[clip])
            raw_frames[clip] = len(source)
            cache[clip] = prepare(source)
        frames = RATE * pause // 1000
        total += raw_frames[clip] + frames
        if total > RATE * 90: raise ValueError("播报过长")
        mix.append(cache[clip])
        mix.pause(frames)
    mix.finish_phrase()
    write_pcm(target, mix.pcm)
    return [{"id":a,"pauseMs":b} for a,b in segments]

def build_package(project:Path, name:str, pack_id:str, items:list[dict], generator:dict, ffmpeg:Path, locale:str="zh-CN", progress=lambda done,total:None, cancelled=lambda:None, *, source_date_epoch:int|None=None, revision:int=1) -> Path:
    if not re.fullmatch(r"[a-z0-9][a-z0-9_.-]{1,63}",pack_id): raise ValueError("语音包标识无效")
    if not name.strip() or utf16_length(name)>40 or any(ord(c)<32 for c in name): raise ValueError("名称为 1–40 字")
    reference_source=str(generator.get("referenceSource") or "").strip()
    if utf16_length(reference_source)>60 or any(ord(c)<32 for c in reference_source):raise ValueError("来源署名请控制在 60 字以内，不含换行")
    if len(items)>5999 or len({i["id"] for i in items})!=len(items):raise ValueError("片段数量超限或索引重复")
    mastered=project/"mastered";mastered.mkdir(exist_ok=True)
    clips=[];paths={};mastering=[]
    total_bytes=0
    for position,item in enumerate(items):
        cancelled()
        if not re.fullmatch(r"[a-zA-Z0-9_.-]{1,80}",item["id"]):raise ValueError("片段索引包含非法字符")
        key=item["id"];src=project/"generated"/(key+".wav");dst=mastered/(key+".wav")
        if not src.is_file(): raise ValueError(f"尚未生成：{key}")
        info=master_audio(src,dst,ffmpeg);mastering.append({"id":key,**info})
        total_bytes+=dst.stat().st_size
        if total_bytes>256*1024*1024:raise ValueError("展开后的语音包超过 256 MB，请减少素材")
        paths[key]=dst
        clips.append({"id":key,"path":"audio/"+dst.name,"text":item["text"],"frames":info["frames"],"sha256":hashlib.sha256(dst.read_bytes()).hexdigest()})
        progress(position+1,len(items))
    preview=mastered/"preview.summary.wav"
    scheme="zh-hierarchical-v1" if locale=="zh-CN" else "whole-number-v1"
    rhythm=generator.get("rhythm")
    preview_plan=compose(paths,[("distance","12.5"),("speed","28"),("power","218"),("heart_rate","146")],preview,scheme,rhythm)
    clips.append({"id":"preview.summary","path":"audio/preview.summary.wav","text":PREVIEW if locale=="zh-CN" else "12.5 km / 28 km/h / 218 W / 146 bpm","frames":len(read_pcm(preview)),"sha256":hashlib.sha256(preview.read_bytes()).hexdigest()})
    notices=[]
    if generator.get("engine")=="IndexTTS-2.5":
        license_file=Path(__file__).resolve().parent/"index-runtime/source/LICENSE"
        if not license_file.is_file(): raise ValueError("缺少 IndexTTS 附带的许可证，请恢复完整制作环境")
        notices.append({"title":"IndexTTS / bilibili Model Use License Agreement","url":"https://github.com/index-tts/index-tts","text":license_file.read_text(encoding="utf-8")})
    if reference_source:
        notices.append({"title":"参考声音来源","text":reference_source})
    created = datetime.now(timezone.utc) if source_date_epoch is None else datetime.fromtimestamp(source_date_epoch, timezone.utc)
    manifest={"format":"tafeng.voicepack","version":1,"id":pack_id,"name":name.strip(),"locale":locale,"numberScheme":scheme,"previewKind":"composed","description":f"{LANGUAGES.get(locale,locale)}骑行播报 · 完整提示与数值索引","author":"本地制作"+(" · "+reference_source if reference_source else ""),"createdAt":created.isoformat(),"generator":generator,"licenseNotices":notices,"sampleRate":RATE,"channels":1,"encoding":"pcm_s16le","coverage":{"numberMax":9999 if locale=="zh-CN" else max(int(c["id"][2:]) for c in clips if re.fullmatch(r"n\.\d+",c["id"])),"decimalPlaces":1,"metrics":list(METRIC_UNIT),"events":[key.removeprefix("event.") for key in paths if key.startswith("event.")]},"previewClipId":"preview.summary","clips":clips}
    if type(revision) is not int or revision<1: raise ValueError("修订号无效")
    manifest["revision"]=revision
    if {"label.duration","unit.hour","unit.minute","unit.second"} <= paths.keys():
        manifest["coverage"]["metrics"].append("duration")
    if rhythm:
        manifest["rhythm"]={key:rhythm[key] for key in ("labelPauseMs","clausePauseMs")}
    (project/"manifest.json").write_text(json.dumps(manifest,ensure_ascii=False,indent=2),encoding="utf-8")
    if (project/"manifest.json").stat().st_size>2*1024*1024:raise ValueError("索引清单超过 2 MB")
    if total_bytes+preview.stat().st_size+(project/"manifest.json").stat().st_size>256*1024*1024:raise ValueError("展开后的语音包超过 256 MB")
    (project/"mastering.json").write_text(json.dumps({"clips":mastering,"previewPlan":preview_plan},ensure_ascii=False,indent=2),encoding="utf-8")
    output=project/(pack_id+".tfvoice");temp=output.with_suffix(".partial")
    with zipfile.ZipFile(temp,"w",zipfile.ZIP_DEFLATED,compresslevel=6) as z:
        cancelled()
        def add(path, member):
            if source_date_epoch is None:
                z.write(path, member)
            else:
                info = zipfile.ZipInfo(member, created.timetuple()[:6])
                info.create_system = 3
                info.external_attr = 0o100644 << 16
                z.writestr(info, path.read_bytes(), compress_type=zipfile.ZIP_DEFLATED, compresslevel=6)
        add(project/"manifest.json","manifest.json")
        for c in clips:
            cancelled();add(mastered/Path(c["path"]).name,c["path"])
    with zipfile.ZipFile(temp) as z:
        if z.testzip(): raise ValueError("语音包校验失败")
    if temp.stat().st_size>256*1024*1024: raise ValueError("语音包超过 256 MB")
    temp.replace(output)
    return output
