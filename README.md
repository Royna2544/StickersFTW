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

## License

[Apache License 2.0](LICENSE)
