# Privacy
Hwalux Launcher works on your phone. It has no accounts, ads, usage analytics or trackers, and we have no servers that receive your data.

## The only thing that leaves your phone
If weather is turned on, the app asks the Norwegian Meteorological Institute (MET Norway, api.met.no) for the forecast. It sends coordinates rounded to about 1 km, plus the app's name and version. As with any internet connection, that service also sees your IP address. Nothing is sent that says who you are. In Settings → Weather you can pick another source, Open-Meteo (api.open-meteo.com): that service then receives the same data instead of MET Norway. According to its terms, its logs may include the coordinates and are deleted after 90 days.
You can turn weather off or pick a city by hand in Hwalux settings, on the weather page. With weather off and no weather or map widget on the home screen, the app does not connect to the internet.
If you add the map widget, it downloads the drawing of your area from OpenFreeMap (tiles.openfreemap.org). That service receives which pieces of the map are requested, about 4 km across, the app's name and version, and your IP address; it does not receive your coordinates. The pieces are kept on the phone so they are not requested again. Tapping the map opens your maps app at the approximate area, and from there that app's policy applies.

## Location
It is optional and only approximate. It is used for the weather, for the map widget and to show the name of your area, which is looked up in a list of cities stored inside the app. Only the last area stays on the phone, so it doesn't have to be requested again.

## Notifications
Notification access is optional and is used for the numbers on the icons. The app counts how many notifications each app has; it doesn't store or send their content.
If you turn on the full-screen lock clock, it also shows them there, respecting whatever your phone hides on that screen. The same access shows what music is playing: the title, artist and cover art are shown on that screen and are not stored or sent.
If you turn on the notification panel (experimental), it shows what your notifications say while the phone is unlocked. They are read when it opens, stay only in memory and are forgotten when it closes. If you reply from it, the text goes to the app that sent the notification and to nobody else. When it opens it takes an image of the screen to show it blurred behind; it is neither saved nor sent. To change brightness, Android asks for the permission to modify system settings, which Hwalux uses only for that.

## Shizuku
It is optional. If you have it and allow it, Hwalux uses it once to give itself the permission to hide status bar icons. It runs nothing else with it.
## Gestures and accessibility
The accessibility service is optional and you turn it on yourself. It is used to draw the swipe-up gesture from the bar, to lock with a double tap, for the lock screen clock and for the music capsule. When you swipe, it takes an image of the app you are using to animate it; those of the last 4 apps are kept only in memory, for half an hour at most, and are never saved or sent. It also sees which screen is in front, to know when to act, and notices that the keyboard has come up, so that the image it animates does not include it. It doesn't read text or what you type.
If you choose banking apps in Settings → Permissions, Hwalux turns that service off when they open and back on when you return to the home screen, using the same permission that hides status bar icons. In that phone setting it only removes and restores its own entry, never other apps’ services. The list of apps you choose stays on the phone.

## Installed apps
The app sees which apps can be opened, because that is what it shows on the home screen, and notes how many times you open each one to suggest the ones you use most. That list and that count stay on the phone.

## Wallpaper photo and backups
If you choose a photo, a copy is kept inside the app and the part you frame is also set as the phone's wallpaper. Backups are files you create yourself and are saved wherever you choose. Neither is sent to anyone. If you turn on depth for the lock screen clock (only in the edition installed from the file), the person in the photo is cut out on the phone itself, offline; the photo doesn't leave it either.

## Calendar and notes
Showing your events in the calendar widget is optional and asks for permission. They are read on the phone to show them, and are neither stored nor sent.
The notes you write in Hwalux are kept only on your phone and are not sent to anyone. If you make a backup, they go inside that file, unencrypted: keep it somewhere you trust.

## Widgets from other apps
Widgets you add belong to their apps and follow those apps' own privacy policies.
Huawei's Gallery widget runs inside Hwalux and looks for your photos with Hwalux's permission. It is only requested if you add that widget, and you can say no. Hwalux doesn't look at, save or send those photos.

## Deleting your data
Uninstalling the app deletes everything it stores, except the backups you created, which you can delete like any other file. Permissions can be removed at any time in the phone's settings.

## Children
The app doesn't collect personal data from anyone, including minors.

## Changes and contact
If any of this changes, this text and its date will be updated. For any questions, open an issue on the project's GitHub page or, if you installed it from a store, use the contact on its listing.
