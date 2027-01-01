#!/usr/bin/env python3
"""Uses the release build of SpeedTester, including two real speed tests for saved-history insight.

Covers what unit tests can't: start-up of the shrunk build, stopping a test, a full measurement
against a listed server, the question before mobile data is used, and every page.
"""
import sys
import os
import hashlib
import collections
import re
import shlex
import struct
import xml.etree.ElementTree as ET
import json
from pathlib import Path
import subprocess
from reliability import baseline, ui_variant, quit_app, tap_target, keeps_screen_on
from emulator import OUT
import time

from emulator import (CheckFailed, adb, alive, back, focused, install, launch, nodes, ok, run, screenshot, sdk, see, shell, tap,
                      texts, wait_for)

PACKAGE = "com.speedtester.app"
START = "START TEST"


def swipe(up=True):
    shell("input swipe 540 1700 540 700 300" if up else "input swipe 540 700 540 1900 200")
    time.sleep(1)


def where(text):
    def find():
        hits = [n for n in nodes() if n[0] == text]
        return hits and hits[0]
    return wait_for(f"found {text!r}", find, 60)


def awake():
    return keeps_screen_on(PACKAGE)


def starts():
    """release build starts and finds a server by itself"""
    install(sys.argv[1], PACKAGE)
    probe = os.environ.get("UPDATER_PROBE_APK")
    if probe:
        adb("install", "-r", probe)
        result = shell("am instrument -w -r com.speedtester.updaterprobe/.UpdaterProbe", timeout=120)
        Path(OUT, "updater-native-probe.txt").write_text(result)
        if "NATIVE_UPDATER_ASSERTIONS_PASSED" not in result or "INSTRUMENTATION_CODE: -1" not in result:
            raise CheckFailed("actual separate signed updater native probe failed")
        ok("actual signed target native updater object/array/malformed/offset probe")
        shell(f"am force-stop {PACKAGE}")
    shell(f"am start -W -n {PACKAGE}/.MainActivity")
    time.sleep(4)
    alive(PACKAGE)
    screenshot("1-first-start")
    if sdk() >= 37 and "ACCESS_LOCAL_NETWORK" not in shell(f"dumpsys package {PACKAGE}"):
        raise CheckFailed("local network permission is not requested by the app")
    where(START)
    see("Test Server")
    visible = texts()
    if not all(label in visible for label in ("Download", "Upload")):
        # On shorter configurations, the larger readable rate tiles may be just
        # below the gauge. Reach them using the app's actual scroll container.
        shell("input swipe 540 1200 540 780 250")
        time.sleep(1)
    see("Download")
    see("Upload")
    screenshot("2-home")
    swipe(False)
    baseline(PACKAGE, PACKAGE + "/.MainActivity", OUT)
    where(START)
    comparison = Path(OUT, "apk-comparison.json")
    stable = os.environ.get("STABLE_APK")
    if stable:
        stable_apk = Path(stable)
        candidate = Path(sys.argv[1])
        release = json.loads(Path(os.environ["STABLE_RELEASE_METADATA"]).read_text())
        with stable_apk.open("rb") as source:
            stable_digest = hashlib.file_digest(source, "sha256").hexdigest()
        comparison.write_text(json.dumps({
            "stable_tag": release["tag_name"],
            "stable_sha256": stable_digest,
            "stable_apk_bytes": stable_apk.stat().st_size,
            "candidate_apk_bytes": candidate.stat().st_size,
            "scope": "same-emulator stable and candidate APK startup/PSS; candidate signed with the CI throwaway key"
        }, indent=2) + "\n")


def stops():
    """a running test keeps the screen on and can be stopped"""
    global START_PLACE
    START_PLACE = where(START)
    _, x, y = START_PLACE
    shell(f"input tap {x} {y}")
    wait_for("the screen stays on during a test", awake, 10)
    screenshot("3-testing")
    # The gauge keeps moving, so the screen can't be read; the Stop button takes Start's place.
    shell(f"input tap {x} {y}")
    see("Test stopped", 20)
    wait_for("actual production ordinary session admission and teardown", lambda:
        all(marker in adb("logcat", "-d", "-s", "SpeedTester-UPDATE-GUARD:D", "*:S") for marker in ("BEGIN ordinary", "END ordinary")), 20)
    if awake():
        raise CheckFailed("the screen is kept on after the test")
    ok("the screen may turn off again")


