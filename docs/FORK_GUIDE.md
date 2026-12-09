# Building and installing this fork (no coding needed)

You need a computer, a free GitHub account and an Android phone.

1. **Fork.** Open this repository on GitHub and press **Fork**. This makes your own copy.
2. **Change what you need.** Upload changed files with **Add file → Upload files** (drag the folders from an unzipped download), then **Commit changes**.
3. **Build.** Open the **Actions** tab. If asked, press the green button to enable workflows. A build called *Build Jarvis APK* starts by itself, or choose it and press **Run workflow**. The first build takes 20 to 45 minutes because it builds the offline model engine; later builds are much faster.
4. **Download.** When the build shows a green tick, open it and download **jarvis-debug-apk** from *Artifacts*. Unzip it and send the `.apk` file to your phone.
5. **Install.** The first time you must **uninstall any older Jarvis** first (the signing key changed). After that, updates install straight over the old app and keep your settings.
6. **Set up.** Open Jarvis, follow the setup, then open **Settings → Access and permissions** and turn every line ON:
   - *Phone control (Accessibility)*: lets Jarvis tap and type for you.
   - *Show over the lock screen and other apps*: lets the pop-up and unlock screen appear when the phone is locked.
   - *Full-screen pop-ups*, *Exact alarms* and *Keep Jarvis running in the background*.
7. **Teach it your voice** in **Settings → My voice**.

## After every update: reconnect phone control (once)

Android sometimes leaves Jarvis's phone control shown as **On** but not actually connected after the app is updated. Symptoms: "I can't control the phone yet", no unlock, no tapping. The fix takes ten seconds:

1. Open **Settings → Accessibility → Installed/Downloaded apps → Jarvis phone control**.
2. Switch it **Off**, then **On** again, and allow.
3. In Jarvis, **Settings → Access and permissions** shows **Phone control ON** within a few seconds.

Jarvis watches for this and sends a notification ("Phone control needs reconnecting") that takes you straight there. The **Test phone control** button shows exactly what Android and Jarvis each report.

**Make it automatic (optional, once):** connect the phone to a computer with USB debugging on and run

    adb shell pm grant com.jarvis.assistant android.permission.WRITE_SECURE_SETTINGS

From then on Jarvis switches its own phone control off and on again whenever it gets stuck (and right after every update), and can switch it on for you.

## Things worth setting up

- **Teach Jarvis my voice** (Settings → My voice): do *Thorough* once in a quiet place; it keeps improving by itself as you use it.
- **Scheduled tasks and reminders** (Settings → Access and permissions → Scheduled tasks and reminders): pick a date and time, type "call customer care" or "turn on Wi-Fi", and choose *Do it for me* or *Remind me*. Use *Run now* to test an entry.
- **Smart home** (same screen, "My voice commands"): a phrase plus a link, for example `turn on the fan` and your Home Assistant webhook address.
- **Gemini**: set Gemini as the default digital assistant in Android, then switch on "open Gemini" in Settings → My voice and press *Test opening Gemini now*. If nothing happens, tap the method button to try another way.

## If something doesn't work

- Open **Settings → Access and permissions**. A line showing OFF is the usual cause (for example "I can't control the phone yet" means Phone control is OFF).
- Try the thing that failed, then open **Settings → My voice → Share diagnostic log** and send the log to the person helping you.
- Some phone makers (Xiaomi, Oppo, Vivo, Realme, Samsung) stop background apps. Turn on *Keep Jarvis running in the background*, and in the phone's own settings allow *Autostart* / *No restrictions* for Jarvis.
