#!/usr/bin/env python3
"""Run RIDGE API checks in the app's own test package on an attached USB phone."""
import argparse
import hashlib
import os
from pathlib import Path
import re
import subprocess
import sys

TEST='cn.ridge.mtb.lab'
APP='cn.ridge.mtb'
PORT='tcp:38475'
SUITES=['park','accounts','control','closed','withdrawn','outage','weather','privacy','erase','stats','report','hidden','restored','upgrade','drafts']

def insist(value, message):
    if not value:
        raise RuntimeError(message)

def checked_lab(path):
    p=Path(path)
    insist(re.fullmatch(r'/tmp/ridge-handset\.[A-Za-z0-9]{8}', str(p)) and p.is_dir() and not p.is_symlink() and p.owner()==Path.home().owner() and not (p.stat().st_mode & 0o077), '需要专属的测试目录')
    return p

def main():
    parser=argparse.ArgumentParser(description='RIDGE 隔离真机联调')
    parser.add_argument('lab',type=checked_lab)
    parser.add_argument('suites', nargs='+', choices=['install','remove']+SUITES)
    parser.add_argument('--serial',default=os.environ.get('ANDROID_SERIAL'))
    o=parser.parse_args()
    lab=o.lab
    tools=Path(os.environ.get('ANDROID_HOME',Path.home()/'Android/Sdk'))/'build-tools'
    serial=o.serial
    if not serial:
        attached=[r.split()[0] for r in subprocess.check_output(['adb','devices','-l'],text=True).splitlines() if ' device ' in r and 'usb:' in r]
        insist(len(attached)==1,'请指定唯一 USB 真机')
        serial=attached[0]
    devices=subprocess.check_output(['adb','devices','-l'],text=True).splitlines()
    insist(any(k.split()[:2]==[serial,'device'] and 'usb:' in k for k in devices),'仅支持 USB 实体手机')
    def adb(*args):
        return subprocess.check_output(['adb','-s',serial,*args],timeout=150,stderr=subprocess.STDOUT).decode().strip()
    def state():
        return ('TrackService' in adb('shell','dumpsys activity services '+APP),adb('shell','pidof '+APP+' || true'))
    def installed():
        return 'package:'+TEST in adb('shell','pm list packages '+TEST).splitlines()
    def current():
        path=adb('shell','pm path '+TEST).splitlines()[0].removeprefix('package:')
        insist(path.endswith('/base.apk') and TEST in path and re.fullmatch(r'/data/app/[A-Za-z0-9_=+./~-]+',path),'验收包路径不匹配')
        return adb('shell','sha256sum '+path).split()[0]
    def bound():
        return [line.split()[-1] for line in adb('reverse','--list').splitlines() if line.split()[-2:-1]==[PORT]]
    fingerprint=lab/'fingerprint'
    apk=lab/'android/app/build/outputs/apk/preview/app-preview.apk'
    port=int((lab/'port').read_text())
    insist(1024<=port<=65535,'无效测试端口')
    local='tcp:'+str(port)
    for suite in o.suites:
        before=state()
        if installed():
            insist(fingerprint.is_file() and current()==fingerprint.read_text().strip(),'验收包不属于本次测试，请检查')
        if suite=='install':
            insist(not before[0], '正在骑行，稍后安装验收包')
            aapt=sorted((p/'aapt' for p in tools.glob('[3-9]*') if (p/'aapt').is_file()))[-1]
            data=subprocess.check_output([aapt,'dump','badging',apk])
            insist(data.startswith(b"package: name='cn.ridge.mtb.lab'") and b'launchable-activity:' not in data and b'ACCESS_FINE_LOCATION' not in data and b'ACCESS_COARSE_LOCATION' not in data,'验收包标识或权限有误')
            insist(bound() in ([],[local]),'本次测试端口已被占用')
            digest=hashlib.file_digest(apk.open('rb'),'sha256').hexdigest()
            if not installed() or current()!=digest:
                insist('Success' in adb('install','-r','--no-streaming',str(apk)),'安装失败')
            insist(current()==digest,'测试包校验未通过')
            fingerprint.write_text(digest)
            if not bound():
                adb('reverse','--no-rebind',PORT,local)
            insist(bound()==[local],'测试转发失败')
            print('专属验收包已就绪，无桌面入口和定位权限')
        elif suite=='remove':
            insist(not before[0], '正在骑行，稍后移除验收包')
            if installed():
                insist('Success' in adb('uninstall',TEST),'无法移除验收包')
            if bound()==[local]:
                adb('reverse','--remove',PORT)
            insist(not installed(),'测试包仍存在')
            print('本次验收包已移除')
        else:
            insist(installed() and bound()==[local],'请先连接本次验收包')
            result=adb('shell',f'am instrument -w -e suite {suite} {TEST}/cn.ridge.mtb.Inspector')
            print(suite,*[s for s in result.splitlines() if s.startswith('INSTRUMENTATION_RESULT: ')][:4],flush=True)
            insist('INSTRUMENTATION_CODE: 0' in result and 'passed=' in result,'验收未通过')
        if before[0]:
            insist(state()==before,'原记录服务发生变化，请停止测试并核对')
if __name__=='__main__':
    try: main()
    except (OSError, RuntimeError,ValueError,subprocess.SubprocessError,IndexError) as e:
        print('未完成。',str(e),file=sys.stderr)
        sys.exit(1)