def measures(require_history=False):
    """a full test ends with a saved result and an explanation"""
    pid = alive(PACKAGE).strip()
    # Clear only this disposable emulator's logs before the actual full test.
    adb("logcat", "-c")
    _, x, y = where(START)
    shell(f"input tap {x} {y}")
    time.sleep(20)
    screenshot("4-measuring")
    see("Test complete", 120)
    log = adb("logcat", "--pid=" + pid, "-d", "-s", "SpeedTester-SPEED:D", "*:S")
    for label in ("Downloading", "Uploading"):
        if not any(label in line and "throughput window engine: rust" in line for line in log.splitlines()):
            raise CheckFailed(f"{label} completed without evidence of the Rust summary backend")
        if not any(label in line and "adaptive ramp engine: rust" in line for line in log.splitlines()):
            raise CheckFailed(f"{label} completed without evidence of the Rust adaptive ramp backend")
        if not any(label in line and "latency session engine: rust" in line for line in log.splitlines()):
            raise CheckFailed(f"{label} completed without Rust latency batch")
        if not any(label in line and "gauge engine: rust" in line for line in log.splitlines()):
            raise CheckFailed(f"{label} completed without Rust rolling gauge")
    ok("actual download and upload used Rust summaries, latency and gauge in the shrunk release")
    screenshot("5-result")
    # The responsive metric card can occupy more than one scroll screen.
    # Use real scroll gestures and still require the visible insight card.
    for _ in range(5):
        if any("What this means" in text for text in texts()):
            break
        swipe()
    see("What this means")
    marker = "history insight nonempty batch: rust" if require_history else "history insight engine: rust"
    wait_for("actual result insight uses Rust history aggregation", lambda: marker in
        adb("logcat", "-d", "-s", "SpeedTester-INSIGHT:D", "*:S"), 30)
    screenshot("6-explained-history" if require_history else "6-explained")
    # The second run and tile checks must begin from the actual Home top.
    for _ in range(5):
        if "Test Server" in texts():
            break
        swipe(False)
    see("Test Server")


def measures_saved_history():
    # A second ordinary measurement exercises an actual nonempty saved-history batch,
    # not a fabricated release result or a debug-only hook.
    measures(require_history=True)


def arne_manual_consent():
    """Release build loads ARNE JNI; no mobile probe starts by opening or cancelling."""
    tap("ARNE link comparison")
    see("Start Wi-Fi test")
    tap("Mobile data only")
    see("Allow mobile & start")
    screenshot("arne-mobile-consent")
    tap("Close")
    where(START)
    if awake():
        raise CheckFailed("ARNE starts a test before explicit consent")
    wait_for("actual pending ARNE consent reserves and releases update admission", lambda:
        all(marker in adb("logcat", "-d", "-s", "SpeedTester-UPDATE-GUARD:D", "*:S") for marker in ("BEGIN arne-consent", "END arne-consent")), 20)
    ok("ARNE native JNI loads and manual consent/cancel works in release")


def asks():
    """mobile data is only used after asking"""
    shell("svc wifi disable")
    time.sleep(8)
    tap(START, timeout=40)
    see("Test on mobile data?")
    screenshot("7-mobile-data")
    tap("Cancel")
    wait_for("actual pending mobile consent reserves and releases update admission", lambda:
        all(marker in adb("logcat", "-d", "-s", "SpeedTester-UPDATE-GUARD:D", "*:S") for marker in ("BEGIN mobile-consent", "END mobile-consent")), 20)
    shell("svc wifi enable")
    time.sleep(6)
    where(START)


