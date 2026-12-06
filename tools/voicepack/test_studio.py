"""Control-flow tests with tiny fixtures. No model, GPU or reference recording is loaded."""
import json
import http.client
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import threading
import unittest
from unittest.mock import patch
from unittest.mock import Mock
import studio

class StudioTests(unittest.TestCase):
    def setUp(self):
        self.temporary=tempfile.TemporaryDirectory()
        self.old_work=studio.WORK
        studio.WORK=Path(self.temporary.name)
        studio.STATE.clear();studio.STATE.update(status="idle")
        studio.WORKER=None;studio.CURRENT=None
    def tearDown(self):
        studio.WORK=self.old_work
        self.temporary.cleanup()
    def test_runtime_example_is_portable_and_checks_missing_files(self):
        root=Path(self.temporary.name)
        config=root/"runtime-config.json"
        config.write_bytes((studio.CONFIG.parent/"runtime-config.example.json").read_bytes())
        with patch.object(studio, "CONFIG", config):
            self.assertFalse(studio.runtime()["ready"])
            for name in (".venv/Scripts/python.exe", "run_batch.py", "source/LICENSE", "source/indextts/infer_v2_5.py"):
                path=root/name
                path.parent.mkdir(exist_ok=True, parents=True)
                path.touch()
            model=root/"models/IndexTTS-2.5"
            for name in ("config.yaml", "gpt.pth", "s2mel.pth", "codec.pth", "feat1.pt", "feat2.pt",
                         "wav2vec2bert_stats.pt", "multilingual_zh_ja_yue_char_del.tiktoken",
                         "hf_cache/w2v-bert-2.0/config.json", "hf_cache/w2v-bert-2.0/preprocessor_config.json",
                         "hf_cache/w2v-bert-2.0/model.safetensors", "hf_cache/campplus_cn_common.bin",
                         "hf_cache/bigvgan/config.json"):
                path=model/name
                path.parent.mkdir(exist_ok=True, parents=True)
                path.touch()
            self.assertIn("bigvgan_generator.pt", studio.runtime()["issue"])
            (model/"hf_cache/bigvgan/bigvgan_generator.pt").touch()
            prepared=studio.runtime()
            self.assertTrue(prepared["ready"])
            self.assertEqual(root/"run_batch.py", Path(prepared["command"][2]))
            # Previously saved configurations use absolute program and script filenames.
            config.write_text(json.dumps(prepared), encoding="utf-8")
            self.assertEqual(prepared, studio.runtime())
    def project(self,status="generating",kind="trial"):
        p=studio.WORK/("a"*32);p.mkdir()
        studio.atomic_json(p/"project.json",{"name":"测试声音","locale":"zh-CN","packId":"test-voice","referenceLanguage":"ja"})
        studio.atomic_json(p/"state.json",{"status":status,"kind":kind,"completed":3,"total":10,"canResume":False})
        studio.atomic_json(p/"trial-items.json",[{"id":"n.12","text":"十二"}])
        return p
    def test_refresh_navigation_preserves_authored_lines_and_upgrades_old_defaults(self):
        project=self.project()
        studio.atomic_json(project/"items.json",[
            {"id":"event.nav.bend_right","text":"路线向右弯"},
            {"id":"event.nav.bend_left","text":"前面是左弯哦"},
        ])
        studio.refresh_recipe(project,"zh-CN")
        items=json.loads((project/"items.json").read_text("utf-8"))
        lines={item["id"]:item["text"] for item in items}
        self.assertEqual(len(lines),len(items))
        self.assertEqual("沿路向右转弯",lines["event.nav.bend_right"])
        self.assertEqual("前面是左弯哦",lines["event.nav.bend_left"])
        self.assertEqual("前方一百米",lines["phrase.nav.ahead.100"])
        self.assertEqual("前方五十米，前面是左弯哦。",lines["phrase.nav.bend_left.50"])
        self.assertEqual("岔路口靠左",lines["event.nav.fork_left"])
        self.assertEqual("进入环岛，从第三个出口驶出",lines["event.nav.roundabout_3"])
        self.assertEqual("进入环岛，从第三十个出口驶出",lines["event.nav.roundabout_30"])

    def test_relaunch_recovers_interrupted_and_ready_trial(self):
        p=self.project()
        studio.restore()
        self.assertEqual("interrupted",studio.STATE["status"])
        self.assertTrue(studio.STATE["canResume"])
        self.assertEqual("trial",studio.STATE["kind"])
        self.assertEqual(3,studio.STATE["completed"])
        studio.atomic_json(p/"state.json",{"status":"trial_ready","kind":"trial","previews":[{"text":"样音"}],"fullCount":359})
        studio.restore()
        self.assertEqual("trial_ready",studio.STATE["status"])
        self.assertEqual("样音",studio.STATE["previews"][0]["text"])
    def test_start_reserves_job_before_thread_can_run(self):
        p=self.project("cancelled")
        studio.STATE.update(status="cancelled",canResume=True)
        gate=threading.Event()
        with patch.object(studio,"run_job",lambda *args:gate.wait(3)):
            try:
                with studio.LOCK:studio.start_job(p,"trial")
                self.assertEqual("starting",studio.STATE["status"])
                self.assertFalse(studio.STATE["canResume"])
                with self.assertRaises(ValueError):
                    with studio.LOCK:studio.start_job(p,"trial")
            finally:gate.set();studio.WORKER.join(5);studio.WORKER=None
    def test_trial_reuses_full_library_fragments_in_all_languages(self):
        for locale in studio.LANGUAGES:
            items=studio.library_items(False,locale)
            trial=studio.trial_items(items,locale)
            self.assertLessEqual(len(trial),20)
            self.assertTrue({'n.146','n.218','label.heart_rate','unit.bpm','label.power','unit.watt'} <= {i['id'] for i in trial})
            if locale=='zh-CN':
                self.assertTrue({'n.146','n.218','label.heart_rate','unit.bpm','label.power','unit.watt'} <= {i['id'] for i in trial})
                self.assertIn('phrase.distance.12_5',{i['id'] for i in trial})
            self.assertEqual(3,len([i for i in trial if i["id"].startswith("trial.")]))
            source={i["id"]:i for i in items}
            for i in trial:
                if not i["id"].startswith("trial."):self.assertEqual(source[i["id"]],i)
    def test_cancel_during_launch_keeps_stopping_and_owns_process_before_deadline(self):
        project=self.project("starting")
        studio.STATE.update(status="starting",projectId=project.name)
        entered=threading.Event();release=threading.Event();stop_attempted=threading.Event();stopped=threading.Event()
        child=Mock()
        def factory(command):entered.set();release.wait(3);return child
        def cancel():
            stop_attempted.set()
            with studio.LOCK:studio.request_cancel()
            stopped.set()
        with patch.object(studio,"OwnedProcess",side_effect=factory) as create,patch.object(studio.threading,"Timer") as timer:
            launch=threading.Thread(target=studio.launch_generator,args=(["test"],project/"cancel.request"))
            stop=threading.Thread(target=cancel)
            try:
                launch.start();self.assertTrue(entered.wait(3));stop.start();self.assertTrue(stop_attempted.wait(3))
                self.assertFalse(stopped.wait(.05))
            finally:release.set();launch.join(3);stop.join(3)
            self.assertEqual("stopping",studio.STATE["status"])
            self.assertIs(child,studio.CURRENT)
            timer.call_args.args[1]()
            child.close.assert_called_once()
            with self.assertRaises(InterruptedError):studio.launch_generator(["test"],project/"cancel.request")
            create.assert_called_once()
    def test_job_close_reclaims_generator(self):
        child=studio.OwnedProcess([sys.executable,"-u","-c","import time;print('ready',flush=True);time.sleep(30)"])
        try:
            self.assertEqual("ready",child.process.stdout.readline().strip())
            child.close()
            self.assertIsNotNone(child.process.wait(timeout=5))
        finally:child.close();child.process.stdout.close()
    @unittest.skipUnless(os.name=="nt","Windows job-object guarantee")
    def test_host_crash_closes_job(self):
        import ctypes
        from ctypes import wintypes as w
        code="import studio,sys,time;p=studio.OwnedProcess([sys.executable,'-c','import time;time.sleep(60)']);print(p.process.pid,flush=True);time.sleep(60)"
        host=subprocess.Popen([sys.executable,"-u","-c",code],cwd=studio.HERE,stdout=subprocess.PIPE,stderr=subprocess.PIPE,text=True,creationflags=subprocess.CREATE_NO_WINDOW)
        handle=None
        kernel=ctypes.WinDLL("kernel32",use_last_error=True)
        kernel.OpenProcess.argtypes=[w.DWORD,w.BOOL,w.DWORD];kernel.OpenProcess.restype=w.HANDLE
        kernel.WaitForSingleObject.argtypes=[w.HANDLE,w.DWORD];kernel.CloseHandle.argtypes=[w.HANDLE]
        try:
            pid=int(host.stdout.readline().strip())
            handle=kernel.OpenProcess(0x00100000,False,pid)
            self.assertTrue(handle)
            host.kill();host.wait(5)
            self.assertEqual(0,kernel.WaitForSingleObject(handle,5000))
        finally:
            if host.poll() is None:host.kill();host.wait(5)
            if handle:kernel.CloseHandle(handle)
            host.stdout.close();host.stderr.close()
    def test_project_paths_cannot_escape_library(self):
        for identity in ("../elsewhere","",None,"a"*31,"Z"*32):
            with self.assertRaises(ValueError):studio.project_path(identity)

    @unittest.skipUnless(os.name=="nt","Windows file-sharing behavior")
    def test_checkpoint_retries_reader_sharing_violation(self):
        path=studio.WORK/"state.json"
        original=Path.replace
        calls=[]
        def replace(source,target):
            calls.append(1)
            if len(calls)==1:
                raise PermissionError("sharing violation")
            return original(source,target)
        with patch.object(Path,"replace",replace):
            studio.atomic_json(path,{"completed":50})
        self.assertEqual({"completed":50},json.loads(path.read_text(encoding="utf-8")))
        self.assertEqual(2,len(calls))

    def test_instance_lock_prevents_second_host_for_same_library(self):
        studio.acquire_instance_lock()
        code="import studio,sys;from pathlib import Path;studio.WORK=Path(sys.argv[1])\ntry:studio.acquire_instance_lock();print('unexpected')\nexcept OSError:print('blocked')"
        try:
            result=subprocess.run([sys.executable,"-u","-c",code,str(studio.WORK)],cwd=studio.HERE,
                capture_output=True,text=True,timeout=5,creationflags=getattr(subprocess,"CREATE_NO_WINDOW",0))
            self.assertEqual("blocked",result.stdout.strip(),result.stderr)
        finally:studio.SESSION_LOCK.close();studio.SESSION_LOCK=None

    def test_recent_projects_show_running_job_without_calling_it_interrupted(self):
        p=self.project()
        gate=threading.Event()
        worker=threading.Thread(target=lambda:gate.wait(3));worker.start();studio.WORKER=worker
        studio.STATE.update(status="generating",projectId=p.name,updatedAt=1)
        try:self.assertEqual("generating",studio.projects()[0]["status"])
        finally:gate.set();worker.join(5);studio.WORKER=None

    def test_project_rename_archive_and_restore_preserve_draft(self):
        project=self.project("trial_ready")
        studio.restore()
        edit={"kind":"project","id":project.name}
        studio.catalog_edit({**edit,"name":"周末的声音"})
        self.assertEqual("周末的声音",studio.STATE["name"])
        studio.catalog_edit({**edit,"archived":True})
        studio.restore()
        self.assertEqual("idle",studio.STATE["status"])
        self.assertTrue(studio.projects()[0]["archived"])
        studio.catalog_edit({**edit,"archived":False})
        studio.restore()
        self.assertEqual("trial_ready",studio.STATE["status"])
        self.assertEqual("周末的声音",studio.STATE["name"])

    def test_guide_and_legacy_bookmark_serve_the_current_manual(self):
        server = studio.ThreadingHTTPServer(("127.0.0.1", 0), studio.Handler)
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        connection = http.client.HTTPConnection("127.0.0.1", server.server_port, timeout=5)
        try:
            guide = (studio.HERE / "README.md").read_text(encoding="utf-8")
            for path in ("/guide", "/guide.txt"):
                connection.request("GET", path)
                response = connection.getresponse()
                self.assertEqual(200, response.status)
                self.assertIn("text/html", response.getheader("Content-Type"))
                self.assertIn(guide, response.read().decode("utf-8"))
            for name in ("studio-guide.webp", "studio-library.gif", "FORMAT.md", "index-runtime/README.md"):
                connection.request("GET", "/" + name)
                response = connection.getresponse()
                self.assertEqual(200, response.status)
                self.assertEqual((studio.HERE / name).read_bytes(), response.read())
        finally:
            connection.close()
            server.shutdown()
            server.server_close()
            thread.join()

    def test_http_create_requires_language_and_limits_name_before_trial_only_start(self):
        token="c"*32
        incoming=studio.WORK/"incoming";incoming.mkdir()
        (incoming/(token+".reference.wav")).write_bytes(b"test fixture")
        server=studio.ThreadingHTTPServer(("127.0.0.1",0),studio.Handler)
        thread=threading.Thread(target=server.serve_forever,daemon=True);thread.start()
        connection=http.client.HTTPConnection("127.0.0.1",server.server_port,timeout=5)
        def post(body,path="/api/create"):
            connection.request("POST",path,json.dumps(body),{"Content-Type":"application/json","X-Tafeng-Token":studio.TOKEN})
            response=connection.getresponse();return response.status,json.loads(response.read())
        try:
            with patch.object(studio,"runtime",return_value={"ready":True}),patch.object(studio,"start_job") as start:
                base={"reference":token,"name":"测试","locale":"ja-JP","referenceLanguage":"zh","referenceSource":"VOICEVOX:ずんだもん"}
                self.assertEqual(400,post({**base,"name":"长"*41})[0])
                self.assertEqual(400,post({**base,"name":"🚲"*21})[0])
                self.assertEqual(400,post({**base,"locale":None})[0])
                self.assertEqual(400,post({**base,"referenceSource":"长"*61})[0])
                self.assertEqual(400,post({**base,"referenceSource":"🚲"*31})[0])
                self.assertFalse(start.called)
                self.assertEqual(200,post(base)[0])
                project,kind=start.call_args.args
                self.assertEqual("trial",kind)
                meta=json.loads((project/"project.json").read_text(encoding="utf-8"))
                self.assertEqual("ja-JP",meta["locale"])
                self.assertEqual("zh",meta["referenceLanguage"])
                self.assertEqual("VOICEVOX:ずんだもん",meta["referenceSource"])
                self.assertEqual("auto",meta["pace"])
                self.assertIn("time.minute.8",{i["id"] for i in json.loads((project/"trial-items.json").read_text(encoding="utf-8"))})
                studio.STATE.update(projectId=project.name,status="trial_ready")
                self.assertEqual(400,post({"projectId":"outdated","pace":"normal"},"/api/pace")[0])
                self.assertEqual(400,post({"projectId":project.name,"pace":"unknown"},"/api/pace")[0])
                self.assertEqual(200,post({"projectId":project.name,"pace":"normal"},"/api/pace")[0])
                after=json.loads((project/"project.json").read_text(encoding="utf-8"))
                self.assertEqual({**meta,"pace":"normal"},after)
                self.assertEqual(200,post({**base,"name":"🚲"*20,"referenceSource":"🚲"*30})[0])
        finally:
            connection.close();server.shutdown();server.server_close();thread.join(5)

if __name__=="__main__":unittest.main()
