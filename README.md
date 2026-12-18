# Skyfall

Skyfall is a small Kotlin app for a Pixel 8 Pro. It runs voice commands with a deterministic accessibility fast path, then on-device Andy-Select v2 2B, then an optional vision model.

The pass/kill bar is in [SPEC.md](SPEC.md).

## Try it on your phone

If you already have the GitHub release, open **Skyfall → Settings → Check for updates**. Tap **Update** and confirm the Android installer. If Android asks for permission, allow **Install unknown apps** for Skyfall, return to Skyfall and tap **Update** again. Keep the existing app installed to preserve your model and settings.

| Say this | Expected behavior |
| --- | --- |
| “Open the alarm clock” then “Turn on the first alarm” | Opens Alarms and checks the switch state. Repeating the command leaves it on. You can also name a visible time such as “Activate the 5:20 alarm”. |
| “Switch to world clock” | Selects Clock in Google Clock. |
| “Open the second chat” | Uses visible WhatsApp chat rows. For a name, say “Open Taylor’s chat”. If several names match, use a full name. |
| “Type how are you” | Shows the text for five seconds and fills the active message field. |
| “Type how are you and send a message” | Shows separate cancel windows for typing and sending. A changed draft stops the send. To dictate the words “and send a message” literally in typed commands, quote the entire message. |
| “Start a new post” then “Say hello world” | Opens the X editor and fills the draft. Publishing requires a separate “Post” instruction. |
| “Create a new event” | Opens the calendar app’s event form. You review and save it there. |
| “What’s on my screen?” | Reads visible labels locally when available. |

Keep the phone unlocked and the relevant screen visible. App versions, language and accessibility labels affect which controls Skyfall can identify. Use **Cancel** on the pill or say “stop” to interrupt a command. Tapping **Cancel** during a send countdown leaves an already typed draft in place.

## Architecture

1. Parse individual commands, preserving dictated text. Use Android intents for known app screens and accessibility for visible controls.
2. Run Andy-Select locally for unresolved navigation, scoring up to 40 relevant controls from a larger screen snapshot. Low confidence or a handoff stops the action. The model cannot supply draft text or authorize a guarded action.
3. Answer screen questions locally where possible. Optional vision can answer visual questions or suggest a visible control if you separately enable navigation hints.

Typing and recognized write controls such as Send, Post, Delete and Confirm get a five-second cancel window. Immediately before execution, Skyfall reads the active app again to check the control and draft. Recognized payment actions are blocked. These checks rely on labels supplied by the app. Review the countdown and avoid sensitive workflows.

`ActionModel` is the seam for the runtime. The fast path and the write safeguard do not know about llama.cpp.