def vibrates():
    """a tap gives light vibration through the shared theme"""
    def seen():
        return shell("dumpsys vibrator_manager", check=False).count(PACKAGE)
    before = seen()
    tap("Settings", last=True)
    if seen() <= before:
        print(shell("dumpsys vibrator_manager", check=False)[:6000])
        raise CheckFailed("the tap did not vibrate")
    ok("the tap vibrated")
    tap("Speed", last=True)


def stop_test():
    """Stops a test that the tile started. The Stop button sits where Start was."""
    _, x, y = START_PLACE
    # The first touch can still land on the closing Quick Settings panel or the unlock animation.
    for _ in range(3):
        shell(f"input tap {x} {y}")
        time.sleep(3)
        if not awake():
            break
    see("Test stopped", 20)


def tile():
    """the Quick Settings tile opens the app and starts a test, also after Android ended the app"""
    component = f"{PACKAGE}/.TestTileService"
    shell(f"cmd statusbar add-tile {component}")
    for ended in (False, True):
        shell("input keyevent KEYCODE_HOME")
        time.sleep(2)
        if ended:
            shell(f"am kill {PACKAGE}")
            time.sleep(2)
        shell("cmd statusbar expand-settings")
        time.sleep(3)
        screenshot("15-tile")
        shell(f"cmd statusbar click-tile {component}")
        wait_for("the tile opens the app", lambda: focused(PACKAGE), 20)
        wait_for("the tile starts a test", awake, 60)
        screenshot("16-tile-test")
        stop_test()
    if awake():
        raise CheckFailed("a second test started by itself")


def unlock(pin):
    """Turns the screen off and on, then opens the lock screen with the PIN."""
    shell("input keyevent KEYCODE_SLEEP")
    time.sleep(2)
    shell("input keyevent KEYCODE_WAKEUP")
    time.sleep(1)
    shell("wm dismiss-keyguard")
    time.sleep(2)
    shell(f"input text {pin}")
    shell("input keyevent KEYCODE_ENTER")
    wait_for("the phone is unlocked", lambda: not locked(), 20)


def locked():
    return "mDreamingLockscreen=true" in shell("dumpsys window")


def locked_tile():
    """on a locked phone the tile waits for the unlock, and a cancelled unlock starts nothing later"""
    pin = "1234"
    shell(f"locksettings set-pin {pin}; settings put secure lock_screen_lock_after_timeout 0")
    try:
        for cancelled in (True, False):
            shell("input keyevent KEYCODE_HOME")
            time.sleep(1)
            shell("input keyevent KEYCODE_SLEEP")
            time.sleep(3)
            shell("input keyevent KEYCODE_WAKEUP")
            wait_for("the phone is locked", locked, 20)
            shell("cmd statusbar expand-settings")
            time.sleep(3)
            # A real touch: the shell's own click does nothing on a locked phone.
            tap("Speed test")
            tapped = time.time()
            see("Enter PIN")
            screenshot(f"17-asks-to-unlock-{'cancelled' if cancelled else 'accepted'}")
            if cancelled:
                back()
                wait_for("the unlock is cancelled", lambda: locked() and "Enter PIN" not in texts(), 10)
                unlock(pin)
                time.sleep(2)
                if focused(PACKAGE):
                    raise CheckFailed("the unlock wasn't cancelled, so this checks nothing")
                shell(f"monkey -p {PACKAGE} -c android.intent.category.LAUNCHER 1")
                wait_for("the app is opened from its icon", lambda: focused(PACKAGE), 20)
                opened = time.time() - tapped
                print(f"      opened {opened:.0f} s after the tap")
                if opened > 55:
                    raise CheckFailed("too slow: the old version would have forgotten the tap by now")
                for _ in range(15):
                    if awake():
                        screenshot("18-unwanted-test")
                        raise CheckFailed("a test started though its unlock was cancelled")
                    time.sleep(1)
                where(START)
                ok("no test starts by itself")
            else:
                shell(f"input text {pin}")
                shell("input keyevent KEYCODE_ENTER")
                wait_for("the tile opens the app after the unlock", lambda: focused(PACKAGE) and not locked(), 20)
                wait_for("the tile starts a test", awake, 60)
                stop_test()
    finally:
        shell(f"locksettings clear --old {pin}", check=False)


