import tempfile
import unittest
import array
import wave
from pathlib import Path
from pack_core import *

class PackCoreTests(unittest.TestCase):
    def test_package_name_and_credit_match_android_utf16_limits(self):
        self.assertEqual(40,utf16_length("🚲"*20))
        with tempfile.TemporaryDirectory() as td:
            with self.assertRaisesRegex(ValueError,"名称"):
                build_package(Path(td),"🚲"*21,"test-voice",[],{},Path("unused-ffmpeg"))
            with self.assertRaisesRegex(ValueError,"来源署名"):
                build_package(Path(td),"测试","test-voice",[],{"referenceSource":"🚲"*31},Path("unused-ffmpeg"))
    def test_alerts_are_present_in_every_language(self):
        for locale in LANGUAGES:
            items = {i["id"]: i["text"] for i in library_items(locale=locale)}
            for key in ("cadence.low","cadence.high","power.battery_low","heart_rate.battery_low"):
                self.assertTrue(items["event."+key])
                if locale != "zh-CN":
                    self.assertNotEqual(EVENTS[key], items["event."+key])

    def test_number_reading(self):
        for n,s in [(0,"零"),(10,"十"),(18,"十八"),(101,"一百零一"),(218,"二百一十八"),(1018,"一千零一十八"),(1100,"一千一百"),(9999,"九千九百九十九")]: self.assertEqual(integer_text(n),s)
    def test_all_numbers_lossless(self):
        items=library_items();words={x["id"]:x["text"] for x in items}
        for n in range(10000):self.assertEqual("".join(words[k] for k in number_ids(str(n),set(words))),integer_text(n))
    def test_decimal_and_missing(self):
        keys={x["id"] for x in library_items()}
        self.assertEqual(number_ids("12.5",keys),["n.12","decimal.5"])
        for bad in ["1.25","-1","10000","NaN","1e2"]:
            with self.assertRaises(ValueError):number_ids(bad,keys)
        with self.assertRaises(ValueError):number_ids("18",{"n.1","n.8"})
    def test_template_provides_exact_fused_units_not_rounded_readings(self):
        items = {i['id']: i['text'] for i in library_items()}
        self.assertEqual(items['phrase.heart_rate.140'], '心率每分钟一百四十次')
        self.assertEqual(plan_metrics([('heart_rate', '140')], set(items)), [('phrase.heart_rate.140', 0)])
        legacy = (set(items) - {'phrase.heart_rate.140'}) | {'value.heart_rate.140'}
        self.assertEqual(plan_metrics([('heart_rate', '140')], legacy), [('label.heart_rate', 30), ('value.heart_rate.140', 0)])
        self.assertEqual(plan_metrics([('heart_rate', '141')], set(items)), [('label.heart_rate', 30), ('n.141', 0), ('unit.bpm', 0)])

    def test_whole_unit_preferred(self):
        keys={x["id"] for x in library_items()}|{"value.power.218"}
        self.assertEqual(plan_metrics([("power","218")],keys),[("label.power",30),("value.power.218",0)])
    def test_foreign_language_never_uses_chinese_number_parts(self):
        for locale in ("en-US","ja-JP","es-ES","ar-SA"):
            items=library_items(locale=locale);keys={i["id"] for i in items}
            self.assertEqual(number_ids("12.5",keys,"whole-number-v1"),["n.12_5"])
            with self.assertRaises(ValueError):number_ids("301",keys,"whole-number-v1")
            self.assertFalse(any(i["text"]=="218" for i in items))
        self.assertEqual(foreign_number_text("12.5","en-US"),"twelve point five")
        self.assertEqual(foreign_number_text("218","ja-JP"),"二百十八")
        self.assertIn("فاصلة",foreign_number_text("12.5","ar-SA"))
    def test_japanese_profile_and_language_specific_reading(self):
        items={x["id"]:x["text"] for x in library_items(locale="ja-JP")}
        self.assertEqual(items["phrase.speed.28"],"平均時速二十八キロ。")
        self.assertEqual(items["time.minute.8"],"八分")
        rhythm=speech_rhythm("ja-JP","auto")
        self.assertGreater(rhythm["durationFactor"],1)
        self.assertEqual(plan_metrics([("speed","28"),("power","217")],set(items),"whole-number-v1",rhythm),
                         [("phrase.speed.28",270),("label.power",15),("n.217",0),("unit.watt",0)])
        arabic={x["id"] for x in library_items(locale="ar-SA")}
        self.assertEqual(plan_metrics([("power","218")],arabic,"whole-number-v1"),[("lead.power",30),("n.218",0)])
    def test_navigation_uses_local_word_order_and_covers_every_supported_direction(self):
        for locale in LANGUAGES:
            rows=library_items(locale=locale)
            words={r['id']:r['text'] for r in rows}
            self.assertEqual(len(rows),len(words))
            for direction in NAV_DIRECTIONS:
                self.assertIn('event.nav.'+direction,words)
            for event in ('nav.joined','segment.interrupted'):
                self.assertIn('event.'+event,words)
            for distance in (50,100):
                for direction in JUNCTION_KEYS:
                    self.assertIn(f'phrase.nav.{direction}.{distance}',words)
            if locale=='en-US':
                self.assertEqual(words['event.nav.roundabout_3'],'At the roundabout, take the third exit')
                self.assertEqual(words['phrase.nav.sharp_left.50'],'In fifty meters, make a sharp left.')
            if locale=='ja-JP':
                self.assertEqual(words['phrase.nav.right.50'],'五十メートル先、右へ。')
                self.assertEqual(words['event.nav.roundabout_2'],'ラウンドアバウト、二つ目の出口へ')
    def test_pcm_composition_exact(self):
        with tempfile.TemporaryDirectory() as td:
            root=Path(td);paths={}
            for key in ["label.power","n.218","unit.watt"]:
                p=root/(key+".wav");write_pcm(p,array.array("h",[100]*240));paths[key]=p
            out=root/"combined.wav";compose(paths,[("power","218")],out)
            self.assertEqual(len(read_pcm(out)),720+720-60)  # 30 ms between label and value, 60-frame unit overlap.

if __name__=="__main__":unittest.main()
