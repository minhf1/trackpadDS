"""Build and run isolated TrackpadDS tests on one Android target."""

import argparse
from contextlib import ExitStack
import json
import os
from pathlib import Path
import re
import shlex
import shutil
import subprocess
import tempfile


ROOT = Path(__file__).resolve().parents[1]
APP = "com.example.ayn_thor_bottom_screen_power_tool.automation"
TEST = f"{APP}.test"
SOURCE = "com.minxf1.ayn_thor_bottom_screen_power_tool"
RUNNER = f"{TEST}/androidx.test.runner.AndroidJUnitRunner"
FIXTURE_PREFIX = "com.trackpadds.swapfixture"
FIXTURES = (f"{FIXTURE_PREFIX}.alpha", f"{FIXTURE_PREFIX}.beta", f"{FIXTURE_PREFIX}.background")
FIXTURE_MANIFEST = """<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="{package}">
    <uses-sdk android:minSdkVersion="33" android:targetSdkVersion="33" />
    <application android:label="Swap fixture" android:hasCode="false" android:allowBackup="false">
        <activity
            android:name="android.app.Activity"
            android:exported="true"
            android:resizeableActivity="true"
            android:taskAffinity="{package}.task"
            android:theme="@android:style/Theme.Material.NoActionBar.Fullscreen">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
    </application>
</manifest>
"""
SUPPORT_CLASSES = ("LayoutMigrationTests", "CursorDecoderTests", "CursorLibraryTests", "CursorEditorTests", "CursorOverlayTests")


class RunError(Exception):
    pass


def run(command, log, *, expected=None, timeout=30, env=None, private=False):
    description = "accessibility settings" if private else subprocess.list2cmdline(command)
    print(f"\n> {description}", file=log, flush=True)
    try:
        result = subprocess.run(
            command, cwd=ROOT, env=env, stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT, timeout=timeout, encoding="utf-8", errors="replace",
        )
    except subprocess.TimeoutExpired:
        raise RunError(f"{description} timed out after {timeout} seconds") from None
    if not private:
        print(result.stdout, file=log, flush=True)
    if result.returncode or (expected and expected not in result.stdout):
        return_details = f"exit {result.returncode}" if result.returncode else f"missing {expected!r}"
        raise RunError(f"{description} failed ({return_details})")
    return result.stdout.strip()


def find_adb():
    on_path = shutil.which("adb")
    if on_path:
        return on_path
    for root in sdk_roots():
        path = root / "platform-tools" / ("adb.exe" if os.name == "nt" else "adb")
        if path.is_file():
            return str(path)
    raise RunError("adb not found on PATH or in the configured Android SDK")


def sdk_roots():
    roots = [os.environ.get(key) for key in ("ANDROID_HOME", "ANDROID_SDK_ROOT")]
    properties = ROOT / "local.properties"
    if properties.is_file():
        match = re.search(r"^sdk\.dir\s*=\s*(.+)$", properties.read_text(encoding="utf-8"), re.M)
        if match:
            roots.append(re.sub(r"\\([\\ :])", r"\1", match[1].strip()))
    return [Path(root) for root in roots if root]


def java_env():
    env = os.environ.copy()
    if os.name == "nt" and not env.get("JAVA_HOME"):
        jbr = Path(env.get("ProgramFiles", r"C:\Program Files")) / "Android" / "Android Studio" / "jbr"
        if (jbr / "bin" / "java.exe").is_file():
            env["JAVA_HOME"] = str(jbr)
    return env


