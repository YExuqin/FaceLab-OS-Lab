import argparse
import re
import subprocess
import time
import xml.etree.ElementTree as ET
from pathlib import Path

import os, shutil
PROJECT=Path(__file__).resolve().parents[2]
ROOT=PROJECT/"evidence/emulator-reproduction"
ROOT.mkdir(parents=True,exist_ok=True)
FIXTURES=PROJECT/"app/src/androidTest/assets/fixtures"
sdk=Path(os.environ.get("ANDROID_HOME",Path.home()/"AppData/Local/Android/Sdk"))
ADB=Path(os.environ.get("FACELAB_ADB",shutil.which("adb") or str(sdk/"platform-tools/adb.exe")))
SERIAL=os.environ.get("FACELAB_SERIAL","emulator-5554")
OUT=ROOT/"screenshots"
OUT.mkdir(exist_ok=True)

def adb(*args,binary=False):
    value=subprocess.run([str(ADB),"-s",SERIAL,*args],capture_output=True,check=True,timeout=60)
    return value.stdout if binary else value.stdout.decode("utf-8","replace").strip()

def screen(name):
    target=OUT/name
    target.write_bytes(adb("exec-out","screencap","-p",binary=True))
    print(target)

def command(op="dump",value="",index=0):
    import shlex
    args=["am","instrument","-w","-r","-e","op",op,"-e","value",value,"-e","index",str(index),"edu.swu.facelab.driver/.UiDriver"]
    result=adb("shell",shlex.join(args))
    if "INSTRUMENTATION_RESULT: check=PASS" not in result:
        raise RuntimeError(result)
    data=result.split("INSTRUMENTATION_RESULT: xml=",1)[1].split("\nINSTRUMENTATION_",1)[0]
    (ROOT/"last-ui.xml").write_text(data,encoding="utf-8")
    return list(ET.fromstring(data).iter("node"))

def nodes():
    return command()

def click(text):
    matches=[n for n in nodes() if n.get("text")==text or n.get("content-desc")==text]
    if len(matches)!=1:raise ValueError(f"Expected one node for {text!r}, got {len(matches)}")
    x1,y1,x2,y2=map(int,re.findall(r"\d+",matches[0].get("bounds")))
    adb("shell","input","tap",str((x1+x2)//2),str((y1+y2)//2))
    time.sleep(.4)

def main():
    parser=argparse.ArgumentParser();parser.add_argument("action",choices=["dump","screen","click","text","scroll"]);parser.add_argument("value",nargs="?",default="screen.png");args=parser.parse_args()
    if args.action=="dump":
        for n in nodes():
            if n.get("text") or n.get("content-desc"):print(n.get("class"),repr(n.get("text")),repr(n.get("content-desc")),n.get("bounds"))
    elif args.action=="screen":screen(args.value)
    else:command(args.action,args.value)

if __name__=="__main__":main()