The model is not in the APK. It is [andy-select-v2-2b-Q4_K_M.gguf](https://huggingface.co/corbanyax/andy-select-v2-2b-GGUF) (about 1.3 GB). llama.cpp runs it on the CPU, 4 threads, arm64 with dotprod and i8mm, so a Pixel 8 Pro can load it and a phone without i8mm cannot. Candidates share prompt state and common JSON prefixes within one step. Stop interrupts native scoring. Context is 4096 tokens.

## Build

Java 17+ and Android SDK 35, NDK 27.2.12479018, and CMake 3.22.1. The first build clones llama.cpp `b13465` into `third_party/` (gitignored) and cross-compiles the arm64 JNI library. Compose stays on the 2026.06 BOM, which still compiles against SDK 35.

```bash
export ANDROID_HOME="$HOME/android-sdk"   # or your SDK path
./gradlew testDebugUnitTest assembleDebug
```

Debug APK:

```text
app/build/outputs/apk/debug/app-debug.apk
```

## Install on a Pixel 8 Pro

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

A debug APK is signed with the machine that built it, so a later build from another machine will not install over it. Release builds share one key. See [Updates](#updates).

The first launch is a short setup: turn on accessibility, allow the microphone, and download the model. Skip lands in the chat. Enable the service from **Settings** with **Turn on Skyfall**, then allow **Skyfall** in Accessibility settings. The status pill rests in the lower middle of the screen. Drag it if you want it somewhere else.

### Download Andy-Select v2 2B

On the phone, open **Settings**. While the model is missing, tap **Download model** (about 1.3 GB; the screen says to use Wi-Fi) or **Import from file** for the `.gguf` already on the device. Skyfall checks the size and the published sha256 before it loads the file. A mismatch is deleted. The commands here are the computer-side alternative.

Download `andy-select-v2-2b-Q4_K_M.gguf` from [`corbanyax/andy-select-v2-2b-GGUF`](https://huggingface.co/corbanyax/andy-select-v2-2b-GGUF):

```bash
pip install -U huggingface_hub
huggingface-cli download corbanyax/andy-select-v2-2b-GGUF \
  andy-select-v2-2b-Q4_K_M.gguf --local-dir .
```

### Push the model

The app loads `getExternalFilesDir(null)/models/andy-select-v2-2b-Q4_K_M.gguf`:

```text
/sdcard/Android/data/dev.skyfall/files/models/andy-select-v2-2b-Q4_K_M.gguf
```

Install and launch the app once so the directory exists, then:

```bash
adb shell mkdir -p /sdcard/Android/data/dev.skyfall/files/models
adb push andy-select-v2-2b-Q4_K_M.gguf /sdcard/Android/data/dev.skyfall/files/models/andy-select-v2-2b-Q4_K_M.gguf
```

Android 14+ often rejects `adb push` into `Android/data`. The debug build also accepts the same file name under the app's internal files dir. Pipe it in as the app user (the shell can read `/data/local/tmp`; the app user can write its own files):

```bash
adb push andy-select-v2-2b-Q4_K_M.gguf /data/local/tmp/andy-select-v2-2b-Q4_K_M.gguf
adb shell run-as dev.skyfall mkdir -p files/models
adb shell "cat /data/local/tmp/andy-select-v2-2b-Q4_K_M.gguf | run-as dev.skyfall sh -c 'cat > files/models/andy-select-v2-2b-Q4_K_M.gguf'"
```

A file under 1 GB is treated as a truncated download. Reopen Skyfall. The model row should leave "missing" and load on the CPU. The accessibility service keeps the process, and the engine, alive.

## Run the five commands

Say them, or type them in the chat, with the phone unlocked:

| # | Utterance | Pass |
| --- | --- | --- |
| 1 | Open Settings and tap Network & internet | fast path, each step under 2s |
| 2 | Scroll down and then scroll up | fast path, each step under 2s |
| 3 | Open Clock and tap Alarm | fast path, each step under 2s |
| 4 | Go back | fast path, under 2s |
| 5 | What is on this screen? | visible labels locally, or a vision answer when a key is set and labels are sparse |

Paths are `fast-path`, `andy-select`, and `vlm-fallback`. **Copy JSON** in Settings → Developer writes `benchmark/last-run.json` under the app's external files dir and copies the same text.

Voice tries Android’s on-device recognizer first. If the language pack is unavailable, the pill indicates a switch to system speech, which may use the network. The text field works without the microphone.

## Vision fallback

In **Settings → Vision**, choose Gemini or an OpenAI-compatible HTTPS endpoint. A saved key enables requests for visual questions and screen descriptions with too few labels. A request sends the question and a screenshot to your chosen provider. Screenshots may contain private content and provider charges may apply. Changing provider or base URL clears the key and disables hints.

**Cloud navigation hints** is off by default, including after an upgrade. If you enable it and local navigation fails, Skyfall can send the navigation instruction and screenshot for help. Only a suggestion matching a unique eligible visible control can appear. You decide whether to tap it. Leave the key blank for local screen processing.

## What this repo checks without a phone

```bash
./gradlew testDebugUnitTest assembleDebug
```

Unit tests include synthetic Clock, messaging and X layouts, routing, prompt scoring, speech callbacks, write checks and stubbed vision responses.

For device tests, use a dedicated ARM64 Android 15 Google Play emulator in English with Google Clock, Settings and two disabled sample alarms. The suite temporarily enables Skyfall accessibility, operates a sample alarm, and types into a local test form. Import Andy into the debug app first to include real inference. Check instrumentation status for skipped prerequisites.

```bash
./gradlew assembleDebug assembleDebugAndroidTest
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -r dev.skyfall.test/androidx.test.runner.AndroidJUnitRunner
```

## Accessibility button and continuous voice

Tap the status pill, or the system accessibility button, to start listening from any app. Tap either one again to stop. The button keeps listening after each command until you say stop or para, tap Stop, or stay quiet for about 30 seconds. Temporary speech errors retry with a delay. Repeated failures or a missing permission end listening with a message. While a command runs, voice accepts only cancellation. While you speak, the pill shows the recognizer's partial text under the state chip and grows with it, up to three lines and about 80% of the screen, still clear of the side edges. The final text stays for about two seconds while the command runs, then the pill shrinks back to the chip. The same text appears in the chat composer. Drag the pill to move it. × hides it until the accessibility button is pressed again. The service label is Skyfall. The pill stays off the top of the foreground app and clear of the left and right screen edges, and it does not take key focus, so the back gesture still goes to the app behind it.

On a Pixel: Settings → Accessibility → Skyfall, and turn the shortcut on as **Accessibility button**. The button is the person-shaped icon at the bottom of the screen. The same shortcut screen can use **Hold volume keys** or the accessibility gesture instead. Allow the microphone when Skyfall asks. Android 14 and 15 only let a background app open the mic after a microphone foreground service is started while an activity of ours is visible. Skyfall starts that service from the chat screen, and keeps it running, so later taps on the accessibility button do not bring the chat forward. The service does not record audio itself.

"Open Bluetooth settings" (and the same shape for Wi-Fi, network, display, sound, battery, and location) opens that Settings screen directly. A failed write or ambiguous chat or alarm selection stops the command.

## Updates

GitHub Actions (push to `main`, or **Run workflow**) runs the unit tests, signs a release APK, and publishes a GitHub Release. The tag is the versionCode. The workflow checks out full history and sets `SKYFALL_VERSION_CODE` from `git rev-list --count HEAD`, so the number is the commit count of the built commit and is the same on a local build of that commit. A build on a feature branch uses the `origin/main` count plus one, which matches the squash-merge commit on main. `SKYFALL_VERSION_NAME` defaults to `0.1.<versionCode>`.

Signing uses three repository secrets. The alias inside the keystore is `skyfall`, and the certificate is `CN=Skyfall Release`. A release build without those secrets fails. Debug keys are not used. Do not commit the keystore or the passwords.

Settings → Developer records, for each command, the route, the exact prompt sent to Andy (including the screen list), the confidence and chosen action, and the result. Traces can contain command text, drafts and visible labels. Review them before sharing. **Copy JSON** writes that trace to `benchmark/last-run.json` and the clipboard.

- `SKYFALL_KEYSTORE_BASE64`
- `SKYFALL_KEYSTORE_PASSWORD`
- `SKYFALL_KEY_PASSWORD`

On launch, and from **Check for updates** in Settings, the app calls `GET /repos/elartifice/Skyfall/releases/latest` with no token. Offline and rate limits stay quiet on that automatic check. A newer versionCode shows an **Update available** banner and **Update to vX**. The APK is downloaded into the app cache and installed with PackageInstaller. If Skyfall is not allowed to install unknown apps, the button opens that Settings screen first.

The Andy-Select file at `getExternalFilesDir()/models/andy-select-v2-2b-Q4_K_M.gguf` is not part of the update. The download path is the cache file `skyfall-update.apk`.

The first release-signed install cannot replace a debug-signed one:

1. Uninstall Skyfall. This deletes the downloaded model.
2. Install the release APK, and allow Skyfall under **Install unknown apps**.
3. Turn the accessibility service back on, and download the model again.

Later updates install from the button and leave the model in place.

## License

Code is MIT. `andy-select-v2-2b-Q4_K_M.gguf` is not redistributed here. Its license is on the model card.
