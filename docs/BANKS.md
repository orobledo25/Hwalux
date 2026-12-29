# If your banking app shows a warning or closes

[Español](BANCOS.md) · [Back to the README](../README.md)

Some banking apps, such as Nu, show a warning or close when an **accessibility service** is on, whichever app it belongs to. It is a protection of theirs: malicious apps use that permission to spy.

Hwalux uses it for the gesture, the lock screen clock and the capsule. It does not read text or what you type. To animate an app closing it takes an image of it, which stays only in the phone's memory, for half an hour at most, and is never saved or sent. The [privacy page](../PRIVACY.md) explains it, and you can check it in the code.

Since Hwalux 2.0, on Huawei phones, you choose your bank once and Hwalux **turns its service off by itself** when it opens. There are two ways to turn it back on: with the volume buttons, no computer needed, or automatically.

## First, choose your bank

In the Hwalux settings open **System → Permissions** and, under *Banking apps*, turn on yours. If it isn't listed, tap *Choose another app*.

While Hwalux is paused you won't have its gesture, the lock screen clock or the capsule. Your home screen, widgets and icons stay the same.

<a id="volume"></a>

## Option 1: with the volume buttons, no computer

**Set it up once**

1. In the phone settings open **Accessibility** → *Accessibility shortcut* and turn it on.
2. Where it lets you select features, choose **Hwalux: gestures**.

**Every time you use the bank**

1. Open it: Hwalux turns off by itself.
2. When you leave, hold both volume buttons for about 3 seconds and Hwalux comes back. The first time, the phone will ask you to confirm.

<a id="automatic"></a>

## Option 2: automatic, with a computer just once

Hwalux also turns back on by itself when you return to the home screen. Android does not let an app turn its own service on, so it needs a permission that is given from a computer. It is in Hwalux 1.1.14 or later, on Huawei phones. **You don't need to install anything else on the phone**; if you already use Shizuku, you can also [give it that way](#shizuku).

**On the phone**

1. Settings → *About phone* → tap *Build number* 7 times.
2. Search for *Developer options* and turn on **USB debugging**.

**On the computer (Windows)**

3. Download *SDK Platform-Tools* from the [official Android page](https://developer.android.com/tools/releases/platform-tools) and unzip it.
4. Open the `platform-tools` folder, click its address bar, type `cmd` and press Enter.
5. Connect the phone with the cable and accept *Allow USB debugging?* on its screen.
6. Type this. You should see a number followed by `device`:

   ```
   adb devices
   ```

7. Paste this. If it prints nothing, it worked:

   ```
   adb shell pm grant com.hwalux.launcher android.permission.WRITE_SECURE_SETTINGS
   ```

**Back in Hwalux**

8. In the Hwalux settings open **System → Permissions**. *How it turns back on* should say *Ready*.
9. Turn off *USB debugging* and unplug the cable. The permission stays after restarts and updates; you only repeat this if you uninstall Hwalux.

### What that permission does

It allows changing protected phone settings. Hwalux uses it for two things: turning its own service off and on, and hiding the status bar icons you choose. It does not touch other apps' services. To take it away:

```
adb shell pm revoke com.hwalux.launcher android.permission.WRITE_SECURE_SETTINGS
```

<a id="shizuku"></a>

## If you would rather use Shizuku

[Shizuku](https://shizuku.rikka.app/) is a separate, free app that can give that same permission. If your phone's menu has no *Wireless debugging*, as happens on Huawei, it also needs a computer to start. For pausing in banking apps, option 2 is shorter.

1. Do steps 1 to 6 of [option 2](#automatic) and install Shizuku on the phone.
2. In the computer window, type:

   ```
   adb shell
   ```

3. Paste this whole line (Shizuku 13.6 or later):

   ```
   pm_path=$(pm path moe.shizuku.privileged.api) && apk_path=${pm_path#package:} && $(dirname $apk_path)/lib/*/libshizuku.so
   ```

4. Open Shizuku. The top should say that it is running.
5. In the Hwalux settings open **System → Permissions** → *Automatic, hands-free*, tap *Give permission* and accept.

Hwalux keeps the permission even if Shizuku closes or you uninstall it.

**To keep Shizuku from closing**, if you use it for other things, in *Developer options*:

- Turn on *Allow ADB debugging in Charge only mode*.
- Turn on *Disable ADB authorization timeout*.
- Leave the USB configuration on *Charge only* or *No data transfer*.
- Don't turn off *USB debugging*.

Also let Shizuku run in the background in the battery settings. It may still close now and then, and it always closes when the phone restarts: repeat steps 2 and 3 when it does.

<a id="by-hand"></a>

## If you have a version older than 2.0

The easiest fix is to [update](https://github.com/orobledo25/Hwalux/releases/latest). If you can't, turn it off by hand: in the phone settings open **Accessibility** → *Installed services* (or *Installed apps*) → **Hwalux**, turn it off before opening the bank and back on when you finish.

## If it still won't open

- **Is Shizuku installed?** Some apps don't accept it, even when it is off. You can uninstall it: Hwalux keeps the permission.
- **Is another accessibility service on?** Hwalux only turns off its own.
- **None of that?** [Tell us here](../../../issues) with your phone model and the app's name. Don't include any account details.
