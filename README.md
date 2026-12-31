# Hwalux Launcher

**An Android home screen made of glass and light.** The glass really refracts what is behind it, the light moves when you tilt the phone, and every animation is drawn to keep up with 120 Hz screens.

[Español](README.es.md) · [Natural gestures](docs/GESTURES.md) · [Shizuku](docs/SHIZUKU.md) · [Privacy](PRIVACY.md) · [Changelog](CHANGELOG.md) · [Contributing](CONTRIBUTING.md) · [❤ Donate](#donate)

> Independent project, not affiliated with Huawei. It was born on a Huawei phone with EMUI 16, and that is where it is tested the most.

<p align="center">
<a href="https://github.com/orobledo25/Hwalux/raw/main/docs/en/hwalux.mp4"><img src="docs/en/preview.webp" width="800" alt="Hwalux recorded on a real phone: light, stacked widgets, folders, dust and the lock screen"></a><br>
<a href="https://github.com/orobledo25/Hwalux/raw/main/docs/en/hwalux.mp4"><b>⬇ Download the full video (74 s, recorded on the phone, with sound, 5 MB)</b></a>
</p>

<p align="center">
<img src="docs/en/home.jpg" width="190" alt="Your home screen, in glass">
<img src="docs/en/light.jpg" width="190" alt="Immersive light: it moves as you tilt the phone">
<img src="docs/en/folders.jpg" width="190" alt="Large folders">
<img src="docs/en/your-way.jpg" width="190" alt="Your size, your way">
</p>

## What it does

**Home screen**
- Glass folders, dock and widgets that blur and refract the real wallpaper behind them.
- Immersive light wallpaper with thirteen palettes, or your own photo.
- Large folders you resize by dragging a corner, stackable widgets and an app drawer with search.
- Organizes your apps by category, with undo.
- "Your day": a card that changes with the moment, with the weather, your events, your alarm and the battery. Drag the sun along its arc to see what is coming.
- Clock (glass, analog and digital), map, weather, calendar, music, notes, photo, battery and "living glass" widgets.
- Optional panel to the left of the first page, with the widgets you choose.
- Backup and restore of the whole home screen in one file.

**Lock screen** (optional)
- Full-screen clock in four styles (Columns, Slim, Drops and Block), in flat or raised glass or solid, with notifications, music, flashlight and camera. Touch and hold an empty spot to customize it.
- Depth effect: the person in your photo stands in front of the digits. It is worked out on the phone, offline.

> [!NOTE]
> **The lock clock sits in front of Huawei's lock screen, which stays hidden behind it.** Security is still the phone's own: when you swipe up, it asks for your fingerprint or PIN as usual. It only appears if the phone has a PIN, pattern or password, and never on top of a call.

**Notification and controls panels** (optional, experimental)
- Your notifications on glass, with replies in the same card. "Clear all" takes them away in a whirl.
- Controls when you swipe down from the right: Wi-Fi, Bluetooth, flashlight, music, brightness and volume. The phone's own panel stays one tap away.
- With Shizuku running and authorized, tap Wi-Fi or Bluetooth to switch it on or off. Hold Wi-Fi to choose a network or Bluetooth to open its settings.
- You choose which round buttons it shows and their order.
- With the phone sideways, notifications and controls come out side by side, over full-screen video too.
- A glass volume bar next to the side buttons, in calls too.

**Gestures and capsule** (optional)
- The app window follows your finger when you swipe up from the bar, and returns to its icon. *Huawei phones only.*
- Double tap on an empty spot to lock.
- A button to rotate the screen just once, keeping rotation locked.
- Capsule around the front camera with your music, timers, downloads and directions.

<p align="center">
<img src="docs/en/reorder.jpg" width="190" alt="Move one icon and the rest make room">
<img src="docs/en/dust.jpg" width="190" alt="Uninstall an app and it turns to dust">
<img src="docs/en/unlock.jpg" width="190" alt="Unlock and the light greets you">
<img src="docs/en/gesture.jpg" width="190" alt="Let go and the app returns to its icon">
<img src="docs/en/lock-screen.jpg" width="190" alt="Your lock screen, in glass">
<img src="docs/en/music.jpg" width="190" alt="Your music, by the camera">
</p>

*The images are recreations with sample data.*

Everything is free. There are no ads, accounts or analytics. It only goes online to get the weather, to ask GitHub once a day at most whether there is a new version (you can turn both off) and to draw the map widget if you add it.

### Icons

**Hwalux does not include any icon packs.** It shows each app's own icon, the ones from an icon pack you have installed or, on Huawei, the ones from the theme you have applied. You can change their size and shape, and save the current theme's icons to keep them after switching themes. The colorful icons in the images are only illustrations.

## Requirements

- Android 13 or later. The glass uses AGSL shaders, which older versions do not have.
- The depth effect needs a 64-bit ARM phone.

| Phone | Status |
|---|---|
| Huawei, EMUI 16 | Used every day. All features |
| Honor Magic 6 Lite, MagicOS | Tested briefly. The swipe-up gesture is not available |
| Huawei, EMUI 15 or earlier | Does not install: they use Android 12 and Hwalux needs Android 13 or later |
| Other brands | Not tested yet. [Tell us how it goes](../../issues) |

> [!WARNING]
> Hwalux needs **Android 13 or later**, so it **does not install on EMUI 15 or earlier**, which use Android 12: the phone says the app is not compatible or could not be installed. It has only been tested on **EMUI 16** and on an **Honor Magic 6 Lite with MagicOS**. On other phones with Android 13 or later some features may fail, above all the swipe-up gesture and the lock screen clock. If you try it, keep in mind how to go back to your launcher (below) and [tell us how it went](../../issues).

## Install

1. Download the APK from [Releases](../../releases) and open it on the phone.
2. Open **Hwalux Launcher** and follow the introduction.
3. If you like it, choose it as your default launcher from its settings: **System** → *Choose default launcher*.

To go back, open Hwalux settings → **System** → *Back to the phone's launcher*, or simply uninstall it.

## How to use it

**Everyday**

| To… | Do this |
|---|---|
| Open the main menu | Press and hold an empty spot on the home screen |
| Create a folder | Drag one app onto another |
| Add apps to a folder | Open it and tap the glass **+** at the end |
| Make a folder larger | Drag one of its corners |
| Get an app's widget | Hold its icon and drag the handle at the corner |
| Make a widget larger | Press and hold it → **Size**, then drag a corner |
| Stack widgets | Press and hold a widget → **Stack** |
| Open the app drawer | Swipe on the home screen. Choose the direction in **Settings → Gestures** |
| Tidy everything up | Main menu → **Organize apps**. It can be undone |
| Change the light, photo or glass | **Settings → Look** |
| Save or move your home screen | **Settings → System → Backup** |

**Optional features**

Most start off. Hwalux takes you to the phone setting that each one needs.

| Feature | Where to turn it on |
|---|---|
| Lock screen clock | **Settings → Lock → Screen**. Swipe up to unlock |
| Customize the lock screen | Touch and hold an empty spot on it and tap **Customize**, or **Settings → Lock** |
| Depth effect | **Settings → Look**, with the lock screen clock on and your own photo on that screen |
| Capsule: music, timers, downloads and directions | **Settings → Home → Capsule**. Tap it to open the controls and swipe up to close it |
| Gesture from the bar, and double tap to lock | **Settings → Gestures** |
| Rotate button | **Settings → Gestures**. With rotation locked, hold the phone sideways and tap it |
| See or turn on a permission | **Settings → System → Permissions** |
| Hide status bar icons | **Settings → Gestures → System bars**, with Shizuku (optional) or a computer |
| App animations | **Settings → System → Shizuku**. Choose real window transitions, EMUI recents and keeping the app live during a swipe independently. |
| Icons beside the capsule | **Settings → System → Shizuku**. Choose which icons to hide while the capsule appears. |
| Pause the service in banking apps | **Settings → System → Permissions**. No computer needed; with the permission above, it comes back by itself |
| Widget panel | **Settings → Gestures**. Swipe right on the first page to open it |
| Badges on the icons | **Settings → Lock → Notifications** |
| Notification panel (experimental) | **Settings → Lock → Notifications**. Swipe down from the left of the camera |
| Controls panel (experimental) | **Settings → Lock → Notifications**, with the notification panel on. Swipe down from the right |
| Buttons in the controls panel | The small icon next to the time, in the panel itself |
| Glass volume bar with the side buttons | **Settings → Lock → Notifications** |
| New version notice | **Settings → System → General**. It never downloads anything by itself |
| Weather | **Settings → Home → Weather**, with your approximate location or a city you choose |

> **On a Huawei phone?** Follow the [guide to natural gestures](docs/GESTURES.md): four steps so the app window follows your finger and returns to its icon, plus the settings that make it look smoothest.

> **How do I start Shizuku?** [USB and wireless debugging guide](docs/SHIZUKU.md). Authorize Hwalux and try the three animations.

> **Does your banking app show a warning or close?** Follow the [banking apps guide](docs/BANKS.md): Hwalux turns itself off when it opens and comes back with the volume buttons, no computer needed, or automatically.

**If something fails.** If the home screen crashes twice within two minutes, Hwalux sends you back to the phone's launcher. To turn it on again, open its settings → **System** → *Go to the Hwalux home screen*.

### About the permissions

They are all optional, and you grant them yourself.

| Permission | What it is for |
|---|---|
| Accessibility service | Drawing the swipe-up gesture, double tap to lock, the lock screen clock, the capsule, the panels and the glass volume bar. It does not read text or what you type. If you turn on volume with the side buttons, Android also hands it key presses: Hwalux only looks at the two volume keys |
| Notification access | Badges on the icons, notifications and music on the lock screen, the notification panel, the capsule and the music widget |
| Approximate location | Weather and the map widget for your area. You can also pick a city by hand |
| Calendar | Optional: shows your events in the calendar and "Your day" widgets. They are only read on the phone and never leave it |
| Modify system settings | Optional: only to change brightness and to lock or unlock rotation from the panels |
| Nearby devices (Bluetooth) | Optional: only so the phone can ask whether to turn Bluetooth on or off from the controls panel |
| Shizuku | Optional. Enables connectivity controls, real window animations and hiding icons while the capsule appears. It can also grant permission to restore gestures after leaving a banking app. |
| Photos | Optional: only for Huawei's Gallery widget, which looks for them from inside Hwalux. Hwalux does not look at them, save them or send them |

Some phones block these permissions for apps installed from a file. If so, open the app's info in the phone settings and look for *Allow restricted settings* in the menu.

## Support the project

- Star the repository: it helps other people find it.
- [Report problems and ideas](../../issues), above all from phones we have not tested.

### Donate

Hwalux is free, complete and has no ads. Want to help it reach more people and more platforms? There are two ways to donate:

- **[☕ Ko-fi](https://ko-fi.com/rosso25)**: by card or PayPal, no account needed.
- **[❤ GitHub Sponsors](https://github.com/sponsors/orobledo25)**: if you already have a GitHub account.

On both you choose the amount, and whether it is one time or monthly. You can also find them under the **Sponsor** button at the top of this repository.

Donating is optional: it does not unlock anything, because everything is already included.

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
