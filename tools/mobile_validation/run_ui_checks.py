"""Exercise actual emulator UI. Public fixture identity is only a test label."""
import json
import re
import time
import struct
from pathlib import Path
from adb_ui import adb, command, nodes, screen, ROOT

checks = []
def texts(): return [n.get("text", "") for n in nodes()]
def wait_text(value, timeout=15):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        current = texts()
        if any(value in t for t in current): return current
        time.sleep(.3)
    raise AssertionError(f"Missing {value}: {current}")
def passed(name, detail):
    checks.append({"test":name,"check":"PASS","detail":detail,"device_time":adb("shell","date","-Iseconds")})
    (ROOT / "ui-checks.json").write_text(json.dumps(checks,ensure_ascii=False,indent=2),encoding="utf-8")
    print(name, "PASS", flush=True)
def tap(text): return command("click",text)
def back(): adb("shell","input","keyevent","4")

adb("shell","settings","put","system","accelerometer_rotation","0")
adb("shell","settings","put","system","user_rotation","0")
time.sleep(1)
adb("shell","am","force-stop","edu.swu.facelab")
adb("shell","am","start","-W","-n","edu.swu.facelab/.ui.MainActivity")
time.sleep(.5)
tap("系统与实验")
wait_text("已处理")
end=time.monotonic()+15
while True:
    status=next(t for t in texts() if "已处理" in t)
    if int(re.search(r"已处理 (\d+)",status)[1]) >= 5: break
    if time.monotonic()>end: raise AssertionError(status)
passed("early_tab_camera_continues",status)
screen("system-running.png")
tap("识别预览");wait_text("活体通过");screen("preview-unknown.png")
tap("注册身份");wait_text("注册本地身份")
command("text","Fixture_A")
tap("注册");assert "注册本地身份" in texts()
passed("enrollment_requires_checkbox", "Dialog remains open without checkbox")
tap("本人同意在本机保存人脸特征用于课程实验，可随时删除")
time.sleep(2.5)
screen("enrollment-dialog.png")
tap("注册");wait_text("Fixture_A");time.sleep(4);screen("preview-enrolled.png")
passed("enroll_and_recognize_fixture", "Public sample replay registered as Fixture_A; UI cosine and label visible")
adb("shell","input","keyevent","3")
time.sleep(1)
adb("shell","am","start","-n","edu.swu.facelab/.ui.MainActivity")
wait_text("Fixture_A")
passed("background_resume", "Camera and identity resume after HOME")
adb("shell","settings","put","system","user_rotation","1")
end=time.monotonic()+20
while True:
    time.sleep(.5)
    png=adb("exec-out","screencap","-p",binary=True)
    width,height=struct.unpack('>II',png[16:24])
    current=texts()
    if width>height and any(re.search(r'检测 \d',t) for t in current):break
    if time.monotonic()>end:raise AssertionError((width,height,current))
time.sleep(1)
screen("preview-landscape.png")
passed("landscape_layout", {"width":width,"height":height,"detail":"Landscape screenshot dimensions asserted and numeric inference results observed"})
adb("shell","settings","put","system","user_rotation","0")
time.sleep(2);wait_text("Fixture_A")
tap("系统与实验")
before=adb("shell","pidof","edu.swu.facelab:ai")
command("scroll","down")
tap("模拟 AI 服务意外终止")
start=time.monotonic()
for _ in range(30):
    try: after=adb("shell","pidof","edu.swu.facelab:ai")
    except Exception: after=""
    if after and after!=before: break
    time.sleep(.2)
else: raise AssertionError("AI PID did not change")
command("scroll","up")
wait_text("双进程已连接")
tap("识别预览");wait_text("Fixture_A")
screen("service-recovered.png")
passed("ai_process_recovery", {"old_ai_pid":before,"new_ai_pid":after,"observed_seconds":round(time.monotonic()-start,3)})
tap("删除模板");tap("Fixture_A");wait_text("确认删除");screen("delete-confirm.png")
tap("删除");wait_text("未知身份")
adb("shell","am","force-stop","edu.swu.facelab")
adb("shell","am","start","-n","edu.swu.facelab/.ui.MainActivity")
wait_text("未知身份");screen("preview-deleted.png")
passed("delete_persists_after_restart", "Fixture_A removed and remains unknown after process restart")
print("UI_CHECKS_COMPLETE",len(checks),flush=True)
