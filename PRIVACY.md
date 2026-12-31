# Privacy
Hwalux Launcher works on your phone. It has no accounts, ads, usage analytics or trackers, and we have no servers that receive your data.

## The only thing that leaves your phone
If weather is turned on, the app asks the Norwegian Meteorological Institute (MET Norway, api.met.no) for the forecast. It sends coordinates rounded to about 1 km, plus the app's name and version. As with any internet connection, that service also sees your IP address. Nothing is sent that says who you are. In Settings → Weather you can pick another source, Open-Meteo (api.open-meteo.com): that service then receives the same data instead of MET Norway. According to its terms, its logs may include the coordinates and are deleted after 90 days.
You can turn weather off or pick a city by hand in Hwalux settings, on the weather page. With weather and the new version notice off, and no weather or map widget on the home screen, the app does not connect to the internet.
If you add the map widget, it downloads the drawing of your area from OpenFreeMap (tiles.openfreemap.org). That service receives which pieces of the map are requested, about 4 km across, the app's name and version, and your IP address; it does not receive your coordinates. The pieces are kept on the phone so they are not requested again. Tapping the map opens your maps app at the approximate area, and from there that app's policy applies.
To tell you about a new version, the edition installed from GitHub asks that site (api.github.com) which one is the latest, once a day at most and only while you are using Hwalux. GitHub receives the app's name and version and your IP address, nothing else. It never downloads or installs anything by itself. You can turn it off in Settings → General or in the introduction.

## Location
It is optional and only approximate. It is used for the weather, for the map widget and to show the name of your area, which is looked up in a list of cities stored inside the app. Only the last area stays on the phone, so it doesn't have to be requested again.

## Notifications
Notification access is optional and is used for the numbers on the icons. The app counts how many notifications each app has; it doesn't store or send their content.
If you turn on the full-screen lock clock, it also shows them there, respecting whatever your phone hides on that screen.
By default the music widget stores just the latest song, a reduced cover image, artist, app and playback times in a private file on your phone, excluded from backups. Turn off “Remember the last song” to delete the file. The widget and capsule select music by player app.
If you enable glass banners, Hwalux displays important notifications while the phone is unlocked. The text stays in memory while displayed. With your permission, Hwalux turns off system banners and restores the previous setting when you disable this feature.
If you turn on the notification panel (experimental), it shows what your notifications say while the phone is unlocked. They are read when it opens, stay only in memory and are forgotten when it closes. If you reply from it, the text goes to the app that sent the notification and to nobody else. When it opens it takes an image of the screen to show it blurred behind; it is neither saved nor sent. To change brightness and to lock or unlock rotation, Android asks for the permission to modify system settings, which Hwalux uses only for those two things.
If you turn on the rotate button, Hwalux listens to the accelerometer while you use an app with rotation locked, only to know whether the phone is sideways. Those readings are neither saved nor sent.
The capsule can show timers, downloads and routes. It reads them from the notifications those apps keep up while they last; it neither saves nor sends them.
If you tap Record in the controls panel, Android asks for your consent each session. Hwalux records video only (no audio or microphone), saves it locally in Movies/Hwalux and shows a notification and capsule timer to stop it; nothing is sent.

## Shizuku
It is optional. If you have it and allow it, Hwalux uses it to give itself, once, the permission to hide status bar icons and to turn itself back on after your bank. It also uses it to change what you tap in the controls panel (Wi‑Fi, Bluetooth, data and others) and, while the Wi‑Fi window is open, to read which networks are nearby and which ones you have saved, to show them to you, and to connect to the one you choose. It doesn’t read their passwords, and network names are not saved and never leave the phone.
If you enable real window animations, EMUI recents or keeping an app live during a gesture, Shizuku starts a local helper to control window transitions and app tasks. It can also temporarily hide icons while the capsule is visible. The helper receives commands from Hwalux and uses window information in memory. You can turn these options off in System → Shizuku.
## Gestures and accessibility
The accessibility service is optional and you turn it on yourself. It is used to draw the swipe-up gesture from the bar, to lock with a double tap, for the lock screen clock and for the music capsule. When you swipe, it takes an image of the app you are using to animate it; those of the last 4 apps are kept only in memory, for half an hour at most, and are never saved or sent. It also sees which screen is in front, to know when to act, and notices that the keyboard has come up, so that the image it animates does not include it. It doesn't read text or what you type.
If you turn on volume from the side buttons, which is off by default, the service also receives key presses, because Android gives no way to ask for just those two. Hwalux only looks at the volume keys; any other key goes on its way without being read or saved. While that option is off, it doesn't ask for them.
If you choose banking apps in Settings → Permissions, Hwalux turns that service off when they open and back on when you return to the home screen, using the same permission that hides status bar icons. Without that permission it only turns it off, and you turn it on with the volume buttons or in Accessibility. In that phone setting it only removes and restores its own entry, never other apps’ services. The list of apps you choose stays on the phone.
To draw the signal icons, the controls panel checks whether there is Wi-Fi or mobile data and how strong it is. That neither identifies the network nor is saved.
The Bluetooth permission (nearby devices) is only requested if you tap its button in the controls panel. It lets the phone ask whether to turn it on or off; Hwalux doesn’t scan for devices or store which ones you have.

## Installed apps
The app sees which apps can be opened, because that is what it shows on the home screen, and notes how many times you open each one to suggest the ones you use most. That list and that count stay on the phone.

## Wallpaper photo and backups
If you choose a photo, a copy is kept inside the app and the part you frame is also set as the phone's wallpaper. Backups are files you create yourself and are saved wherever you choose. Neither is sent to anyone. If you turn on depth for the lock screen clock (only in the edition installed from the file), the person in the photo is cut out on the phone itself, offline; the photo doesn't leave it either.

## Calendar and notes
Showing your events in the calendar widget is optional and asks for permission. They are read on the phone to show them, and are neither stored nor sent.
The notes you write in Hwalux are kept only on your phone and are not sent to anyone. If you make a backup, they go inside that file, unencrypted: keep it somewhere you trust.

## Widgets from other apps
Widgets you add belong to their apps and follow those apps' own privacy policies.
The Photo widget keeps a smaller copy of the photo you choose inside the app. It asks for no permission to see the others, is left out of backups, is not sent, and is deleted when you remove the widget.
Huawei's Gallery widget runs inside Hwalux and looks for your photos with Hwalux's permission. It is only requested if you add that widget, and you can say no. Hwalux doesn't look at, save or send those photos.

## Smoothness measurement
If you turn it on in Settings → System → Smoothness, Hwalux counts late frames on its own screens, for three minutes at most. The report has the phone model, the Android and Hwalux versions, and those numbers; it doesn’t include your apps or notifications. It stays on the phone and only leaves if you copy or share it, after seeing all of it.

## Deleting your data
Uninstalling the app deletes everything it stores, except the backups you created, which you can delete like any other file. Permissions can be removed at any time in the phone's settings.

## Children
The app doesn't collect personal data from anyone, including minors.

## Changes and contact
If any of this changes, this text and its date will be updated. For any questions, open an issue on the project's GitHub page or, if you installed it from a store, use the contact on its listing.
