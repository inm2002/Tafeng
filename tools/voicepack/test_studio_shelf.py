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

    def package(self, name="路上", bad_hash=False, created="2026-11-16", event=None):
        path = self.root / "input.tfvoice"
        clip = dict(id="preview.summary", path="audio/preview.wav", frames=240,
                    sha256="0"*64 if bad_hash else hashlib.sha256(self.wav).hexdigest())
        manifest = dict(format="tafeng.voicepack", version=1, id="stable-id", name=name, locale="zh-CN", sampleRate=24000,
                        channels=1, encoding="pcm_s16le", previewKind="composed", previewClipId=clip["id"], clips=[clip],
                        createdAt=created,coverage=dict(numberMax=99, decimalPlaces=1, metrics=["speed"], events=[]))
        if event:
            manifest["coverage"]["events"].append(event)
            manifest["clips"].append({**clip,"id":"event."+event,"path":"audio/alert.wav"})
        with zipfile.ZipFile(path, "w") as archive:
            if event:
                archive.writestr("audio/alert.wav", self.wav)
            archive.writestr("manifest.json", json.dumps(manifest))
            archive.writestr(clip["path"], self.wav)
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
        new, _ = shelf.add(root, self.package(event="cadence.low"))
        self.assertEqual(self.wav, shelf.sample(root, new["key"], None, None, "cadence.low"))
