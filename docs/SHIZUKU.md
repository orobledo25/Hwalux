# How to start Shizuku and connect Hwalux

[Español](SHIZUKU.es.md) · [Back to the README](../README.md)

If Shizuku is running, [skip to Hwalux](#connect). If you only want gestures to resume after leaving a banking app, [grant that permission once](BANKS.md#automatic). Real window animations and one-tap connectivity controls need Shizuku to stay running.

## Start Shizuku

Version 2.0.1 already supports the controls. The 2.0.2 candidate with Shizuku adds the three animations.

Install [Shizuku from its official site](https://shizuku.rikka.app/). Allow notifications for wireless pairing. Use a trusted computer or network. Only authorize apps you trust, as Shizuku lets them run actions with debugging privileges.

### On the phone with wireless debugging

1. Connect to Wi-Fi. If Developer options are hidden, tap **Build number** seven times in Settings → About phone.
2. In Shizuku, tap **Pairing** under wireless debugging.
3. In Developer options, turn on **Wireless debugging**. Open it and tap **Pair device with pairing code**.
4. Enter the six-digit code in the Shizuku notification while the code window is open. Return to Shizuku and tap **Start**.
5. Check that Shizuku says it is running. If your Huawei lacks wireless debugging, use USB.

### With a computer and USB cable

1. Download [Android Platform-Tools](https://developer.android.com/tools/releases/platform-tools) and unzip the archive. On Windows, open the `platform-tools` folder, type `cmd` in the address bar and press Enter.
2. On the phone, tap **Build number** seven times under *About phone*. Turn on **USB debugging** in *Developer options*. Connect a data cable and authorize your computer.
3. Run `adb devices`. Proceed when one device shows the status `device`. If it says `unauthorized`, unlock your phone and accept the debugging prompt.
4. In that same window, run this command first.

   ```text
   adb shell
   ```

5. Inside the phone shell, paste this entire line for Shizuku 13.6 or later. If your version of Shizuku displays a different command, follow the app's instructions.

   ```sh
   pm_path=$(pm path moe.shizuku.privileged.api) && apk_path=${pm_path#package:} && "$(dirname "$apk_path")"/lib/*/libshizuku.so
   ```

6. Type `exit`. Open Shizuku on your phone and confirm that it is running. You can unplug the cable.

<a id="connect"></a>

## Connect Hwalux

1. Open **Hwalux settings → System → Shizuku**. If the page is missing, check that you have the full GitHub edition. Store editions omit this integration.
2. Tap **Status** if authorization is pending. Allow the copy you are using in Shizuku. Each installation needs its own permission. Look for **Connected**.
3. Try one option at a time. Once the helper is ready, each animation you enabled should say **Working**.

### App animations

On a compatible Huawei, [set up the gesture from the bar](GESTURES.md#prepare) to test going home and opening recents. Open **System → Shizuku → App animations**.

| Option | How to try it |
|---|---|
| **Open and close with the real window** | Open an app from its icon and go home. The app window grows from the icon and returns to it. |
| **EMUI recents under your finger** | Swipe up from the center of the bar and slow down without lifting your finger. EMUI recents should appear. |
| **The app stays live under your finger** | While a video is playing, swipe up and back down without letting go. On supported phones the video keeps playing while the window moves. |

If an option fails, turn off that switch to restore the usual animation. A test copy can check the connection. Only the default launcher handles the gesture from the bar.

### Control panel and icons

- In **Lock → Notifications**, turn on **Use Hwalux’s panel** and **Controls from the right side**. Swipe down to the right of the camera. With Shizuku authorized, tap Wi-Fi or Bluetooth to toggle it. Hold Wi-Fi to select a network or Bluetooth to open its settings. Without Shizuku, Wi-Fi opens the phone's panel and Bluetooth asks for confirmation.
- In **System → Shizuku**, choose whether to hide notification icons or system icons temporarily while the capsule appears. The time stays visible. For permanent icon choices, open **Gestures → System bars** and follow the one-time permission steps.

## After a restart or a lost connection

Start Shizuku again after rebooting the phone. If already paired, try **Start** before pairing again. For USB, reconnect the cable, check `adb devices` and repeat steps 4–6. If EMUI closes Shizuku when you unplug the phone, check *App launch* and allow it to run in the background. Some models also need *Allow ADB debugging in charge only mode*.

When Shizuku stops, Hwalux uses its usual animation. To revoke access, open the authorized apps list in Shizuku and uncheck your copy of Hwalux. Starting with **2.0.2-rc2**, the helper reconnects when the server returns, even if Settings stays open. If you see **Connected** but an option stays on **Getting ready…**, check authorization in Shizuku and return to **System → Shizuku**. If your phone reports that an option is unsupported, leave it off.

When you're done with Shizuku, you can stop it, revoke Hwalux's access in Shizuku and turn off the debugging options you enabled. The permission to [restore the accessibility service](BANKS.md#automatic) is separate and remains in place.