def pages():
    """every page opens, and Back leads to where it came from"""
    tap("Settings", last=True)
    see("Manage your speed tests")
    see("App information")
    screenshot("settings-grouped-light")
    tap("Automation")
    see("Automatic choices")
    see("Choose the server")
    screenshot("8-automation")
    back()
    tap("Test history")
    time.sleep(2)
    screenshot("9-history")
    back()
    tap("Permissions")
    see("Location access")
    swipe()
    if sdk() >= 37:
        see("Local network")
    screenshot("10-permissions")
    back()
    tap("About & updates")
    see("Experimental updates", 20)
    # A manual experimental metadata check uses the new native array scanner;
    # the disposable test restores its original default, never installs an update.
    tap("Experimental updates")
    try:
        wait_for("shared Rust updater array scanner active in the signed app", lambda:
            "Rust metadata array scan active" in adb("logcat", "-d", "-s", "N2K02Updater:I", "*:S"), 45)
    except CheckFailed:
        external=explicit_github_outage(texts())
        proof=Path(OUT,"updater-native-probe.txt")
        if not external or not proof.is_file() or "NATIVE_UPDATER_ASSERTIONS_PASSED" not in proof.read_text():
            raise
        screenshot("updater-external-unavailable")
        print("GitHub runner external unavailable (actual signed parser independently verified):",external)
    tap("Experimental updates")
    alive(PACKAGE)
    screenshot("11-updates")
    shell("cmd uimode night yes")
    time.sleep(3)
    see("Experimental updates")
    screenshot("11-updates-dark")
    assert_neutral_updater_panel()
    shell("cmd uimode night no")
    time.sleep(3)
    back()
    see("Manage your speed tests")
    # Test actual grouped settings in dark large-font, and restore the original font.
    previous_scale = shell("settings get system font_scale").strip()
    try:
        shell("cmd uimode night yes; settings put system font_scale 1.3")
        time.sleep(5)
        see("Manage your speed tests")
        see("Automation")
        screenshot("settings-grouped-dark-large-font")
        tap("Automation")
        see("Choose the server")
        screenshot("automation-dark-large-font")
        back()
    finally:
        shell(("settings delete system font_scale" if previous_scale == "null" else
            f"settings put system font_scale {previous_scale}") + "; cmd uimode night no")
        time.sleep(4)
    # Inspect real server-map chrome in dark mode; Android's location request
    # remains optional, so dismiss it on this disposable emulator.
    shell("cmd uimode night yes")
    time.sleep(3)
    tap("Settings", last=True)
    for _ in range(5):
        if "Server map" in wait_for("settings accessibility tree available", texts, 15):
            break
        swipe()
    tap("Server map")
    def map_or_permission():
        visible = texts()
        denial = next((label for label in visible if label.lower().replace("’", "'") == "don't allow"), None)
        return denial or ("map" if "Mauritius test servers" in visible else None)
    outcome = wait_for("actual server map or optional Android location dialog", map_or_permission, 30)
    if outcome != "map":
        tap(outcome)
    see("Mauritius test servers", 30)
    screenshot("server-map-dark")
    back()
    shell("cmd uimode night no")
    time.sleep(3)
    tap("Quality", last=True)
    time.sleep(3)
    # Run the real bounded ordinary TCP/HTTPS test (no opt-in real video probe).
    # The complete test logs backend selection even when individual sites fail.
    pid = alive(PACKAGE).strip()
    adb("logcat", "-c")
    tap("Run network test")
    def quality_native():
        lines = adb("logcat", "--pid=" + pid, "-d", "-s", "SpeedTester-QUALITY:D", "*:S")
        return "TCP summary engine: rust" in lines and "HTTPS score engine: rust" in lines
    wait_for("completed quality measurement uses Rust TCP and HTTPS score", quality_native, 100)
    see("Run network test", 20)
    wait_for("actual Quality session admission and completed teardown", lambda:
        all(marker in adb("logcat", "-d", "-s", "SpeedTester-UPDATE-GUARD:D", "*:S") for marker in ("BEGIN quality", "END quality")), 20)
    ok("actual network quality probe used both Rust kernels in shrunk release")
    screenshot("12-quality")
    shell("cmd uimode night yes")
    time.sleep(3)
    see("Connection score")
    screenshot("quality-dark")
    shell("cmd uimode night no")
    time.sleep(3)
    tap("Wi-Fi", last=True)
    # The real page computes numeric survey ratings even with zero scanned APs.
    # No permission or location state is modified for this gate.
    wait_for("Wi-Fi page used Rust spectral survey", lambda: "spectral survey engine: rust" in
        adb("logcat", "-d", "-s", "SpeedTester-WIFI:D", "*:S"), 30)
    screenshot("13-wifi")
    tap("Speed", last=True)
    shell("cmd uimode night yes")
    time.sleep(3)
    screenshot("14-dark")
    shell("cmd uimode night no")
    time.sleep(2)


