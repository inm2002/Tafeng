import hashlib
import io
import json
from pathlib import Path
import tempfile
import unittest
import wave
import zipfile

import studio_shelf as shelf


class PackageShelfTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        sample = io.BytesIO()
        with wave.open(sample, "wb") as out:
            out.setparams((1, 2, 24000, 0, "NONE", "NONE"))
            out.writeframes(bytes(480))
        self.wav = sample.getvalue()

    def package(self, name="路上", bad_hash=False, created="2026-11-16", events=(), duration_clips=(), locale="zh-CN"):
        path = self.root / "input.tfvoice"
        clip = dict(id="preview.summary", path="audio/preview.wav", frames=240,
                    sha256="0"*64 if bad_hash else hashlib.sha256(self.wav).hexdigest())
        manifest = dict(format="tafeng.voicepack", version=1, id="stable-id", name=name, locale="zh-CN", sampleRate=24000,
                        channels=1, encoding="pcm_s16le", previewKind="composed", previewClipId=clip["id"], clips=[clip],
                        createdAt=created,coverage=dict(numberMax=99, decimalPlaces=1, metrics=["speed"], events=[]))
        manifest["locale"]=locale
        if locale!="zh-CN":
            manifest["numberScheme"]="whole-number-v1"
        manifest["coverage"]["events"].extend(events)
        if duration_clips:
            manifest["coverage"]["metrics"].append("duration")
        for key in [*("event."+event for event in events),*duration_clips]:
            manifest["clips"].append({**clip,"id":key,"path":"audio/"+key+".wav"})
        with zipfile.ZipFile(path, "w") as archive:
            archive.writestr("manifest.json", json.dumps(manifest))
            for entry in manifest["clips"]:
                archive.writestr(entry["path"], self.wav)
        return path

    def test_revisions_retain_preview_deduplicate_and_reject_bad_import(self):
        root = self.root / "packages"
        one, added = shelf.add(root, self.package())
        self.assertTrue(added)
        self.assertEqual((one, False), shelf.add(root, self.package()))
        self.assertEqual((one, False), shelf.add(root, self.package(created="2026-11-18")))
        two, added = shelf.add(root, self.package("新名字"))
        self.assertTrue(added)
        self.assertEqual(two["revision"], 2)
        self.assertNotEqual(two["key"], one["key"])
        self.assertEqual(self.wav,(shelf.locate(root,one["key"])/"preview.wav").read_bytes())
        with self.assertRaises(ValueError):
            shelf.add(root,self.package(bad_hash=True))
        self.assertEqual(2, len(shelf.entries(root)))
        with self.assertRaises(ValueError):
            shelf.locate(root,"..")

    def test_preview_alert_in_new_and_older_package(self):
        root = self.root / "packages"
        old, _ = shelf.add(root, self.package())
        with self.assertRaisesRegex(ValueError, "没有这条提醒"):
            shelf.sample(root, old["key"], None, None, "cadence.low")
        new, _ = shelf.add(root, self.package(events=["cadence.low"]))
        self.assertEqual(self.wav, shelf.sample(root, new["key"], None, None, "cadence.low"))

    def test_ride_state_and_disconnects_use_the_recorded_event(self):
        root=self.root/"packages"
        events=("ride.started","ride.paused","ride.resumed","ride.finished","lap","power.disconnected","heart_rate.disconnected")
        pack,_=shelf.add(root,self.package(events=events))
        for event in events:
            with self.subTest(event=event):
                self.assertEqual(self.wav,shelf.sample(root,pack["key"],None,None,event))

    def test_roundabout_exit_and_fork_use_the_same_distance_previews_as_turns(self):
        root=self.root/"packages"
        pack,_=shelf.add(root,self.package(events=["nav.roundabout_3","nav.fork_left"],duration_clips=["phrase.nav.ahead.50"]))
        for event in ("nav.roundabout_3","nav.fork_left"):
            self.assertEqual(self.wav,shelf.sample(root,pack["key"],None,"",event))
            sample=shelf.sample(root,pack["key"],None,"50",event)
            with wave.open(io.BytesIO(sample)) as wav:
                self.assertGreater(wav.getnframes(),480)
        with self.assertRaisesRegex(ValueError,"没有"):
            shelf.sample(root,pack["key"],None,"50","nav.roundabout_4")

    def test_navigation_preview_prefers_the_recorded_sentence(self):
        root=self.root/"packages"
        pack,_=shelf.add(root,self.package(events=["nav.sharp_left"],duration_clips=["phrase.nav.sharp_left.50"]))
        self.assertEqual(self.wav,shelf.sample(root,pack["key"],None,"50","nav.sharp_left"))
        prompts=shelf.prompts(root,pack["key"])
        self.assertEqual(["nav.sharp_left"],prompts["coverage"]["events"])
        self.assertIn("phrase.nav.sharp_left.50",prompts["texts"])
        self.assertNotIn("event.nav.right",prompts["texts"])

    def test_minutes_use_the_same_number_or_inflected_clip_as_the_app(self):
        root=self.root/"packages"
        for language, clips in (("zh-CN",["label.duration","n.10","unit.minute"]),("ja-JP",["label.duration","time.minute.10"])):
            with self.subTest(language=language):
                pack,_=shelf.add(root,self.package(duration_clips=clips,locale=language))
                audio=shelf.sample(root,pack["key"],"duration","10")
                with wave.open(io.BytesIO(audio)) as wav:
                    self.assertEqual((24000,1),(wav.getframerate(),wav.getnchannels()))
                    self.assertGreater(wav.getnframes(),240)
                for invalid in ("1.2","-1","","10000"):
                    with self.assertRaisesRegex(ValueError,"整分钟"):
                        shelf.sample(root,pack["key"],"duration",invalid)
                with self.assertRaisesRegex(ValueError,"未覆盖"):
                    shelf.sample(root,pack["key"],"duration","100")
        old,_=shelf.add(root,self.package())
        with self.assertRaisesRegex(ValueError,"未覆盖"):
            shelf.sample(root,old["key"],"duration","10")