def build_fixtures(log):
    """Build three disposable plain launcher APKs (no HOME filter) from a generic manifest. No network, Gradle or device access."""
    windows = os.name == "nt"
    sdk = next((root for root in sdk_roots() if (root / "build-tools").is_dir()), None)
    if not sdk:
        raise RunError("Android SDK with build-tools not found (set ANDROID_HOME or local.properties)")
    android_jar = sdk / "platforms" / "android-36" / "android.jar"
    if not android_jar.is_file():
        raise RunError("Missing platforms/android-36/android.jar in the Android SDK")

    def version(path):
        return tuple(int(part) if part.isdecimal() else 0 for part in re.split(r"[.\-]", path.name))

    def tool(folder, name, suffix):
        return folder / (name + (suffix if windows else ""))

    candidates = sorted(
        (tools for tools in (sdk / "build-tools").iterdir()
         if tool(tools, "aapt2", ".exe").is_file() and tool(tools, "apksigner", ".bat").is_file()
         and tool(tools, "zipalign", ".exe").is_file()),
        key=version,
    )
    if not candidates:
        raise RunError("No SDK build-tools directory has aapt2, zipalign and apksigner")
    tools = candidates[-1]
    aapt2, zipalign, apksigner = (
        str(tool(tools, "aapt2", ".exe")), str(tool(tools, "zipalign", ".exe")), str(tool(tools, "apksigner", ".bat")))
    keystore = Path(os.environ.get("ANDROID_USER_HOME") or Path.home() / ".android") / "debug.keystore"
    if not keystore.is_file():
        raise RunError("Android debug keystore not found. Build any debug app once to create it")
    env = java_env()
    output = ROOT / "app" / "build" / "automation" / "swap-fixtures"
    output.mkdir(parents=True, exist_ok=True)
    apks = []
    for package in FIXTURES:
        folder = output / package.rsplit(".", 1)[1]
        folder.mkdir(parents=True, exist_ok=True)
        manifest = folder / "AndroidManifest.xml"
        manifest.write_text(FIXTURE_MANIFEST.format(package=package), encoding="utf-8")
        unsigned, aligned, signed = (folder / name for name in ("unsigned.apk", "aligned.apk", "fixture.apk"))
        run([aapt2, "link", "-I", str(android_jar), "--manifest", str(manifest),
             "--min-sdk-version", "33", "--target-sdk-version", "33", "-o", str(unsigned)], log, env=env)
        run([zipalign, "-f", "4", str(unsigned), str(aligned)], log, env=env)
        run([apksigner, "sign", "--ks", str(keystore), "--ks-pass", "pass:android", "--key-pass", "pass:android",
             "--ks-key-alias", "androiddebugkey", "--out", str(signed), str(aligned)], log, env=env, timeout=120)
        run([aapt2, "dump", "packagename", str(signed)], log, expected=package, env=env)
        apks.append(str(signed))
    return apks


def check_fixtures_absent(shell, user):
    installed = shell("pm", "list", "packages", "-u", "--user", user, FIXTURE_PREFIX).splitlines()
    for package in FIXTURES:
        if f"package:{package}" in installed:
            raise RunError(f"Swap fixture {package} already exists on the target")


def select_target(adb, args):
    inventory = {}
    for line in adb("devices").splitlines()[1:]:
        fields = line.split()
        if len(fields) >= 2:
            inventory[fields[0]] = fields[1]

    def shell(serial, *command):
        return adb("-s", serial, "shell", shlex.join(command))

    if args.serial and inventory.get(args.serial) != "device":
        raise RunError(f"Target {args.serial} is missing or not authorized and online")

    targets = []
    for serial, state in inventory.items():
        if state != "device" or (args.serial and serial != args.serial):
            continue
        emulator = shell(serial, "getprop", "ro.kernel.qemu") == "1"
        if args.profile == "emulator":
            if emulator and shell(serial, "getprop", "ro.build.version.sdk") == "33":
                targets.append(serial)
        elif not emulator and "thor" in shell(serial, "getprop", "ro.product.model").lower():
            targets.append(serial)
    if len(targets) != 1:
        matched = ", ".join(targets) or "none"
        raise RunError(f"Expected one matching {args.profile} target, found {matched}. Use --serial to resolve ambiguity.")
    return targets[0]


