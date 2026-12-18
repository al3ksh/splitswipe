# SplitSwipe

**Two gestures in one swipe on your Samsung home screen.** Swipe down near the top to pull down notifications, swipe down near the bottom to open Finder, just like on an iPhone. No root needed.

<p align="center">
  <img src="docs/how-it-works.svg" height="400" alt="How SplitSwipe works: swipe down in the top 70% opens notifications, in the bottom 30% opens Finder">
  &nbsp;&nbsp;&nbsp;
  <img src="docs/app.png" height="400" alt="SplitSwipe app: status, Start/Stop, gesture zone slider, auto start">
</p>

## What it does

On One UI, swiping down on the home screen can open **either** the notification panel **or** Finder (search), never both. SplitSwipe splits the screen into two zones:

| Where your downward swipe starts | What opens |
|---|---|
| top **70%** of the screen | notification panel |
| bottom **30%** of the screen | Finder |

Your thumb naturally lands low on a big phone, so search is always one short swipe away, while notifications stay where you expect them.

## Features

- **Split swipe-down** on the home screen: notifications on top, Finder at the bottom.
- **Adjustable split**: drag a slider in the app (70/30 by default).
- **Quick Settings tile** to turn it on or off in one tap.
- **Auto start**: comes back by itself after Shizuku restarts or the phone reboots.
- **Native feel**: Finder opens through the launcher itself, and the top swipe never flashes Finder first.
- **Lightweight**: practically zero CPU while idle, no background service, no wakelocks.
- **No root**: runs through [Shizuku](https://shizuku.rikka.app/).

## Quick start

1. Install [Shizuku](https://shizuku.rikka.app/) and Good Lock → Home Up, and turn on **Finder access** in Home Up.
2. Build and install this app (see [Setup](#setup-step-by-step)).
3. Start Shizuku, open SplitSwipe, grant permission and tap **Start**.
4. Turn on **Auto start** and add the **SplitSwipe** tile to Quick Settings.

> Tested on a Galaxy S26 Ultra with One UI 9.5. Other Samsung models may need a small tweak, see [Limitations](#limitations-and-known-issues).

---

## Contents
1. [How it works (and why)](#how-it-works-and-why)
2. [Requirements](#requirements)
3. [Setup, step by step](#setup-step-by-step)
4. [Day-to-day use](#day-to-day-use)
5. [What has been tested](#what-has-been-tested)
6. [Limitations and known issues](#limitations-and-known-issues)
7. [Repository layout](#repository-layout)

---

## How it works (and why)

### The problem
One UI lets the home-screen swipe-down open **either** the notification panel **or** Finder, but not both depending on where you swipe. The launcher has no such option, and a normal app cannot intercept touches on the home screen.

### The solution
The launcher is set to **Finder** (Home Up → Finder access). The `splitswipe.sh` script, running with ADB (`shell`) privileges, does the rest:

1. **Reads raw touch input** from the touchscreen (`getevent` on `/dev/input/event8`). It only reads; it never blocks input.
2. **When a finger starts in the top area and moves ~14 px down** (fast, more down than sideways), the script decides it is a notifications swipe.
3. **Cancels the gesture for the launcher.** Through a virtual touch device (`uinput`) it places a "palm" touch (`MT_TOOL_PALM`) at the same spot. The system treats it as a new device and sends the launcher `ACTION_CANCEL` **before** the launcher starts its Finder animation.
4. **Opens the panel** with `cmd statusbar expand-notifications`.
5. Swipes from the bottom area are left alone, so the launcher opens Finder as usual.

### How the script knows you are on the home screen
Without this, the panel would open inside every app. The script tracks two things:
- **window focus** (logcat `input_focus`): launcher, notification shade, or something else;
- **launcher view state** (`dumpsys activity com.sec.android.app.launcher`): whether the home screen is visible, as opposed to the app drawer or Finder.

The state is refreshed in short bursts after each finger lift and each focus change, not in a constant loop, so the script uses practically no CPU while idle. The home screen already counts as visible during the "return" animation (for example, when Finder is closing), so a quick swipe right after closing something still works.

### Why an app and Shizuku
The script has to run as the `shell` user, because only that user can use `getevent`, `uinput`, `dumpsys` and `cmd statusbar`. Without root, the only way to get it is ADB. [Shizuku](https://shizuku.rikka.app/) runs a server with ADB privileges on the phone, and SplitSwipe uses it to:
- copy the script (bundled in the APK assets) to `/data/local/tmp/splitswipe.sh`, applying the split from the slider;
- start it as a detached process (`setsid`), so it keeps running after the app is closed;
- stop it (`splitswipe.sh stop`);
- show its state on a **Quick Settings tile**;
- restart the script automatically when Shizuku becomes available again (after a phone reboot or a Shizuku restart), if **Auto start** is enabled. A periodic JobService (watchdog) helps with this.

### Why it can't survive everything
Processes started over ADB (including Shizuku and this script) live in the `adbd` service's process group. When `adbd` stops (debugging disabled, phone rebooted), the system kills all of them. Without root there is no way to move them out of that group. That is why Shizuku has to be started again after a reboot (see below).

---

## Requirements
- A Samsung phone with One UI. Tested on a **Galaxy S26 Ultra (SM-S948B), Android 17, One UI 9.5**. For other models, see [Limitations](#limitations-and-known-issues).
- **Good Lock → Home Up** with **Finder access** enabled (home-screen swipe down = Finder).
- [Shizuku](https://shizuku.rikka.app/) (tested with 13.6.0).
- **Developer options** and **USB debugging** enabled.
- To build: JDK 17+ and the Android SDK (for example from Android Studio).

---

## Setup, step by step

### 1. Build and install the app
```bash
git clone https://github.com/al3ksh/splitswipe.git
cd splitswipe
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```
Or open the project in Android Studio and click Run.

### 2. Configure the launcher
Good Lock → Home Up → **Finder access**: on. Swiping down on the home screen should now open Finder. SplitSwipe adds the notification panel on top of that.

### 3. Start Shizuku
Use one of two ways:
- **From a computer (easiest the first time):** connect the phone by USB and run the command shown in the Shizuku app ("Start via adb").
- **Without a computer:** in Shizuku, open *Start via Wireless debugging* → **Pairing**. Then go to Developer options → Wireless debugging → *Pair device with pairing code* and enter the code in the Shizuku notification. Finally, tap **Start** in Shizuku. You only pair once.

### 4. Configure SplitSwipe
1. Open SplitSwipe and grant the Shizuku permission when asked.
2. Tap **Start**. The status changes to running.
3. Enable **Auto start**.
4. Optional: adjust the split with the slider (70/30 by default).
5. Add the **SplitSwipe** tile to Quick Settings (edit tiles).

---

## Day-to-day use

| Situation | What to do |
|---|---|
| Normal use | Nothing. It runs in the background. |
| Unplugging the USB cable | Nothing. It keeps working (tested). |
| Turning the gesture on or off | SplitSwipe tile |
| After a phone reboot | Turn on *Wireless debugging*, tap **Start** in Shizuku, then turn it off again if you like. SplitSwipe restarts the script by itself. |
| The gesture stopped working | Open Shizuku. If it isn't running, tap **Start**. Then open SplitSwipe or tap the tile. |

**Wireless debugging** is only needed to *start* Shizuku. Once Shizuku and the script are running, you can turn it off and everything keeps working (tested). If you keep it on, the phone asks once on every new Wi-Fi network, but Shizuku's *Start on boot* option can then start Shizuku by itself after a reboot.

**Do not turn off** Developer options or USB debugging, or everything stops.

---

## What has been tested

Tests ran on the S26 Ultra (One UI 9.5), both with touches injected from a computer (a virtual touchscreen through `uinput`) and by hand.

**Gesture**
- ✅ Swipe from the top area → only the notification panel, no Finder flicker. Tested over many rounds, including right after closing Finder and the panel.
- ✅ Swipe from the bottom area → only Finder; the panel doesn't open.
- ✅ 70/30 boundary: starts at 1300, 1580 and 1620 px → panel; at 1660, 1750 and 1840 px → Finder (6/6).
- ✅ Diagonal thumb swipes (down-left and down-right) → panel (4/4).
- ✅ Sideways first, then down (home-screen page scrolling) → left to the launcher, no panel (2/2).
- ✅ Swipes inside apps, in the app drawer and on the lock screen → the script doesn't interfere.
- ✅ Swipe right after closing Finder or the app drawer (<50 ms) → recognized correctly.

**App**
- ✅ Start and Stop from the app and from the tile; the tile shows the correct state.
- ✅ Script restarts after a Shizuku restart. This needed a fix: earlier versions didn't notice that Shizuku had started again.
- ✅ Keeps working after unplugging the USB cable.
- ✅ Keeps working after turning off wireless debugging.
- ⚠️ Auto start after a full phone reboot: the logic is in place, but it depends on Shizuku starting by itself (*Start on boot* + Wi-Fi + wireless debugging on). Not tested end to end.

**Resource usage** (measured while idle)
- CPU: about 1 tick (10 ms) per 30 s, practically zero. Launcher state is only polled after touches.
- RAM: script + `getevent` about 10 MB; the `uinput` process about 40 MB; `shizuku_server` about 45 MB. The app runs no background service and holds no wakelocks.

---

## Limitations and known issues
- **The touchscreen device is hard-coded**: `/dev/input/event8`, range 0..4095. On another model, find the right device (`adb shell getevent -lp`) and change `DEV`, `XMAX` and `YMAX` in `app/src/main/assets/splitswipe.sh`.
- Home-screen detection relies on the `dumpsys` output of Samsung's launcher (`com.sec.android.app.launcher`). One UI updates may change it.
- **The keyboard delay when Finder opens** comes from One UI itself, not SplitSwipe (verified with the script stopped). Lowering animation scales to 0.5x in Developer options helps.
- Without root, the script can't survive a reboot or debugging being turned off. See [Why it can't survive everything](#why-it-cant-survive-everything).
- The script writes a log to `/data/local/tmp/splitswipe.log`.

### Using the script manually (without the app)
```bash
adb push app/src/main/assets/splitswipe.sh /data/local/tmp/
adb shell 'setsid sh /data/local/tmp/splitswipe.sh >/dev/null 2>/data/local/tmp/splitswipe.err </dev/null &'
adb shell sh /data/local/tmp/splitswipe.sh stop
```

---

## Repository layout
```
app/src/main/assets/splitswipe.sh   gesture script (all the gesture logic)
app/src/main/java/com/splitswipe/app/
  MainActivity.kt                   screen: status, Start/Stop, auto start, split slider
  SplitSwipeManager.kt              state, Shizuku, auto start, watchdog
  SplitSwipeUserService.kt          code run by Shizuku as shell (install/start/stop)
  SplitSwipeTileService.kt          Quick Settings tile
  SplitSwipeWatchdogJobService.kt   periodic check / restart
  BootReceiver.kt                   start after boot
```

## License
MIT
