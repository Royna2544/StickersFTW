# Translating Stickers FTW

## Translate on Weblate

Open [Stickers FTW on Weblate](https://hosted.weblate.org/projects/stickersftw/), select **Android** and choose your language. If the language is missing, use **Start new translation**. Save your work for review. A suggestion or a saved draft still needs approval.

A fluent human reviewer checks the wording, placeholders and plural forms before marking a string **Approved**. A machine-assisted draft needs the same review. If you want to review translations, contact the project maintainers through Weblate and mention the languages you can review.

## Work offline

Download the current translation from Weblate before editing an existing language. You can work in a text editor or Android Studio. Before uploading your changes to Weblate as suggestions, remove untouched template entries and check that you haven’t overwritten anyone else’s work.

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

1. Keep **Enable reviews** on for every language and set the [translation quality filter](https://docs.weblate.org/en/latest/admin/projects.html#translation-quality-filter) to **Only include approved translations**. A language override that disables reviews also bypasses the filter. Grant approval rights only to trusted human reviewers for their languages. Keep automatic approvals off.
2. Review each changed string in context, including all plural forms. Recheck edits after approval. Leave unfinished entries out of the translation file so Android uses the English fallback.
3. Review the Weblate pull request against `main`. Verify that it contains only the expected locale files and approved changes. Route translations submitted directly on GitHub through Weblate for review. Avoid editing translations in the pull request after review.
4. Wait for Android CI and test the debug build. Use the app language setting on Android 13 or newer, or change the device language on older versions. Check My Packs, import and edit flows, dialogs and notifications. A maintainer merges the pull request after these checks.

Run the Android checks locally with the SDK and native tools installed.

```sh
git submodule update --init --recursive
bash gradlew :conversion-core:test :app:testDebugUnitTest lintDebug assembleDebug
```

The build discovers languages from Android resources. No manual locale list or manifest change is needed.