def check_target(shell):
    user = shell("am", "get-current-user")
    if not user.isdecimal():
        raise RunError("Could not identify the active Android user")
    users = re.findall(r"UserInfo\{(\d+):", shell("pm", "list", "users"))
    if users != [user]:
        raise RunError("Isolated installs require a single Android user")
    policy = shell("dumpsys", "window", "policy")
    delegate_policy = policy.partition("KeyguardServiceDelegate")[2]
    if (not re.search(r"^\s*(?:showing|mIsShowing|mShowingLockscreen)=false\b", delegate_policy or policy, re.M)
            or re.search(r"^\s*(?:showing|mIsShowing|mShowingLockscreen|mDreamingLockscreen|mInputRestricted)=true\b",
                         delegate_policy or policy, re.M)):
        raise RunError("Unlock the target before running tests")
    if "mWakefulness=Awake" not in shell("dumpsys", "power"):
        raise RunError("Turn on the target screen before running tests")
    # Filter on the device so the log records only this app's package names (APP is a prefix of TEST).
    installed = shell("pm", "list", "packages", "-u", "--user", user, APP).splitlines()
    for package in (APP, TEST):
        if f"package:{package}" in installed:
            raise RunError(f"Isolated package {package} already exists on the target")
    return user


def build(log):
    env = java_env()
    wrapper = ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew")
    command = [str(wrapper)] if os.name == "nt" else ["sh", str(wrapper)]
    run(command + [
        "-PisolatedTests=true", ":app:testDebugUnitTest", ":app:assembleDebug",
        ":app:assembleDebugAndroidTest",
    ], log, env=env, timeout=900)


def apk(output_dir, package):
    folder = ROOT / "app" / "build" / "automation" / "outputs" / "apk" / output_dir
    metadata = json.loads((folder / "output-metadata.json").read_text(encoding="utf-8"))
    if metadata["applicationId"] != package or len(metadata["elements"]) != 1:
        raise RunError(f"Expected a single APK for {package}")
    path = folder / metadata["elements"][0]["outputFile"]
    if not path.is_file():
        raise RunError(f"Missing APK {path}")
    return str(path)


def setting(shell, user, action, key, *value):
    return shell("settings", "--user", user, action, "secure", key, *value, private=True)


def restore_setting(shell, user, key, value):
    if value == "null":
        setting(shell, user, "delete", key)
    else:
        setting(shell, user, "put", key, value)
    if setting(shell, user, "get", key) != value:
        raise RunError(f"Could not restore {key}")


def set_rotation(shell, command, mode):
    shell(*command, *mode)
    if shell(*command).split() != mode:
        raise RunError(f"Could not set rotation for display {command[-1]}")


def prepare_emulator(shell, user, register):
    display_dump = shell("dumpsys", "window", "displays")
    displays = set(re.findall(r"^\s*Display:\s+mDisplayId=(\d+)\b", display_dump, re.M))
    if len(displays) != 2 or "0" not in displays:
        raise RunError("The Thor emulator profile requires exactly two active displays")
    for display in sorted(displays):
        command = ("wm", "user-rotation", "-d", display)
        previous = shell(*command).split()
        if previous != ["free"] and previous not in [["lock", str(n)] for n in range(4)]:
            raise RunError(f"Could not snapshot rotation mode for emulator display {display}")
        register(f"Restore rotation for display {display}", set_rotation, shell, command, previous)
        if previous != ["lock", "1"]:
            set_rotation(shell, command, ["lock", "1"])

def preserve_accessibility(shell, user, register):
    for key in ("accessibility_enabled", "enabled_accessibility_services"):
        previous = setting(shell, user, "get", key)
        register(f"Restore {key}", restore_setting, shell, user, key, previous)


