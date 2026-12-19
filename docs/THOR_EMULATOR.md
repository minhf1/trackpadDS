# AYN Thor emulator reference

Use Android 13 (API 33) for product behavior. Keep newer Android images for compatibility checks. [AYN's product listing](https://www.ayntec.com/products/ayn-thor) identifies Android 13, two touch AMOLED screens and the Snapdragon 865 Lite / 8 Gen 2 higher variants. [Hands-on screen measurements](https://techtactician.com/ayn-thor-hands-on-impressions-and-tests/) report up to 120 Hz on the 6-inch top and 60 Hz on the 3.92-inch bottom. [Community firmware measurements](https://github.com/stormpanda/better-dual-screen-assistant/blob/main/docs/devices/AYN_THOR.md) supply rotation, logical density and bounds. Treat density and system insets as a firmware profile that users can change.

| Property | Upper | Lower |
| --- | --- | --- |
| Natural geometry used by Android | 1080 × 1920 | 1080 × 1240 |
| Current landscape pixels | 1920 × 1080 | 1240 × 1080 |
| App bounds with gesture navigation | 1920 × 1025 | 1240 × 1025 |
| Android density and rotation | 369 dpi, ROTATION_90 | 369 dpi, ROTATION_90 |

Use a dedicated x86_64 emulator with 4 GB guest memory and two independent displays. A single tall display cannot test routing. Verify display IDs with `adb -s SERIAL shell dumpsys window displays` each time you connect. Use hardware for firmware, input drivers, lid behavior, haptics, performance and panel timing.

## Automated regression runs

Run from the repo root with Python 3.10+, the Android SDK and a JDK suitable for Gradle. On Windows the runner can use Android Studio's bundled JDK. Use a disposable Thor emulator with both displays configured as below. Keep it free of private content because the mirror test accepts the Android 13 screen capture prompt. The physical target must be an awake, unlocked AYN Thor with both screens on.

```powershell
python tools/device_tests.py emulator
python tools/device_tests.py device
python tools/device_tests.py device --mirror
```

Use `--serial SERIAL` to select among matching targets from `adb devices`. Each run checks the target, runs host tests, builds isolated APKs under `app/build/automation`, installs them and removes them after instrumentation. Existing automation packages or multiple Android users block the run. On failure, inspect the printed log path. If a run is interrupted during installation, verify package ownership before removing leftovers.

Both profiles exercise layout, stop/restart, click-through, cursor movement, blackout recovery and backup validation. The physical profile adds display routing. Its default run does not enable accessibility or request capture.

Run `python tools/device_tests.py emulator --cross-app-only` to isolate overlap and touch routing. The emulator taps a receiver running under a separate app UID, then checks the same locations with the overlays removed. The suite also checks that an interactive button on a pad wins the tap and that removing the button exposes the pad again. These tests run in the full emulator profile too.

If the overlap priority check fails, look for `Recent overlap events` in the runner's saved failure log. For a longer trace after either outcome, run `adb -s <emulator-serial> logcat -d -s OverlapTrace:I`. Each command lists the button and pad bounds, visibility, alpha and app-requested window touchability. The trace includes touch recipients, the first move per view, click callbacks, preference changes and the first pad cursor movement per gesture. A missing touch means no instrumented overlay reported it. Only the separate receiver test confirms delivery to another app.

### Screen swap tests

```powershell
python tools/device_tests.py emulator --swap-only
python tools/device_tests.py device --swap-only
```

The run builds and installs three disposable launcher fixtures with no HOME filter, so no defaults change. It temporarily enables the isolated accessibility service, swaps the fixtures between displays and back, and checks that preflight rejection launches nothing. It also checks that a failed second launch restores the original placement, and that a protected app left on top reports failure without a recovery launch. It never starts capture, refuses to launch anything except the fixtures, and removes the fixtures and restores accessibility settings afterward. Only the root bridge is fake; root consent and system focus settings stay untouched.

Focus regression tests start a fixture on each display and move it across and back. An independent read of `dumpsys input` (`FocusedDisplayId`) must show the expected display, stable for about a second. `FOCUS_FAILED` never passes. `FOCUS_UNVERIFIED` passes only when that read confirms the display. The tests never write the focus lock setting. An explicit `FOCUS_LOCKED` result ends the focus check after the placement check.

Root dispatch is covered only by a fake in-process bridge that runs the production `SwapDispatch` in opt-in mode. The real helper, root and settings are never touched, and no personal apps or synthetic taps are used. Use an otherwise idle target.

### One recording approval on the Thor

Use `device --mirror` for all ordinary physical checks plus mirror coverage. End any active recording and keep private content off the display. The runner temporarily adds the isolated gesture service and restores the previous accessibility settings during cleanup. Keep USB connected until it finishes.

1. Let the test dismiss the first TrackPadDS recording prompt. It checks that denial preserves the overlay state.
2. On the second prompt, tap **Start now** within two minutes. Leave the app in front until the run ends. The test never presses the physical approval button.
3. The test samples the lower mirror surface with PixelCopy while the upper app shows red, green and blue in sequence. It checks crop selection, placement, mapped taps and swipes, Cancel and Fit to screen. It also checks two live regions with separate colors and touch targets, moves a region, removes it and resets the layout. Then it forwards a tap to expand Buttons, exits mirror mode and checks that the virtual display disappears and both pads return.

The emulator runs this flow with automatic consent. The color samples detect a stalled image during the check without saving frames. They do not measure panel refresh rate or rule out later freezes. Re-entry after a completed exit is a separate capture session.

### Longer refresh checks

Add `--endurance-seconds N` to the emulator or physical mirror command to keep sampling for up to 3,600 seconds in the same approved session. For example, `python tools/device_tests.py device --mirror --endurance-seconds 20` adds 20 seconds of color changes. Keep the upper app visible and avoid touching either display during sampling. Look for the `TrackpadDSEndurance` logcat tag for the sample count and worst observed delay. The sample count includes test overhead and does not measure display FPS.

Both profiles include upgrade and restore tests, both finger lift orders, return-to-origin behavior, always-swipe, auto-click cancellation and blackout combinations. The emulator also records delivered gestures in a temporary test window, cycles sleep and wake, checks accessibility removal, re-enters mirror mode and stops the service during capture. These extra interactions require a dedicated emulator. The physical profile leaves power controls alone.

## Configure a dedicated emulator

Create an Android 13 AOSP x86_64 AVD with the default API 33 system image. Stop the emulator and set the following values in the AVD's `config.ini`, preserving its SDK paths.

```ini
hw.lcd.width=1080
hw.lcd.height=1920
hw.lcd.density=369
hw.initialOrientation=landscape
hw.display1.width=1240
hw.display1.height=1080
hw.display1.density=369
hw.display1.flag=1739
hw.cpu.ncore=4
hw.ramSize=4096
hw.mainKeys=no
```

Launch the AVD with a cold boot. Use `adb devices` to identify its serial and `adb -s SERIAL shell dumpsys window displays` to identify the lower display. Replace `SERIAL` and `LOWER_ID` below. Run these setup commands only on the dedicated emulator.

```text
adb -s SERIAL shell wm size 1080x1240 -d LOWER_ID
adb -s SERIAL shell cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.gestural
adb -s SERIAL shell wm user-rotation -d 0 lock 1
adb -s SERIAL shell wm user-rotation -d LOWER_ID lock 1
adb -s SERIAL shell dumpsys window displays
python tools/device_tests.py emulator --serial SERIAL
```

Confirm that both displays match the table before testing. Recheck rotation if navigation settings change.
