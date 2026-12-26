# Translating CarLink

English is the source language. Every other language is welcome when somebody who speaks it well
translates it and checks it on a real screen. A driver reads these texts in a car, so a wrong or
unclear one is worse than an English one.

**The deal:** one pull request per language, and it names a **checker**: a person who speaks the
language well, has looked at the screens in it, and can be asked when texts change later. That can
be you. Please say in the pull request which device you looked at. Open an issue first, so two
people don't translate the same language. Machine translation alone is not enough.

A text you leave out shows in English. So an unfinished translation works, but please finish the
screens a driver sees most first: `carlink_strings_dashboard.xml` (Home) and `carlink_strings_setup.xml`.

## Add a language

1. Find your language's folder name: `values-fr` (French), `values-de` (German), `values-es`
   (Spanish), `values-pt-rBR` (Brazilian Portuguese; note the `r`), `values-b+sr+Latn` (Serbian in
   Latin letters). Use the plain language unless a country's version really differs.
2. Copy the English files that hold texts into it, with the same file names:

   | From | To |
   |---|---|
   | `app/src/main/res/values/carlink_strings*.xml` | `app/src/main/res/values-fr/` |
   | `app/src/main/res/values/carlink_engine_overrides.xml` | `app/src/main/res/values-fr/` |
   | `app/src/main/res/values/carlink_engine_theme.xml` (only its `<string>`, not the colours and styles) | `app/src/main/res/values-fr/` |
   | `carlink-core/src/main/res/values/carlink_core_strings.xml` | `carlink-core/src/main/res/values-fr/` |
   | `carlink-core/src/main/res/values/carlink_core_settings.xml` | `carlink-core/src/main/res/values-fr/` |

3. Delete every line with `translatable="false"`: names and values that stay as they are.
4. Translate the text between the tags. Never change a `name="…"`.
5. Run the check (below) and look at the screens.

That is all. The build finds the folder by itself: the APK then holds the language, Android's own
language list shows it (Android 13 and newer), and Settings › General › Language appears.

Don't touch anything in `vendor/`. The two engines (DiPlay for CarPlay, DiAuto for Android Auto)
have translations of their own. Those that exist for your language appear on the engines' few own
screens as soon as you add it; where CarLink words an engine text differently
(`carlink_engine_overrides.xml`), your text is used, or CarLink's English one until you have it.

## Rules for the texts

