# Translating Stickers FTW

Community translations use GitHub pull requests. You can translate in a text editor or Android Studio, and a second speaker can review the changes directly on GitHub.

## Start a language

Check [the resource folders](app/src/main/res) and open pull requests for work in your language. For an existing language, edit its `strings.xml` in place.

For a new language, run this command from the repository root with Python 3.8 or newer. Replace `es` with the Android locale qualifier, such as `pt-rBR` for Brazilian Portuguese or `b+zh+Hant` for Traditional Chinese.

```sh
python3 tools/translation_template.py es
```

The command creates `app/src/main/res/values-es/strings.xml` from the [English source](app/src/main/res/values/strings.xml). It skips entries marked `translatable="false"` and refuses to overwrite existing work. You can also add a language in [Android Studio’s Translations Editor](https://developer.android.com/studio/write/translations-editor). Check plural groups in the XML file.

## Translate the text

- Keep resource names unchanged. Keep Stickers FTW, Telegram, Telegram X, WhatsApp, bot handles, commands such as `/start`, and example URLs intact.
- Keep numbered placeholders such as `%1$s`, `%2$d`, `%1$.1f`, and `%2$02d`. You can change their order. Use `%%` for a literal percent sign in a formatted string.
- Use the [plural forms for your language](https://developer.android.com/guide/topics/resources/string-resource#Plurals). Always include `other`. Check counts such as 0, 1, 2, 5, and 21.
- Preserve quoted leading spaces in pack suffixes. Escape XML characters such as `&amp;` and Android apostrophes such as `\'`.
- Translate accessibility labels, notifications, and errors too. English is the fallback for omitted entries. Flag gaps for the reviewer instead of copying untranslated English into the released file.

## Review and merge

1. Open a pull request against `main` for one language. Name the locale and list the screens you checked. Include screenshots if text might be clipped.
2. Have another fluent speaker review the actual wording, including any machine-assisted draft. Ask them to record approval on the final diff. Review later edits again.
3. Check the Android CI results. The workflow runs lint, unit tests, and a debug build. To run the Android checks locally with the SDK and native tools installed, use the commands below.
4. Test the build using the app language setting on Android 13 or newer, or change the device language on older versions. Check the pack list, import and edit flows, dialogs, and notifications. A maintainer merges after the language review and CI pass.

```sh
git submodule update --init --recursive
bash gradlew :conversion-core:test :app:testDebugUnitTest lintDebug assembleDebug
```

The build discovers languages from Android resources. No manual locale list or manifest change is needed.
