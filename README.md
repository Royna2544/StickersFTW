# Stickers FTW

Stickers FTW is an Android app for importing Telegram sticker packs into WhatsApp. You can also create packs from photos and videos and publish them to either app. Sticker conversion runs on your device.

## Translate the app

[Help translate Stickers FTW on Weblate](https://hosted.weblate.org/projects/stickersftw/). Choose your language and submit a translation for review. A fluent human reviewer checks each translation before it goes to GitHub. If you’d like to help review a language, see the [contributor guide](CONTRIBUTING.md).

## Build

Use JDK 21 and install the Android SDK, NDK and CMake versions listed in [the app build configuration](app/build.gradle.kts). Initialize the libwebp submodule before building.

```sh
git submodule update --init --recursive
bash gradlew assembleDebug
```

The APK is in `app/build/outputs/apk/debug/`.

## Sync with Google Drive

Settings has an option to keep the same packs on several devices. It stores them in each user's own Google Drive, in a hidden folder only this app can open, so there is no server to run. Packs from Telegram are saved as links and downloaded again on each device. Packs made in the app are saved as finished stickers.

Google identifies the app by its package name and signing certificate, not by a key in the code. A build signed with a different key therefore needs its own setup in the [Google Cloud console](https://console.cloud.google.com/):

1. Create a project and enable the Google Drive API.
2. In Google Auth Platform, set the app name and contact email, choose the External audience, and add the scope `https://www.googleapis.com/auth/drive.appdata`.
3. Create an OAuth client of type Android with the package name `com.royna.ftw` and the SHA-1 of the signing certificate. `bash gradlew signingReport` prints it.
4. Publish the app under Audience. In testing mode only listed users can sign in, and they have to do so again every seven days.

Nothing from the console goes into the source code.

## License

[Apache License 2.0](LICENSE)
