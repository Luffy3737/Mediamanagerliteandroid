MEDIA MANAGER (Android app) - how to get the APK

OPTION A - Android Studio (on a computer)
1. Install Android Studio. Unzip this folder.
2. File > Open > choose the MediaManager folder. Wait for Gradle sync.
3. Build > Build APK(s). Copy app-debug.apk to your phone and tap it to install.

OPTION B - GitHub builds it for you (no Android Studio)
1. Create a free GitHub account and a new repository.
2. Upload ALL the files and folders from this project (keep the folder structure,
   including the hidden .github folder). On a computer you can drag the folder into
   the repo page.
3. Open the repo > Actions tab > "Build APK" > wait ~5 min.
4. Open the finished run and download "MediaManager-APK" (a zip with app-debug.apk).
5. Unzip it on your phone and tap app-debug.apk to install.

ON YOUR REDMI NOTE 8
- Allow "Install unknown apps" for your browser/file manager when asked.
- MIUI may show a security scan screen: tap Continue / Install.
- Open the app and tap Allow to give it access to your media files.

The app reads your phone's media list directly. It copies nothing and uses no extra storage.
