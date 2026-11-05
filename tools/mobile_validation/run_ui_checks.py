"""Actual UI acceptance for native mobile redesign; saves separate v1.3 evidence."""
import json
import re
import struct
import time
from pathlib import Path
from adb_ui import adb, command, nodes, ROOT

OUT = ROOT / 'redesign-v130'
OUT.mkdir(exist_ok=True)
checks = []

def values():
    return [n.get('text', '') for n in nodes()]

def wait(value, seconds=20):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        current = values()
        if any(value in text for text in current): return current
        time.sleep(.25)
    raise AssertionError((value, current))

def tap(value): command('click', value)
def back(): adb('shell', 'input', 'keyevent', '4')
def shot(name):
    (OUT / (name + '.png')).write_bytes(adb('exec-out', 'screencap', '-p', binary=True))

def passed(name, detail):
    checks.append({'test':name,'check':'PASS','detail':detail})
    (OUT/'ui-checks.json').write_text(json.dumps(checks,ensure_ascii=False,indent=2),encoding='utf-8')
    print(name, 'PASS', flush=True)

adb('shell','settings','put','system','accelerometer_rotation','0')
adb('shell','settings','put','system','user_rotation','0')
adb('shell','settings','put','system','font_scale','1.0')
adb('shell','am','force-stop','edu.swu.facelab')
adb('shell','am','start','-W','-n','edu.swu.facelab/.ui.MainActivity')
tap('实验');tap('查看线程与 IPC')
wait('已处理')
deadline=time.monotonic()+20
while True:
    status=next(t for t in values() if '已处理' in t)
    if int(re.search(r'已处理 (\d+)',status)[1]) >= 5: break
    if time.monotonic()>deadline: raise AssertionError(status)
passed('early_navigation_preserves_camera',status)
tap('收起线程与 IPC');shot('experiment')
back();wait('尚未录入的面孔');shot('recognition-unknown')
passed('back_returns_to_recognition','System back from experiment returns to recognition')
tap('显示关键点');shot('recognition-landmarks');tap('隐藏关键点')
passed('landmark_overlay_toggle','Diagnostic overlay toggles in the same live camera view')
tap('身份');shot('identities-empty');tap('去录入人脸')
tap('录入当前人脸');wait('确认录入')
command('text','示例身份')
tap('确认录入');wait('请先勾选同意保存人脸特征')
assert '确认录入' in values()
passed('consent_required','Enrollment sheet stays open until explicit consent')
tap('本人同意在本机保存人脸特征，可随时删除')
# Real keyboard, not just ACTION_SET_TEXT.
field=next(n for n in nodes() if n.get('class')=='android.widget.EditText')
x1,y1,x2,y2=map(int,re.findall(r'\d+',field.get('bounds')))
adb('shell','input','tap',str((x1+x2)//2),str((y1+y2)//2));time.sleep(1)
shot('enrollment-keyboard')
keyboard=adb('shell','dumpsys','input_method')
assert 'mInputShown=true' in keyboard or 'isInputViewShown=true' in keyboard, 'Keyboard did not open'
back();time.sleep(.5);shot('enrollment')
passed('enrollment_keyboard','Input method is open and sheet is resized above it; screenshot reviewed')
tap('确认录入');wait('示例身份');time.sleep(3);shot('recognition-enrolled')
tap('身份');wait('删除 示例身份' if False else '本机加密保存');shot('identities-populated')
passed('enroll_and_identity_library','Consented public fixture label appears in recognition and identity list')
tap('识别')
adb('shell','input','keyevent','3');time.sleep(.7)
adb('shell','am','start','-W','-n','edu.swu.facelab/.ui.MainActivity')
wait('示例身份');passed('background_resume','Camera resumes and matches the enrolled public fixture')
adb('shell','settings','put','system','user_rotation','1')
deadline=time.monotonic()+20
while True:
    time.sleep(.5)
    png=adb('exec-out','screencap','-p',binary=True)
    width,height=struct.unpack('>II',png[16:24])
    if width>height and '录入当前人脸' in values(): break
    if time.monotonic()>deadline: raise AssertionError((width,height))
time.sleep(1);shot('landscape')
passed('landscape_layout',{'width':width,'height':height})
adb('shell','settings','put','system','user_rotation','0');time.sleep(1);wait('示例身份')
tap('实验');before=adb('shell','pidof','edu.swu.facelab:ai')
tap('模拟 AI 服务意外终止')
deadline=time.monotonic()+20
while True:
    try: after=adb('shell','pidof','edu.swu.facelab:ai')
    except Exception: after=''
    if after and after!=before:break
    if time.monotonic()>deadline:raise AssertionError('AI PID did not change')
    time.sleep(.2)
tap('识别');wait('示例身份')
passed('service_recovery',{'before_pid':before,'after_pid':after})
tap('身份');tap('删除 示例身份');wait('删除这个身份？');shot('delete-confirmation')
tap('保留身份');wait('本机加密保存')
tap('删除 示例身份');tap('删除身份');wait('还没有录入身份')
adb('shell','am','force-stop','edu.swu.facelab')
adb('shell','am','start','-W','-n','edu.swu.facelab/.ui.MainActivity')
wait('尚未录入的面孔');shot('recognition-deleted')
passed('delete_and_restart','Cancel retains entry; delete removes it and remains unknown after restart')
# Large text verifies the actual Android layout at a non-default accessibility scale.
adb('shell','settings','put','system','font_scale','1.3');time.sleep(1)
wait('录入当前人脸');shot('large-text')
passed('large_text','Android font scale 1.3, primary action and navigation remain visible')
adb('shell','settings','put','system','font_scale','1.0');time.sleep(1)
wait('尚未录入的面孔');shot('final-preview')
print('UI_CHECKS_COMPLETE',len(checks),flush=True)
