# Hwalux Launcher

**An Android home screen made of glass and light.** The glass really refracts what is behind it, the light moves when you tilt the phone, and every animation is drawn to keep up with 120 Hz screens.

[Español](README.es.md) · [Privacy](PRIVACY.md) · [Changelog](CHANGELOG.md) · [Contributing](CONTRIBUTING.md)

> Independent project, not affiliated with Huawei. It was born on a Huawei phone with EMUI 16, and that is where it is tested the most.

## What it does

**Home screen**
- Glass folders, dock and widgets that blur and refract the real wallpaper behind them.
- Immersive light wallpaper with nine palettes, or your own photo.
- Large folders, stackable widgets, resizing by dragging a corner, and an app drawer with search.
- Organizes your apps by category, with undo.
- Clock, weather, battery and "living glass" widgets.
- Backup and restore of the whole home screen in one file.

**Lock screen** (optional)
- Full-screen glass clock with several shapes, notifications, music, flashlight and camera.
- Depth effect: the person in your photo stands in front of the digits. It is worked out on the phone, offline.

**Gestures and music** (optional)
- The app window follows your finger when you swipe up from the bar, and returns to its icon. *Huawei phones only.*
- Double tap on an empty spot to lock.
- Music capsule around the front camera.

Everything is free. There are no ads, accounts or analytics. The only connection it makes is to get the weather, and you can turn that off.

## Requirements

- Android 13 or later. The glass uses AGSL shaders, which older versions do not have.
- The depth effect needs a 64-bit ARM phone.

| Phone | Status |
|---|---|
| Huawei, EMUI 16 | Used every day. All features |
| Honor, MagicOS | Tested briefly. The swipe-up gesture is not available |
| Other brands | Not tested yet. [Tell us how it goes](../../issues) |

## Install

1. Download the APK from [Releases](../../releases) and open it on the phone.
2. Open **Hwalux Launcher** and follow the introduction.
3. If you like it, choose it as your default launcher from its settings (**System**).

To go back, open Hwalux settings → **System** → *Back to the phone's launcher*, or simply uninstall it.

### About the permissions

They are all optional, and you grant them yourself.

| Permission | What it is for |
|---|---|
| Accessibility service | Drawing the swipe-up gesture, double tap to lock, the lock screen clock and the music capsule. It does not read text or what you type |
| Notification access | Badges on the icons, and notifications and music on the lock screen |
| Approximate location | Weather in your area. You can also pick a city by hand |

Some phones block these permissions for apps installed from a file. If so, open the app's info in the phone settings and look for *Allow restricted settings* in the menu.

## Build it

There is no Gradle build yet: the script calls the tools directly. It currently runs on **Windows with Git Bash**.

1. Install JDK 17 or later.
2. Create a folder for the tools and unzip these into it:

   | Folder | Contents |
   |---|---|
   | `bt/` | [Android build-tools 36](https://dl.google.com/android/repository/build-tools_r36_windows.zip) |
   | `pf/` | [Android platform 36](https://dl.google.com/android/repository/platform-36_r02.zip) |
   | `kotlinc/` | [Kotlin compiler 2.2.21](https://github.com/JetBrains/kotlin/releases/tag/v2.2.21) |

3. Run `bash tools/build-apk-win.sh /c/path/to/tools`. The APK is left in `relases/`.

The first time, a local signing key is created in `.firma/`. An APK signed with it cannot update the published one, so uninstall that one first. To keep both, build a copy with its own id: `bash tools/build-apk-win.sh /c/path/to/tools com.example.hwalux out`.

`HWALUX_TIENDA=1` builds a reduced edition, `com.hwalux.home`, without the accessibility service, the lock screen or the depth model.

## The code

Kotlin with no UI framework: views, `RenderNode`, `RenderEffect` and AGSL. The code comments are in Spanish; issues and pull requests are welcome in English or Spanish. All files are in [`app/src/main/java/com/hwalux/launcher`](app/src/main/java/com/hwalux/launcher).

| Start with | For |
|---|---|
| `HomeView.kt` | Home screen, folders, dragging, app opening and closing |
| `GlassMaterial.kt` | The glass shader |
| `AppDrawer.kt` | App drawer |
| `LockActivity.kt` | Lock screen |
| `RecentsGesture.kt` | Accessibility service and gestures |

## License

Hwalux is free software under the [GNU GPL v3.0](LICENSE). You can use, study, change and share it; if you distribute a modified version, you must share its source code under the same license.

The name "Hwalux" and its logo are not part of that license: please give modified versions a different name and icon.

It includes third-party components and data, listed in [THIRD_PARTY.md](THIRD_PARTY.md).