- **Values:** `%1$s`, `%2$d` and so on are filled in by the app (a phone's name, a number). Keep all
  of them, with their numbers. You may change their order: `%2$s … %1$s` is fine. Next to a value, a
  percent sign is `%%`: "Prêt : %1$d %%". A single `%` there crashes the screen.
  The comment above a text says what a value is.
- **Counts:** `<plurals>` needs every form your language uses for whole numbers. French and German:
  `one` and `other`. Polish: `one`, `few`, `many` and `other`. The check tells you which are missing.
  A form isn't only for its number: French uses `one` for 0 too, Russian also for 21 and 31. So keep the number
  (`%1$d`) in it unless your language uses `one` for 1 alone.
- **Apostrophes:** write `’` or `\'`. A plain `'` disappears. Also write `&amp;` for `&`, `&lt;` for `<`; `\n` is a new line.
- **Capitals:** lines written in CAPITALS in English are small headings; keep them so if your language does that.
- Don't join or split texts, and don't add explanations of your own. If an English text is unclear, ask in the issue.
- Call the driver by whatever form a car's own screen uses in your language, and use the same one everywhere.

**These stay as they are:** CarLink, CarPlay, Android Auto, Android, iPhone, iOS, Apple, Google,
DiPlay, DiAuto, zLink and other app names, Wi-Fi Direct, Bluetooth, USB, GPS, ADB, FFmpeg, OpenGL,
units such as fps, dB, ms and dp, and car brands. Write Wi-Fi as your language does. Names of menus
on the phone ("Settings › Bluetooth") must be exactly what the iPhone or Android phone shows in your
language: look on a phone. Names of CarLink's own settings must match your translation of them.

**Not translated, on purpose:** the connection log, its summary, and the issue reports CarLink
prepares. The developers read those, so they stay English in every language.

## Length

Many head units are 1024×600 or 800×480, with large text for the car. The screens have room for
about 30 % more than English; texts wrap where they can. Watch these:

| Text | Room |
|---|---|
| Titles and sentences after a failed connection (`carlink_home_error_*`) | title about 45 letters, sentence about 120 in English; 30 % more still fits |
| Buttons (Connect, Try again, Allow…) | 1 to 3 short words, about 20 letters |
| `carlink_home_line_*` (under the stops of Home's line) | about 12 letters |
| `carlink_home_chip_*`, `carlink_home_dock_*` and other labels in Home's bottom row | about 12 letters |
| Choices side by side (`carlink_settings_daynight_*`, `carlink_settings_size_*`, `carlink_settings_picture_*`) | about 10 letters |
| Row titles in Settings | about 30 letters, else they take two lines |
| Explanations | no limit, but say it in as few words as English |

When it doesn't fit, choose a shorter word rather than an abbreviation. If no word fits, say so in
the pull request: then the layout has to change.

## Build and look at it

[BUILDING.md](BUILDING.md) has the tools you need (JDK, Android SDK and NDK). Then:

```sh
python3 scripts/translation_missing.py fr                              # what isn't translated yet
./gradlew :app:testDebugUnitTest --tests '*.i18n.TranslationsTest'     # the check: names, values, plurals, apostrophes
./gradlew :app:assembleDebug                                           # app/build/outputs/apk/debug/
```

Install the APK on a tablet, a stereo or an emulator. It installs next to the normal CarLink. Choose
your language in Settings › General › Language, or leave it at "Same as the system" on a device in
your language. No phone is needed to see most screens. An emulator can take a small head unit's size:

```sh
adb shell wm size 1024x600 && adb shell wm density 160     # adb shell wm size reset; adb shell wm density reset
```

Look at least at: setup from start to end, Home (without a phone, connecting, after a failure), the
Phones, Network and Bluetooth lists, every Settings page with its sheets, Diagnostics, About, and the
floating switcher over CarPlay or Android Auto if you have a phone. Screenshots in the pull request help.

Pull requests aren't checked automatically: a maintainer runs these checks and the build before merging.
If you can't build it yourself, say so in the issue: a maintainer can run the check and send you an APK.

## Later changes

English texts change with new versions. A new text shows in English until you translate it. A changed
text keeps your old translation, so it can become wrong without anybody noticing. To see both, take
the commit of your last update:

```sh
python3 scripts/translation_missing.py fr
git diff <that commit> -- app/src/main/res/values carlink-core/src/main/res/values
```

Send the update as a pull request with only your language in it. When a text's meaning changes, whoever
changes the English one gives it a new `name` or removes the old translation, so no language says the
wrong thing. If a language has had no checker for a long time and is badly out of date, it may be removed.

## For developers

- Texts go in `values/` with the `carlink_` prefix; `HardCodedTextTest` finds the ones left in code.
- Whole sentences, never joined parts; number the values; `plurals` for counts; a comment where a
  word or value isn't clear without the screen; `translatable="false"` for names.
- Text for developers is read with `AppLanguage.english(context)`, also when it comes from a resource.
- Outside a screen, read texts from the application context (or a context `AppLanguage` wrapped):
  before Android 13 a plain service or receiver context speaks the system's language.
- `LongTextsTest` renders the main screens with texts about 30 % longer and fails when one is cut off.
- How it works: `carLinkLanguages` in `app/build.gradle.kts` reads the folders. `AppLanguage` in
  `:carlink-core` keeps the choice: Android's own per-app language from Android 13 on, before that a
  CarLink setting that the `:aa` process gets with its other settings. A change never restarts a
  running CarPlay or Android Auto; on Android 7 to 12 their screens take it the next time they open.
