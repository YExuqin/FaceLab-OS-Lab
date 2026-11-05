import json,time,re
from pathlib import Path
from adb_ui import adb,command,nodes,ROOT

def texts():return [n.get('text','') for n in nodes()]
def wait(value):
    deadline=time.monotonic()+20
    while time.monotonic()<deadline:
        current=texts()
        if any(value in t for t in current):return current
        time.sleep(.3)
    raise AssertionError((value,current))
def tap(value):
    if value not in {'实验','识别','1','2','emulator_replay'}:
        for _ in range(8):
            current=nodes()
            candidates=[n for n in current if n.get('content-desc')==value]
            if not candidates:candidates=[n for n in current if n.get('text')==value]
            if not candidates:break
            x1,y1,x2,y2=map(int,re.findall(r'-?\d+',candidates[0].get('bounds')))
            if 280<=y1<y2<=2085:break
            command('scroll','up' if y2<=300 else 'down')
    command('click',value)

adb('shell','am','force-stop','edu.swu.facelab')
adb('shell','am','start','-W','-n','edu.swu.facelab/.ui.MainActivity')
wait('活体通过')
tap('实验');tap('查看线程与 IPC')
tap('每模型线程');tap('1');tap('应用配置')
wait('dual_t1_q1_d320_fp32');wait('双进程已连接')
tap('每模型线程');tap('2');tap('应用配置')
wait('dual_t2_q1_d320_fp32');wait('双进程已连接')
tap('收起线程与 IPC')
tap('场景');tap('emulator_replay')
tap('开始一次30秒记录');wait('结束本次记录')
time.sleep(1)
run=next(t for t in texts() if t.startswith('run-')).split()[0]
print('RECORDING',run,flush=True)
time.sleep(30)
wait('记录已保存');assert '开始一次30秒记录' in texts()
print('CONTROLS_PASS threads=1->2 record=30s',flush=True)
out=ROOT/'redesign-v130'
data={'configuration_reload':'PASS','threads_applied':[1,2],'recording':'PASS','run_id':run,'scenario':'emulator_replay','scope':'UI configuration and recording smoke test, not part of historical performance comparison'}
(out/'controls-check.json').write_text(json.dumps(data,ensure_ascii=False,indent=2),encoding='utf-8')
tap('识别')
