# 測試分支專用：在一次性模擬器上測「Shizuku-Next 提示」。不碰任何真實帳號。
import os,re,subprocess,sys,time,glob,xml.etree.ElementTree as ET
PKG,ACT,VER=os.environ['PKG'],os.environ['ACT'],os.environ['VER']
OLD,NEW,SHZ=os.environ['OLD'],os.environ['NEW'],os.environ['SHZ']
AUTH=os.environ['AUTH']; READY=os.environ['READY']; NOTREADY=os.environ['NOTREADY']; TOGGLE=os.environ.get('TOGGLE','')
HINT='Android 17 用官方版 Shizuku'; BTN='下載 Shizuku-Next'
os.makedirs('shots',exist_ok=True); res=[]
def adb(*a,t=120):
    p=subprocess.run(['adb',*a],capture_output=True,text=True,timeout=t,errors='replace'); return p.stdout+p.stderr
def sh(c,t=120): return adb('shell',c,t=t)
def ok(name,cond,extra=''):
    res.append(bool(cond)); l=('PASS ' if cond else 'FAIL ')+name+((' | '+str(extra)[:300]) if extra else ''); print(l,flush=True)
    open('shots/result.txt','a').write(l+'\n')
def shot(n): 
    with open(f'shots/{n}.png','wb') as f: subprocess.run(['adb','exec-out','screencap','-p'],stdout=f,timeout=60)
def nodes():
    for _ in range(4):
        sh('rm -f /sdcard/u.xml; uiautomator dump /sdcard/u.xml')
        x=adb('exec-out','cat','/sdcard/u.xml')
        try: return [n.attrib for n in ET.fromstring(x[x.index('<?xml'):x.rindex('>')+1]).iter('node')]
        except Exception: time.sleep(2)
    return []
def tap(n):
    a,b,c,d=map(int,re.findall(r'\d+',n['bounds'])); sh(f'input tap {(a+c)//2} {(b+d)//2}'); time.sleep(3)
W,H=1080,2400
def size():
    global W,H
    m=re.findall(r'(\d+)x(\d+)',sh('wm size')); W,H=map(int,m[-1])
def swipe(): sh(f'input swipe {W//2} {int(H*.72)} {W//2} {int(H*.36)} 500'); time.sleep(1)
def launch():
    sh(f'am force-stop {PKG}'); sh(f'am start -W -n {PKG}/{ACT}'); time.sleep(5)
def scan(find=None,name=None):
    """從頂端往下捲，收集全部文字；find 有給就停在找到的畫面。"""
    launch(); seen=[]; last=None; same=0
    for _ in range(60):
        ns=nodes(); ts=[n.get('text','') for n in ns if n.get('text')]
        seen+=[t for t in ts if t not in seen]
        if find:
            hit=[n for n in ns if find in n.get('text','') and int(re.findall(r'\d+',n['bounds'])[3])<H*.92]
            if hit:
                if name: shot(name)
                return hit[0],seen
        same=same+1 if ts==last else 0; last=ts
        if same>=2: break
        swipe()
    return None,seen
def has(seen,s): return any(s in t for t in seen)
def crash(): return adb('logcat','-d','-b','crash')
def pkgtime(k):
    m=re.search(k+r'=(.+)',sh(f'dumpsys package {PKG}')); return m.group(1).strip() if m else ''
size(); sh('svc power stayon true; input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard'); adb('logcat','-c')
print('Android',sh('getprop ro.build.version.release').strip(),'SDK',sh('getprop ro.build.version.sdk').strip())
# 1 覆蓋安裝
print(adb('install','-g',OLD,t=300)); f0=pkgtime('firstInstallTime'); v0=pkgtime('versionName')
if TOGGLE:
    n,_=scan(TOGGLE); before=n.get('checked') if n else None
    if n: tap(n)
    n,_=scan(TOGGLE); mid=n.get('checked') if n else None
o=adb('install','-r','-g',NEW,t=300)
ok('測試版可直接蓋過正式版（同簽章）','Success' in o and pkgtime('versionName')==VER and pkgtime('firstInstallTime')==f0,f'{v0} -> {pkgtime("versionName")} {o.strip()[-120:]}')
if TOGGLE:
    n,_=scan(TOGGLE); ok('覆蓋後設定有保留',n and mid!=before and n.get('checked')==mid,f'{before}->{mid}->{n and n.get("checked")}')
# 2 沒有 Shizuku
b,_=scan(BTN,'1-no-shizuku'); _,seen=scan()
ok('沒裝 Shizuku：有說明',has(seen,HINT)); ok('沒裝 Shizuku：有下載按鈕',b)
ok('沒裝 Shizuku：狀態文字',has(seen,NOTREADY),[t for t in seen if 'Shizuku' in t][:4])
b,_=scan(BTN)
if b:
    adb('logcat','-c'); tap(b); time.sleep(6); lg=adb('logcat','-d'); m=re.findall(r'START u0 .*?dat=(\S+)',lg); shot('2-download-page')
    ok('下載按鈕會打開 GitHub 網頁',any('github.com' in x for x in m),m)
sh('input keyevent KEYCODE_HOME')
# 3 真的 Shizuku-Next
o=adb('install','-g',SHZ,t=300); ok('Shizuku-Next 安裝','Success' in o,o.strip()[-200:])
SP='moe.shizuku.privileged.api'
def start_shz():
    sh(f'monkey -p {SP} -c android.intent.category.LAUNCHER 1'); time.sleep(5)
    d=sh(f'pm path {SP}').strip().splitlines()[0].replace('package:','').rsplit('/',1)[0]
    lib=sh(f'ls {d}/lib/*/libshizuku.so').strip().splitlines()[0]
    o=sh(lib,t=90); time.sleep(6); return o
o=start_shz(); alive=sh('ps -A | grep -i shizuku'); ok('Shizuku-Next 服務啟動','shizuku' in alive,(alive+o)[-250:])
b,_=scan(AUTH,'3-running-not-authorized'); _,seen=scan()
ok('已啟動未授權：有說明和授權鈕',b and has(seen,HINT) and has(seen,BTN))
b,_=scan(AUTH)
if b:
    tap(b); time.sleep(3); shot('4-permission-dialog')
    al=[n for n in nodes() if re.search(r'allow all|always|^allow|允許',n.get('text',''),re.I) and n.get('clickable')=='true']
    print('對話框',[n.get('text') for n in al]); 
    if al: tap(al[0])
_,seen=scan(); 
ok('授權後：狀態變成已就緒',has(seen,READY),[t for t in seen if 'Shizuku' in t][:4])
ok('授權後：提示消失',seen and not has(seen,HINT) and not has(seen,BTN)); scan(READY,'5-authorized')
# 4 停掉
sh('pkill -f shizuku_server; pkill -f shizuku_starter'); time.sleep(5)
_,seen=scan(); ok('服務停掉後：提示再出現',has(seen,HINT) and has(seen,BTN)); scan(BTN,'6-stopped')
start_shz(); _,seen=scan(); ok('重新啟動後：不用再授權就恢復',has(seen,READY) and not has(seen,HINT))
c=crash(); ok('全程沒有當掉',PKG not in c,c[-300:] if PKG in c else '')
print(sum(res),'/',len(res)); sys.exit(0 if all(res) else 1)