def instrument(shell, user, profile, mirror=False, endurance=0, cross_app_only=False, swap_only=False):
    test_class = "EmulatorTests" if profile == "emulator" else "PhysicalThorTests"
    required_classes = (test_class, *SUPPORT_CLASSES)
    if swap_only:
        required_classes = ("SwapDeviceTests",)
    elif cross_app_only:
        required_classes = ("CrossAppTouchTests",)
    elif profile == "emulator":
        required_classes += ("CrossAppTouchTests",)
    selection = ",".join(f"{SOURCE}.{name}" for name in required_classes)
    options = []
    if mirror:
        selection += f",{SOURCE}.PhysicalThorMirrorTests#mirrorCancelRetryForwardAndExit"
        options = ["-e", "mirror", "true"]
        print("Watch the upper Thor display. The test dismisses the first capture prompt. "
              "At the second prompt, manually approve full-screen recording within 120 seconds. "
              "This is the only approval needed; no other test starts capture.",
              flush=True)
    if endurance:
        options += ["-e", "enduranceSeconds", str(endurance)]
    if swap_only:
        options += ["-e", "fixtureA", FIXTURES[0], "-e", "fixtureB", FIXTURES[1],
                    "-e", "fixtureC", FIXTURES[2]]
    # The emulator suite adds lifecycle, lock and gesture-delivery tests, so allow more time.
    # The cursor classes add a few minutes on each profile.
    base_timeout = 300 if swap_only else 480 if mirror else 1080 if profile == "emulator" else 600
    output = shell(
        "am", "instrument", "--user", user, "-w", "-r",
        "-e", "profile", profile, "-e", "class", selection, *options, RUNNER,
        timeout=base_timeout + endurance,
    )
    # Parse each status block once: (status fields, status code).
    blocks = re.findall(r"((?:^INSTRUMENTATION_STATUS: [^\n]+\n)+)^INSTRUMENTATION_STATUS_CODE:\s*(-?\d+)$",
                        output, re.M)
    codes = [code for _, code in blocks]
    summary = re.search(r"^OK \(([1-9]\d*) tests?\)$", output, re.M)
    totals = set(re.findall(r"^INSTRUMENTATION_STATUS: numtests=([1-9]\d*)$", output, re.M))
    if (not summary or totals != {summary[1]} or codes.count("0") != int(summary[1])
            or codes.count("1") != int(summary[1])
            or any(code not in {"0", "1"} for code in codes)
            or not re.search(r"^INSTRUMENTATION_CODE: -1$", output, re.M)
            or re.search(r"^(?:INSTRUMENTATION_FAILED:|INSTRUMENTATION_RESULT: (?:shortMsg|longMsg)=)", output, re.M)):
        messages = [
            line.removeprefix("INSTRUMENTATION_STATUS: stack=").strip()
            for line in output.splitlines()
            if line.startswith("INSTRUMENTATION_STATUS: stack=")
        ]
        details = "\n" + "\n".join(messages) if messages else ""
        raise RunError(f"Instrumentation did not complete successfully with every test passing{details}")
    # Every started test must have finished with status 0.
    passed = []
    for block, code in blocks:
        if code != "0":
            continue
        cls = re.search(r"^INSTRUMENTATION_STATUS: class=(.+)$", block, re.M)
        name = re.search(r"^INSTRUMENTATION_STATUS: test=(.+)$", block, re.M)
        if cls and name:
            passed.append(f"{cls[1].strip().rsplit('.', 1)[-1]}#{name[1].strip()}")
    passed.sort()
    if len(passed) != int(summary[1]) or len(set(passed)) != len(passed):
        raise RunError(f"Expected {summary[1]} distinct passing tests, parsed {len(passed)}")
    per_class = {}
    for name in passed:
        per_class[name.split("#")[0]] = per_class.get(name.split("#")[0], 0) + 1
    for name in required_classes:
        if not per_class.get(name):
            raise RunError(f"No {name} test passed")
    unexpected = set(per_class) - {*required_classes, "PhysicalThorMirrorTests"}
    if unexpected:
        raise RunError(f"Unexpected test classes ran: {', '.join(sorted(unexpected))}")
    mirror_tests = [name for name in passed if name.startswith("PhysicalThorMirrorTests#")]
    if mirror and mirror_tests != ["PhysicalThorMirrorTests#mirrorCancelRetryForwardAndExit"]:
        raise RunError("Expected exactly one passing physical mirror test")
    if not mirror and mirror_tests:
        raise RunError("A physical mirror test ran without --mirror")
    if endurance and not any(name.endswith("#mirrorCancelRetryForwardAndExit") for name in passed):
        raise RunError("Endurance was requested but no mirror test passed")
    return int(summary[1]), per_class


