# Getting natural gestures

[Español](GESTOS.md) · [Back to the README](../README.md)

On Huawei phones, when your home screen is not Huawei's own, swiping up from the bar shrinks the app with square corners and without following your finger. Hwalux can draw that gesture itself: the window follows your finger and lands on its icon.

> This gesture is for **Huawei phones** only. On other brands the system draws it, and the rest of the animations still work.

<p align="center"><img src="en/gesture.jpg" width="260" alt="The app window follows your finger and returns to its icon"></p>

## Set it up

1. **Make Hwalux your default launcher.** Hwalux settings → **System** → *Choose default launcher*. The gesture only works this way.
2. **Use gesture navigation.** Choose it in the phone's system navigation settings. With the three buttons, the gesture stays paused.
3. **Turn on the gesture.** Hwalux settings → **Home screen** → **Gestures** → *Natural gesture from the bar*. It takes you to Accessibility, where you turn on the Hwalux service. If the phone does not let you, open the app's info and look for *Allow restricted settings*.
4. **Keep EMUI from closing it.** In the same section, tap *Keep EMUI from closing it* and set Hwalux Launcher to **Manage manually**, with everything on. Without this, the gesture may stop working after a while.

## Make it look its best

| Setting | Recommended | Why |
|---|---|---|
| **Animations → Opening apps** | Hwalux | The window grows from the icon and returns to it |
| **Animations → Load the app on tap** | On | The app loads while its window grows, so it opens sooner. Needs the Hwalux service |
| **Animations → Speed** | Normal | The best balance. With *Gentle*, any jump is easier to notice |
| **Look → Hide the bar on the home screen** | On | The bar only shows inside apps |
| **System → Battery saver** | Off | With it on, the light stays still |
| Phone: screen refresh rate | The highest one | At 120 Hz the movement follows your finger more closely |
| Phone: power saving | Off | It can lower the refresh rate |

If you have turned off animations in the phone's accessibility or developer settings, Hwalux skips some effects too.

## How to move

| To… | Do this |
|---|---|
| Go to the home screen | Swipe up from the bar and let go. The window goes back to its icon |
| See recent apps | Swipe up and pause without lifting your finger |
| Switch to the previous app | Swipe sideways along the bar |
| Change your mind | Move your finger back down before letting go |

Swipe up from the center of the bar. On EMUI, the bottom corners belong to the assistant.

## If something looks wrong

| What you see | What to try |
|---|---|
| Square corners, or the window does not follow your finger | The service is off. Turn on step 3 again: some phones turn it off after restarting or updating |
| It works, and stops after a while | Check step 4 |
| The window fades away instead of reaching an icon | That app has no icon on the page you are looking at. Put it on the home screen or inside a folder |
| The bar looks white | **Look → Navigation bar** → *Translucent* |
| It is still not smooth | [Open an issue](../../../issues) with your phone model, its system version and the app where it happens |

## What about my privacy?

To draw the gesture, Hwalux takes an image of the app only when you swipe from the bar. Those of the last 4 apps are kept in memory, for half an hour at most, to show them when you switch between them. They are never saved or sent. More in [Privacy](../PRIVACY.md).
