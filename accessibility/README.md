# SplitSwipe: accessibility version

Swipe down near the top of the home screen for notifications, near the bottom for Finder. No ADB, no Shizuku, no developer options: you turn on one accessibility service and that's it.

Not sure which version you want? See the [comparison](../README.md#which-version).

> This is the newer version, with less real-world use behind it than the Shizuku one.

## Setup

1. In Good Lock → Home Up, turn on **Finder access** for the home screen.
2. Build and install the app (needs Android 13 or newer):
   ```bash
   git clone https://github.com/al3ksh/splitswipe.git
   cd splitswipe/accessibility
   ./gradlew assembleDebug
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```
   ADB is only used here to install the app. You can also copy the APK to the phone and open it.
3. Open SplitSwipe, tap **Open accessibility settings**, then *Installed apps* → **SplitSwipe** → turn it on.

If the phone says the setting is restricted, open the app's info page in Settings, tap ⋮ → **Allow restricted settings**, and try again.

To stop it, turn the same service off.

## What the service can see

Accessibility services are powerful, so here is what this one does:

- It receives your touches while Samsung's home screen app is in front (home screen, app drawer, Finder, recents). In other apps and on the lock screen it switches touch handling off.
- It checks which app and which launcher screen is in front. To do that, it has permission to read window content.
- It has no internet permission and saves nothing. Logging is off by default.

## How it works (and why)

1. While the home screen is in front, the service turns on touch exploration with its own [`TouchInteractionController`](https://developer.android.com/reference/android/accessibilityservice/TouchInteractionController). Android then hands every touch to the service **before** the launcher sees it.
2. A touch that starts in the bottom 30% or in the status bar is passed on at once, so Finder opens exactly as usual.
3. A touch higher up is held for a moment:
   - it moves about 5 dp down → the service opens notifications, and the launcher never sees the swipe, so Finder can't flash;
   - it moves sideways or up → passed on (page scrolling, app drawer);
   - it isn't moving down after 90 ms → passed on as a tap or a touch and hold;
   - it is lifted sooner → the tap is repeated for the launcher.
4. Touches are also passed on when a folder, edit mode or the app drawer is open, or when something floats above the home screen (chat bubble, edge panel handle).

### Why the switching is careful
Turning touch exploration on or off while a finger is down cancels the running gesture. An early build did exactly that: swiping up to leave an app snapped back into the app. Now it turns on only after the home view has become visible, which happens when the finger is lifted, and turns off only between touches.

### The 90 ms trade-off
The launcher starts counting a touch and hold only when it gets the touch, so a longer wait makes icons feel slow (180 ms was annoying in daily use). A shorter wait misses swipes where the finger rests first (at 50 ms, 2 of 10 real swipes at the top opened Finder). The constants are at the bottom of `SplitSwipeService.kt`: `SPLIT` is the zone boundary and `STILL_MS` is this wait.

## What has been tested

On the S26 Ultra (One UI 9.5), mostly with a virtual touchscreen (`uinput`), partly by hand.

- ✅ Top swipes → only notifications: slow, fast, diagonal, and near the boundary.
- ✅ Bottom swipes → only Finder.
- ✅ Taps, touch and hold, page scrolling, app drawer.
- ✅ Leaving an app by swiping up, held gestures, closing apps in recents.
- ✅ Swipe right after closing the app drawer (0.1 s) or Finder (0.25 s), and 0.2 s after leaving an app.
- ✅ Open folder and home screen edit mode → no notifications.
- ✅ Swipe typing in Finder.
- ✅ Off on the lock screen, back after unlocking.
- ⚠️ The current 90 ms wait (previously 50 ms) has only had a short period of normal use so far.
- ⚠️ Not tested: phone reboot, landscape home screen, other phone models, use together with TalkBack.

**Resource usage:** about 3 s of CPU time in 18 minutes that included normal use, and about 25 MB of memory.

## Limitations and known issues

- A swipe at the top can still open Finder if the finger rests for about 0.1 s first, or if you swipe within about 0.2 s of leaving an app.
- Touch and hold on the home screen reacts about 0.1 s later.
- The notification panel opens by itself instead of following your finger.
- Swiping down on a scrollable widget (such as a mail list) probably opens notifications instead of scrolling it.
- Some banking apps may complain about active accessibility services.
- It recognizes the home screen by view names inside Samsung's launcher, so a One UI update may break it.
- Don't use it together with TalkBack: both want to control touch.

### Debug log
```bash
adb shell setprop log.tag.SplitSwipe DEBUG
adb logcat -s SplitSwipe
```
The log contains positions of touches in the top zone and names of apps in front. The setting is gone after a reboot.

## Files
```
app/src/main/java/com/splitswipe/noadb/
  SplitSwipeService.kt   all the gesture logic
  MainActivity.kt        shows the state, opens accessibility settings
app/src/main/res/xml/service.xml   accessibility service configuration
```