def execute(adb, args, log):
    serial = select_target(adb, args)

    def target(*command, **options):
        return adb("-s", serial, *command, **options)

    def shell(*command, **options):
        return target("shell", shlex.join(command), **options)

    check_target(shell)
    print(f"Building isolated APKs for {args.profile} on {serial}", flush=True)
    build(log)
    if select_target(adb, args) != serial:
        raise RunError("Target selection changed during the build")
    user = check_target(shell)
    fixture_apks = []
    if args.swap_only:
        fixture_apks = build_fixtures(log)
        check_fixtures_absent(shell, user)
    errors = []
    with ExitStack() as cleanup:
        def register(label, action, *values, **options):
            def attempt():
                try:
                    action(*values, **options)
                except (RunError, OSError, subprocess.SubprocessError) as error:
                    errors.append(f"{label}: {error}")
                    print(errors[-1], file=log, flush=True)
            cleanup.callback(attempt)

        try:
            paths = (apk("debug", APP), apk("androidTest/debug", TEST))
            for package, path in zip((APP, TEST), paths):
                target("install", "-R", "-t", "--user", user, path, expected="Success", timeout=120)
                register(f"Uninstall {package}", target, "uninstall", package, expected="Success")
            shell("appops", "set", "--user", user, APP, "SYSTEM_ALERT_WINDOW", "allow")
            shell("pm", "grant", "--user", user, APP, "android.permission.POST_NOTIFICATIONS")
            for package, path in zip(FIXTURES, fixture_apks):
                target("install", "-R", "--user", user, path, expected="Success", timeout=120)
                register(f"Uninstall {package}", target, "uninstall", package, expected="Success")
            if args.profile == "emulator":
                prepare_emulator(shell, user, register)
            if args.profile == "emulator" or args.mirror or args.swap_only:
                preserve_accessibility(shell, user, register)
            result = instrument(shell, user, args.profile, args.mirror, args.endurance_seconds,
                                args.cross_app_only, args.swap_only)
        except (RunError, OSError, ValueError, subprocess.SubprocessError) as error:
            errors.append(str(error))
    if errors:
        raise RunError(" | ".join(errors))
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("profile", choices=("emulator", "device"))
    parser.add_argument("--serial", help="Target serial from adb devices")
    parser.add_argument("--mirror", action="store_true", help="Include the Thor mirror test with manual capture consent")
    parser.add_argument("--cross-app-only", action="store_true", help="Run only the cross-app touch instrumentation test")
    parser.add_argument("--swap-only", action="store_true",
                        help="Run only SwapDeviceTests with three disposable launcher fixtures (no recording)")
    parser.add_argument(
        "--endurance-seconds", type=int, default=0, metavar="N",
        help="Keep refreshing and PixelCopy-checking the mirror for N extra seconds (emulator, or device --mirror)",
    )
    args = parser.parse_args()
    if args.swap_only and (args.mirror or args.cross_app_only or args.endurance_seconds):
        parser.error("--swap-only cannot be combined with --mirror, --cross-app-only or endurance")
    if args.cross_app_only and (args.profile != "emulator" or args.endurance_seconds):
        parser.error("--cross-app-only requires the emulator profile and cannot be combined with endurance")
    if args.mirror and args.profile != "device":
        parser.error("--mirror applies only to the device profile")
    if not 0 <= args.endurance_seconds <= 3600:
        parser.error("--endurance-seconds must be between 0 and 3600")
    if args.endurance_seconds and args.profile == "device" and not args.mirror:
        parser.error("--endurance-seconds on a device needs --mirror, which carries the single capture approval")
    with tempfile.NamedTemporaryFile(
        mode="w", encoding="utf-8", prefix=f"trackpadds-{args.profile}-", suffix=".log", delete=False,
    ) as log:
        path = Path(log.name)
        try:
            adb_path = find_adb()
            count, per_class = execute(lambda *command, **options: run([adb_path, *command], log, **options), args, log)
        except (RunError, OSError, ValueError, subprocess.SubprocessError, KeyboardInterrupt) as error:
            print(f"FAIL {args.profile} - {error or 'Interrupted'}\nLog: {path}")
            return 1
    path.unlink()
    for name, total in sorted(per_class.items()):
        print(f"  ok {name}: {total}")
    endurance = f", {args.endurance_seconds}s mirror endurance" if args.endurance_seconds else ""
    print(f"PASS {args.profile} - unit tests and {count} instrumentation tests{endurance}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
