# SplitSwipe

**Two gestures in one swipe on your Samsung home screen.** Swipe down near the top to pull down notifications, swipe down near the bottom to open Finder, just like on an iPhone. No root needed.

<p align="center">
  <img src="docs/how-it-works.svg" height="400" alt="How SplitSwipe works: swipe down in the top 70% opens notifications, in the bottom 30% opens Finder">
  &nbsp;&nbsp;&nbsp;
  <img src="docs/app.png" height="400" alt="The Shizuku version of the app: status, Start/Stop, gesture zone slider, auto start">
</p>

## What it does

On One UI, swiping down on the home screen can open **either** the notification panel **or** Finder (search), never both. SplitSwipe splits the screen into two zones:

| Where your downward swipe starts | What opens |
|---|---|
| top **70%** of the screen | notification panel |
| bottom **30%** of the screen | Finder |

Your thumb naturally lands low on a big phone, so search is always one short swipe away, while notifications stay where you expect them.

## Which version?

There are two separate apps that do the same thing in different ways. Pick one; don't run both at once.

| | [**Accessibility**](accessibility) | [**Shizuku**](shizuku) |
|---|---|---|
| Needs a computer, ADB or Shizuku to run | no | yes, Shizuku has to be started |
| Setup | turn on one accessibility service | install and start Shizuku, grant permission |
| After a phone reboot | should start by itself (not tested yet) | start Shizuku again by hand |
| Developer options and USB debugging | can stay off | must stay on |
| Adjustable split | in the code only | slider in the app |
| Quick Settings tile | no | yes |
| Effect on other touches | touch and hold on an icon reacts about 0.1 s later | none |
| Consistency | a hesitant or very early swipe at the top can still open Finder | held up well in testing |
| Other phone models | no device-specific values | touchscreen device is hard-coded |

**In short:** choose *Accessibility* if you want to set it up once and forget about ADB. Choose *Shizuku* if you want the slider, the tile and unchanged icon timing, and don't mind starting Shizuku after a reboot.

## Quick start

For both versions, first turn on **Finder access** for the home screen in Good Lock → Home Up. Swiping down on the home screen should then open Finder; SplitSwipe adds notifications on top of that.

Then follow the guide for your version:

- [Accessibility version](accessibility/README.md)
- [Shizuku version](shizuku/README.md)

There are no ready-made APKs, so you build the app yourself (JDK 17+ and the Android SDK, for example from Android Studio).

> Tested on one phone: a Galaxy S26 Ultra with Android 17 and One UI 9.5. Both versions rely on Samsung's launcher, so a One UI update may break them.

## Repository layout

```
accessibility/   version without ADB (accessibility service)
shizuku/         version with Shizuku (shell script + app)
docs/            images
```

Each folder is a complete Android project; open the one you want in Android Studio.

## License
MIT
