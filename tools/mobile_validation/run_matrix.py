"""Repeat complete 30-second production CameraX runs on one fixed emulator fixture."""
import hashlib
import json
import shlex
import subprocess
import time
import argparse
import re
from adb_ui import adb, command, nodes, ROOT, ADB, SERIAL, PROJECT, FIXTURES

parser=argparse.ArgumentParser()
parser.add_argument("--tag",default="matrix")
args=parser.parse_args()
if not re.fullmatch(r"[a-zA-Z0-9_.-]+",args.tag): parser.error("Invalid output tag")
OUT=ROOT/args.tag; OUT.mkdir(exist_ok=True)
(OUT/"events").mkdir(exist_ok=True)
configs=[(True,2,1,320,False),(False,2,1,320,False),(True,1,1,320,False),(True,4,1,320,False),(True,2,8,320,False),(True,2,1,640,False),(True,2,1,320,True)]
records=json.loads((OUT/"runs.json").read_text()) if (OUT/"runs.json").exists() else []
apk=PROJECT.parent/"FaceLab-debug.apk"
metadata={"apk_sha256":hashlib.sha256(apk.read_bytes()).hexdigest(),"fixture_sha256":hashlib.sha256((FIXTURES/"image_T1.jpg").read_bytes()).hexdigest(),"serial":SERIAL,"warmup_seconds":10,"record_seconds":30,"repeats":3,"device":adb("shell","getprop","ro.build.fingerprint"),"scope":"Android emulator camera replay; not a physical PAD trial"}
(OUT/"protocol.json").write_text(json.dumps(metadata,indent=2),encoding="utf-8")
def text(): return [n.get("text","") for n in nodes()]
def wait(value,timeout=18):
    end=time.monotonic()+timeout
    while time.monotonic()<end:
        found=text()
        if any(value in t for t in found):return found
        time.sleep(.3)
    raise AssertionError((value,found))
def configure(c):
    dual,threads,capacity,size,int8=c
    adb("shell","am","force-stop","edu.swu.facelab")
    xml=f'''<?xml version="1.0" encoding="utf-8"?><map><boolean name="dual" value="{str(dual).lower()}"/><int name="threads" value="{threads}"/><int name="capacity" value="{capacity}"/><int name="size" value="{size}"/><boolean name="int8" value="{str(int8).lower()}"/><float name="similarity" value="0.65"/><float name="live" value="0.8"/></map>'''
    subprocess.run([str(ADB),"-s",SERIAL,"shell",shlex.join(["run-as","edu.swu.facelab","sh","-c","cat > shared_prefs/ui.MainActivity.xml"])],input=xml.encode(),check=True,capture_output=True)
    adb("shell","am","start","-W","-n","edu.swu.facelab/.ui.MainActivity")
    wait("活体通过")
    time.sleep(10)
    command("click","实验");command("click","查看线程与 IPC")
    label=f"{'dual' if dual else 'single'}_t{threads}_q{capacity}_d{size}_{'int8' if int8 else 'fp32'}"
    wait(label)
    command("click","收起线程与 IPC")
    command("scroll","down")
    command("click","场景");command("click","emulator_replay")
    return label

for repeat in range(3):
    order=configs[repeat*2:]+configs[:repeat*2]
    for config in order:
        dual,threads,capacity,size,int8=config
        expected=f"{'dual' if dual else 'single'}_t{threads}_q{capacity}_d{size}_{'int8' if int8 else 'fp32'}"
        if any(r["repeat"]==repeat+1 and r["config"]==expected for r in records):continue
        label=configure(config)
        command("click","开始一次30秒记录")
        wait("结束本次记录")
        time.sleep(1)
        run=next(t for t in text() if t.startswith("run-" )).split()[0]
        print("START",repeat+1,label,run,flush=True)
        time.sleep(31)
        wait("记录已保存")
        names=adb("shell","run-as","edu.swu.facelab","ls","files/evidence").splitlines()
        pids=adb("shell","pidof","edu.swu.facelab").split()
        if config[0]:pids+=adb("shell","pidof","edu.swu.facelab:ai").split()
        files=[]
        for name in names:
            if name.startswith(("main-","ai-")) and name.rsplit("-",1)[-1].split(".")[0] in pids:
                data=adb("exec-out","run-as","edu.swu.facelab","cat","files/evidence/"+name,binary=True)
                (OUT/"events"/name).write_bytes(data);files.append(name)
        records.append({"repeat":repeat+1,"config":label,"run_id":run,"pids":pids,"files":files})
        (OUT/"runs.json").write_text(json.dumps(records,indent=2),encoding="utf-8")
        print("DONE",len(records),label,flush=True)
print("MATRIX_COMPLETE",len(records),flush=True)
