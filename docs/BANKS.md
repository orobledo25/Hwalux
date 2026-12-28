# If your banking app shows a warning or closes

[Español](BANCOS.md) · [Back to the README](../README.md)

Some banking apps, such as Nu, show a warning or close when an **accessibility service** is on, whichever app it belongs to. It is a protection of theirs: malicious apps use that permission to spy.

Hwalux uses it for the gesture, the lock screen clock and the capsule. It does not read text or what you type. To animate an app closing it takes an image of it, which stays only in the phone's memory, for half an hour at most, and is never saved or sent. The [privacy page](../PRIVACY.md) explains it, and you can check it in the code.

There are two ways to avoid the warning.

## Option 1: by hand, no computer

1. In the phone settings, search for **Accessibility**.
2. Open *Installed services* (or *Installed apps*) and tap **Hwalux**.
3. Turn it off and open your bank.
4. When you finish, go back to the same place and turn it on.

While it is off you won't have the Hwalux gesture, the lock screen clock or the capsule. Your home screen, widgets and icons stay the same.

## Option 2: automatic, with a computer just once

Hwalux turns its service off when the apps you choose open, and back on when you return to the home screen. Android does not let an app turn its own service on, so it needs a permission that can only be given from a computer. It is in Hwalux 1.1.14 or later, on Huawei phones. **You don't need to install anything else on the phone.**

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

8. In the Hwalux settings open **Permissions** and, under *Banking apps*, turn on yours.
9. Turn off *USB debugging* and unplug the cable. The permission stays after restarts and updates; you only repeat this if you uninstall Hwalux.

### What that permission does

It allows changing protected phone settings. Hwalux uses it for two things: turning its own service off and on, and hiding the status bar icons you choose. It does not touch other apps' services. To take it away:

```
adb shell pm revoke com.hwalux.launcher android.permission.WRITE_SECURE_SETTINGS
```

## If it still won't open

- **Is Shizuku installed?** Some apps don't accept it, even when it is off. You can uninstall it: Hwalux keeps the permission.
- **Is another accessibility service on?** Hwalux only turns off its own.
- **None of that?** [Tell us here](../../../issues) with your phone model and the app's name. Don't include any account details.
