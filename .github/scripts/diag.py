import sys, time, re
from emulator import *
P="com.speedtester.app"; C=P+"/.TestTileService"
def st(label):
    pol=shell("dumpsys window policy",check=False)
    d=re.search(r"KeyguardServiceDelegate[\\s\\S]*?(?=\\n\\s*\\n|Looper|$)",pol)
    print("##",label,"|",shell("dumpsys window | grep -E 'mCurrentFocus|mFocusedApp|mDreamingLockscreen|KeyguardController' -A1",check=False).replace("\\n"," ; ")[:600])
    print("   policy:",(d.group(0) if d else "none").replace("\\n"," ")[:400])
    try: print("   text:",texts()[:25])
    except Exception as e: print("   text failed",str(e)[:100])
    screenshot(re.sub("[^a-z0-9]+","-",label.lower()))
def log(): print(adb("logcat","-d","-v","time","-b","main,system,events",check=False) and "\\n".join([l for l in adb("logcat","-d","-v","time","-b","main,system,events",check=False).splitlines() if re.search(r"SpeedTester|speedtester|TileService|CustomTile|QSTile|Bouncer|dismissing|START u0|KeyguardViewMed|click_tile|tile",l)][-60:])[:9000]); adb("logcat","-c",check=False)
install(sys.argv[1],P); shell(f"am start -W -n {P}/.MainActivity"); time.sleep(25); st("app open")
shell(f"cmd statusbar add-tile {C}"); shell("input keyevent KEYCODE_HOME"); time.sleep(3)
print(shell("cmd statusbar help",check=False)[:1500])
shell("locksettings set-pin 1234; settings put secure lock_screen_lock_after_timeout 0"); time.sleep(1)
for how in ("cmd","touch"):
    shell("input keyevent KEYCODE_SLEEP"); time.sleep(3); shell("input keyevent KEYCODE_WAKEUP"); time.sleep(3); st(how+" locked"); adb("logcat","-c",check=False)
    shell("cmd statusbar expand-settings"); time.sleep(4); st(how+" qs open")
    if how=="cmd": shell(f"cmd statusbar click-tile {C}")
    else:
        hit=[n for n in nodes() if "Speed test" in n[0]]
        print("   tile nodes",hit)
        if hit: shell(f"input tap {hit[-1][1]} {hit[-1][2]}")
    time.sleep(4); st(how+" after click"); log()
    shell("input text 1234"); time.sleep(1); shell("input keyevent KEYCODE_ENTER"); time.sleep(5); st(how+" after pin"); log()
    print("   awake:", "KEEP_SCREEN_ON" in shell("dumpsys window windows"))
    shell("input keyevent KEYCODE_HOME"); time.sleep(2)