def explicit_github_outage(labels):
    return next((label for label in labels if
        re.fullmatch(r"GitHub is limiting update checks from this network \(HTTP (?:403|429)\)\. Try again in about an hour\.", label)
        or label == "Failed to connect to api.github.com/127.0.0.2:443"), None)


def assert_neutral_updater_panel():
    titles={"Check for updates","Checking for updates","You're up to date","New update available",
            "Downloading update","Ready to install","Installation permission needed","Update needs attention"}
    def visible_titles():
        shell("rm -f /sdcard/updater-panel.xml; uiautomator dump /sdcard/updater-panel.xml")
        root=ET.fromstring(shell("cat /sdcard/updater-panel.xml"))
        return [n for n in root.iter("node") if n.get("text","") in titles]
    candidates=visible_titles()
    # The Experimental switch may have scrolled the status card out of view.
    # Bring the original card back into the viewport, never accept a global fill.
    for _ in range(3):
        if candidates: break
        frame=adb("exec-out","screencap",binary=True)
        width,height=struct.unpack_from("<II",frame)
        adb("shell","input","swipe",str(width//2),str(height//3),
            str(width//2),str(height*3//4),"300")
        time.sleep(1)
        candidates=visible_titles()
    data=adb("exec-out","screencap",binary=True);w,h=struct.unpack_from("<II",data);raw=data[-w*h*4:]
    for node in candidates:
        a,b,c,d=map(int,re.findall(r"\d+",node.get("bounds","")))
        if not (0<=a<c<=w and 0<=b<d<=h): continue
        count=sum(raw[(y*w+x)*4:(y*w+x)*4+3]==bytes((37,37,37))
                  for y in range(b,d) for x in range(a,c))
        if count >= (c-a)*(d-b)*.20:
            print(f"Actual updater panel neutral #252525: {node.get('text')} {count} pixels")
            return
    raise CheckFailed("Actual dark updater status panel is not the neutral host raised surface")


def platform_rgb(role, mode):
    value = shell(f"cmd overlay lookup android android:color/system_{role}_{mode}")
    match = re.fullmatch(r"(?:@[0-9]{1,10} -> )?(?:#|0x)([0-9a-fA-F]{6}|[0-9a-fA-F]{8})", value.strip())
    if not match:
        raise CheckFailed(f"Android system role unavailable: {role}/{mode}: {value}")
    rgb = match.group(1)
    if len(rgb) == 8 and rgb[:2].lower() != "ff":
        raise CheckFailed(f"Non-opaque Android role {role}: {value}")
    return tuple(bytes.fromhex(rgb[-6:]))


def system_palettes():
    """The real signed app renders actual live Android color/selected roles on neutral dark surfaces."""
    if sdk() < 34:
        raise CheckFailed("System adaptive palette fixture requires the configured API34+ emulator")
    original = shell("settings get secure theme_customization_overlay_packages").strip()
    tap("Settings", last=True)
    see("Manage your speed tests")
    def capture(mode, seed, previous, label):
        payload = json.dumps({"android.theme.customization.system_palette": seed,
                              "android.theme.customization.theme_style": "TONAL_SPOT"})
        shell("settings put secure theme_customization_overlay_packages " + shlex.quote(payload))
        # The AOSP overlay applies asynchronously; don't photograph a stale
        # previous seed while the settings write has just returned.
        time.sleep(5)
        def actual():
            primary = platform_rgb("primary", mode)
            selected = platform_rgb("secondary_container", mode)
            if previous and (primary == previous[0] or selected == previous[1]):
                return None
            data = adb("exec-out", "screencap", binary=True)
            w,h = struct.unpack_from("<II", data)
            raw = data[-w*h*4:]
            colors = collections.Counter(zip(raw[0::4], raw[1::4], raw[2::4]))
            if colors[primary] < 20 or colors[selected] < 50:
                return None
            if mode == "dark" and colors[(16,16,16)] < w*h*.02:
                return None
            return primary,selected
        result = wait_for(f"actual {mode} {seed} Android roles painted in signed SpeedTester", actual, 50)
        screenshot(label)
        print(f"Actual SpeedTester {mode}: primary={result[0]} selected={result[1]}")
        return result
    try:
        shell("cmd uimode night yes")
        dark_a = capture("dark", "006E3C", None, "system-dark-a")
        capture("dark", "B3261E", dark_a, "system-dark-b")
        shell("cmd uimode night no")
        light_b = capture("light", "B3261E", None, "system-light-b")
        capture("light", "006E3C", light_b, "system-light-a")
        tap("Automation")
        see("Choose the server")
        back()
        # Actual user navigation remains admitted; only no work and no UI can
        # report idle. This is the same lock queried by the updater's lease.
        adb("logcat", "-c")
        shell("input keyevent HOME")
        wait_for("real foreground departure leaves production update guard idle", lambda:
            "END foreground pending=0 idle=true" in adb("logcat", "-d", "-s", "SpeedTester-UPDATE-GUARD:D", "*:S"), 30)
        launch(PACKAGE, ".MainActivity")
        wait_for("real foreground interaction blocks idle update", lambda:
            "BEGIN foreground" in adb("logcat", "-d", "-s", "SpeedTester-UPDATE-GUARD:D", "*:S"), 20)
        tap("Speed", last=True)
        where(START)
    finally:
        if original == "null":
            shell("settings delete secure theme_customization_overlay_packages")
        else:
            shell("settings put secure theme_customization_overlay_packages " + shlex.quote(original))
        shell("cmd uimode night no")
        time.sleep(2)


def stable_baseline():
    """Measure the verified stable build on this emulator before installing the Rust candidate."""
    stable = os.environ.get("STABLE_APK")
    if not stable:
        print("No optional stable APK supplied for local run", flush=True)
        return
    install(stable, PACKAGE)
    shell(f"am start -W -n {PACKAGE}/.MainActivity")
    where(START)
    baseline(PACKAGE, PACKAGE + "/.MainActivity", Path(OUT, "stable"))
    where(START)
    ok("published stable APK started successfully on the same emulator")


if __name__ == "__main__":
    subprocess.check_call([sys.executable, ".github/scripts/test_reliability.py"])
    subprocess.check_call([sys.executable, ".github/scripts/test_verify_rust_apk.py"])
    subprocess.check_call([sys.executable, ".github/scripts/test_updater_external_gate.py"])
    run(PACKAGE, [stable_baseline, starts, vibrates, stops, measures, measures_saved_history, tile, locked_tile, asks, arne_manual_consent, pages, system_palettes]
        if os.environ.get("STABLE_APK") else [starts, vibrates, stops, measures, measures_saved_history, tile, locked_tile, asks, arne_manual_consent, pages, system_palettes])
    ui_variant(PACKAGE, OUT, "Quit")
    quit_point = tap_target(PACKAGE, "Quit")
    _, x, y = where(START)
    shell(f"input tap {x} {y}")
    wait_for("test running before Quit", awake, 10)
    quit_app(PACKAGE, OUT, point=quit_point, wake_check=True)
