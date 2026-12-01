# Lumen: a Quest browser with Firefox add-ons and a Claude panel

Lumen runs on GeckoView, the engine inside Firefox for Android. It gives you:

- **Tabs, bookmarks, history and downloads.** Downloads go to your Quest's Downloads folder.
- **Firefox add-ons.** uBlock Origin, Dark Reader, Bitwarden, SponsorBlock and others install from Mozilla's add-on site. Each add-on's toolbar button and pop-up works.
- **A Claude panel** docked on the right. It's claude.ai, signed in to your own account, and file uploads work.
- **Send to Claude** (the paper-plane button). It quotes your highlighted text, or the page's title and link if nothing is highlighted, and puts it in Claude's message box.
- **Desktop or mobile site mode**, set from the ⋮ menu. Desktop is the default.

> The official "Claude in Chrome" extension can't run here. Anthropic only supports it in desktop Google Chrome, so Lumen builds Claude in instead. Claude can't click around pages for you the way that extension does.

---

## 1. Build the APK (on your PC)

1. Install **Android Studio** (free) from developer.android.com/studio.
2. Choose **File → Open** and pick this `LumenBrowser` folder.
3. Let Gradle sync. The first sync downloads GeckoView, which is about 100 MB, so it takes a few minutes.
4. Choose **Build → Build App Bundle(s) / APK(s) → Build APK(s)**.
5. Click **locate** in the popup. Your file is `app/build/outputs/apk/debug/app-debug.apk`.

From a terminal you can run `./gradlew assembleDebug` instead (`gradlew.bat assembleDebug` on Windows).

## 2. Put it on the Quest

1. On your phone, open the **Meta Horizon app → Devices → your headset → Headset settings → Developer mode** and turn it on.
2. Plug the Quest into your PC with USB-C and choose **Allow USB debugging** in the headset.
3. Install with either option:
   - **SideQuest:** drag `app-debug.apk` onto the SideQuest window.
   - **adb:** run `adb install -r app-debug.apk`.
4. In the headset, open **Library**, switch the filter to **Unknown Sources**, and launch **Lumen**.

## 3. First run

1. Sign in to Claude in the right-hand panel. A Google sign-in opens in a new tab and returns you to the panel.
2. Tap the puzzle-piece button, then **Get add-ons**. Open an add-on's page and choose **Add to Firefox** or **Download file**. Lumen asks for permission and then installs it.
3. Highlight text on any page and tap the paper plane to send it to Claude.

---

## If something goes wrong

| Problem | Fix |
|---|---|
| Gradle error about `compileSdk` or GeckoView needing a newer SDK | Raise `compileSdk` in `app/build.gradle.kts` to the version the error names, and accept Android Studio's offer to update the Android Gradle Plugin. |
| A GeckoView method "overrides nothing" or is unresolved | Mozilla occasionally renames API methods. Pin an earlier GeckoView in `app/build.gradle.kts` (pick one from maven.mozilla.org/maven2/org/mozilla/geckoview/geckoview/), or send me the error. |
| Send to Claude only copies the text | Claude's page wasn't ready or its layout changed. Paste the text yourself. The editor selectors are in `app/src/main/assets/bridge/content.js`. |
| An add-on won't install | GeckoView only accepts add-ons signed by Mozilla, which covers everything on addons.mozilla.org. |

## Project layout

```
app/src/main/java/com/lumen/browser/
  MainActivity.kt   tabs, toolbar, Claude panel, add-ons, downloads, menu
  Prompts.kt        page dialogs, <select> pickers, file uploads
  Store.kt          bookmarks, history, settings
app/src/main/assets/bridge/   built-in helper add-on (selection → Claude)
app/src/main/res/             layout, Catppuccin Mocha colors, icons
```
