# Skyfall

Skyfall is a Kotlin app for controlling Android by voice, tested on a Pixel 8 Pro. You can open a WhatsApp chat, dictate a draft or ask what is on screen.

![Demo](docs/skyfall-demo.gif)

The short demo under `docs/` is the fast path on an emulator: a command to set a 7:15 alarm, the Clock screen after that alarm exists, and a command to open Bluetooth settings. Idle gaps were cut. See [Demo notes](#demo-notes).

Try the [six everyday Pixel journeys](docs/critical-user-journeys.md) for messaging, alarms, Maps, Calendar, Wi-Fi and a workout. See the [design and acceptance criteria](SPEC.md) for what each check measures.

## Install a test build

Use an ARM64 phone with Android 11 or newer. Download `skyfall.apk` from the [latest signed GitHub release](https://github.com/elartifice/Skyfall/releases/latest). Read the release notes first. Play Protect blocked version 0.1.16 during testing. If Android blocks the installation, keep Play Protect on and report the warning.

Skyfall uses Android accessibility to read screen content and operate controls. Enable it only if you trust the build. Start with a harmless command such as “Open Clock”. You can type commands without microphone access. Voice input, contact lookup, the local model and cloud vision have separate setup steps.

## Privacy and network access

Skyfall handles common actions through Android intents and accessibility controls. When the target is unclear, Andy-Select v2 2B can rank visible controls on the phone. The model is a separate download.

- Android handles speech recognition. If you enable system speech, the speech provider may receive audio.
- With vision configured, Skyfall can send your question and a screenshot to your chosen provider. A screenshot can include personal information.
- Contacts are optional. Skyfall checks them locally to resolve names, but searching in another app can share the search text with that app.
- The optional test report writes diagnostic metadata to a file you choose for up to 24 hours. Cloud files can sync and remain accessible after updates stop. Avoid sharing raw Developer screens, which can include private text.
- Other apps have their own network behavior. Review the recipient and content before sending.

## Try it on your phone

Open **Settings → Check for updates** to check for a newer signed release. Android asks you to approve each installation.

| Say this | Expected behavior |
| --- | --- |
| “Turn on my 8:30 AM alarm” | Opens Alarms from Home and looks for one existing matching alarm. Use a specific time with AM or PM. |
| “Start the stopwatch” → “Pause it” → “Reset it” | Uses Google Clock. An existing paused reading needs “Resume it”. Reset applies to the visible, paused stopwatch. |
| “Find the Eiffel Tower in Paris on Maps” | Shows the query for five seconds before opening Google Maps. Maps can send the search to Google. Cancel to keep it on the phone. Skyfall leaves navigation to you. |
| “Open the alarm clock” then “Turn on the first alarm” | Opens Alarms and checks the switch state. Repeating the command leaves it on. You can also name a visible time such as “Activate the 5:20 alarm”. |
| “Switch to world clock” | Selects Clock in Google Clock. |
| “Open the second chat” | Uses visible WhatsApp chat rows. For a name, say “Open Taylor’s chat”. If several names match, use a full name. |
| “Type how are you” | Fills the active message field immediately and leaves it unsent. |
| “Type how are you and send a message” | Types immediately, then starts the Send countdown. Tap **Cancel** or, for a voice command, say “cancel” to keep the draft. A changed draft stops the send. To dictate the words “and send a message” literally in typed commands, quote the entire message. |
| “Start a new post” then “Say hello world” | Opens the X editor and fills the draft. Publishing requires a separate “Post” instruction. |
| “Create a new event” | Opens the calendar app’s event form. You review and save it there. |
| “What’s on my screen?” | Reads visible labels locally when available. |

Keep the phone unlocked and the relevant screen visible. App versions, language and accessibility labels affect which controls Skyfall can identify. Watch the floating pill. **Fast** means built-in rules handled the command, **Local** means Andy-Select ran, and **Gemini** or **Cloud** means a hosted request started.

## How it works

1. Parse individual commands, preserving dictated text. Use Android intents for known app screens and accessibility for visible controls.
2. Run Andy-Select locally for unresolved navigation, scoring up to 40 relevant controls from a larger screen snapshot. Low confidence or a handoff stops the action. The model cannot supply draft text or authorize a guarded action.
3. Answer screen questions locally where possible. Optional vision can answer visual questions or suggest a visible control if you separately enable navigation hints.

### When an action runs

The fast path matches open, tap, type, scroll, and back against the accessibility tree before any model runs. After a clause succeeds it waits briefly for the next screen, outside the two-second fast-path budget.

Opening chats, typing and adjusting a time picker happen immediately. Explicitly named local actions, including Delete, can also run immediately. Skyfall blocks recognized payment actions. These checks rely on labels supplied by the app. Avoid sensitive workflows.

Recognized outbound actions such as Send, Post, reactions and direct Maps searches give you five seconds to cancel. A voice countdown counts only time when the recognizer is ready, so elapsed time can be longer. Tap **Cancel** for any countdown. For a spoken command you can also say “cancel”. Cancelling Send leaves the draft in place. Check the recipient and text before asking Skyfall to send.

### Local model

The APK excludes the [Andy-Select v2 2B weights](https://huggingface.co/corbanyax/andy-select-v2-2b-GGUF) (about 1.3 GB). The llama.cpp backend runs on four CPU threads with a 4,096-token context. It requires ARM64 dot product and i8mm support. The Pixel 8 Pro supports both.

## Status

Experimental. The demo is the deterministic fast path on an emulator, not a phone, and not the on-device model. Loading Andy-Select and measuring a step still has to happen on an arm64 phone. That measurement is pending.

## Quick start

Use a full Git checkout with its history. Gradle computes the version from the commit count and rejects a single-commit shallow clone. Install Java 17+, Android SDK 35, NDK 27.2.12479018 and CMake 3.22.1. The first build clones llama.cpp `b13465` into the ignored `third_party/` directory and cross-compiles the ARM64 JNI library.

```bash
export ANDROID_HOME="$HOME/android-sdk"   # or your SDK path
./gradlew testDebugUnitTest assembleDebug
```

Debug APK:

```text
app/build/outputs/apk/debug/app-debug.apk
```

## Install a debug build on a Pixel 8 Pro

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Use a separate test device for debug builds. Debug APKs use a local signing key and cannot replace a GitHub release in place. See [Updates](#updates).

On first launch, follow the accessibility setup or tap **Skip** to open the chat. To enable the service later, go to **Settings → Turn on Skyfall** and allow **Skyfall** in Android’s accessibility settings. Drag the floating pill to move it.

`adb shell am start -n dev.skyfall/.ui.MainActivity --es command 'Open Clock and tap Add alarm'` fills the chat composer. That is there because some emulator IMEs drop characters from `adb input text`.

### Download Andy-Select v2 2B

On the phone, open **Settings**. While the model is missing, tap **Download model** (about 1.3 GB; the screen says to use Wi-Fi) or **Import from file** for the `.gguf` already on the device. Skyfall checks the size and the published sha256 before it loads the file. An invalid import is rejected before it can replace an installed model. The app verifies the model again before loading it on a cold start. The commands here are the computer-side alternative.

Download `andy-select-v2-2b-Q4_K_M.gguf` from [`corbanyax/andy-select-v2-2b-GGUF`](https://huggingface.co/corbanyax/andy-select-v2-2b-GGUF):

```bash
pip install -U huggingface_hub
hf download corbanyax/andy-select-v2-2b-GGUF \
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

Reopen Skyfall. It checks the file size and SHA-256 before loading the model on the CPU. If the file fails verification, download it again from the linked model repository.

## Demo notes

Recorded on an API 35 Google APIs emulator (`sdk_gphone64_x86_64`, 720×1280) with no KVM, so the emulator is on TCG and SwiftShader. The clip is the emulator window plus one Clock framebuffer still, from the control screen this branch's chat composer replaces. `adb shell screenrecord` captured the Skyfall UI earlier in the session, then started returning zero frames, so the file in `docs/` is not a single `screenrecord` take.

What the file shows, in order:

1. Skyfall with the command `Open Clock and tap Add alarm and tap 7 and tap 15 and tap OK`, Accessibility on, fast path idle.
2. Clock's alarm list after that command had run: 8:30 AM, 9:00 AM, and **7:15 PM**. The picker uses the device's current AM/PM. The emulator was in the afternoon, so 7:15 landed as PM. This frame is a real `screencap` of Clock. The emulator window did not composite Clock's surface during the window recording, which is why it is a still.
3. Skyfall with the command `Open Settings and tap Connected devices and tap Connection preferences and tap Bluetooth and tap Use Bluetooth`.

Idle time between those shots was removed. The caption on the video says so. Nothing was sped up past cutting those gaps.

What this pass did not capture:

- The Bluetooth switch actually flipping. The command is the fast-path route (Settings → Connected devices → Connection preferences → Bluetooth → Use Bluetooth). The settings UI was not in the recording before the display pipeline stopped producing frames.
- A post being composed. The X app (ARM, via the emulator's native bridge) and Chrome on x.com both stopped on the logged-out welcome or a blank page. `ComposerActivity`, `twitter://post`, and `https://x.com/intent/tweet` did not show a compose box. A username field was not used as a substitute. The on-device model was not loaded.

The pass/kill bar for the five benchmark commands is in [SPEC.md](SPEC.md).

## Benchmark

Say them, or type them in the chat, with the phone unlocked:

| # | Utterance | Pass |
| --- | --- | --- |
| 1 | Open Settings and tap Network & internet | fast path, each step under 2s |
| 2 | Scroll down and then scroll up | fast path, each step under 2s |
| 3 | Open Clock and tap Alarm | fast path, each step under 2s |
| 4 | Go back | fast path, under 2s |
| 5 | What is on this screen? | visible labels locally, or a vision answer when a key is set and labels are sparse |

Paths are `fast-path`, `andy-select`, and `vlm-fallback`. **Copy diagnostics** in Settings → Developer copies routes, action categories, timings and outcomes. It excludes commands, prompts, draft text, visible labels and replies.

On Android 12 and newer, Skyfall tries Android’s on-device recognizer first. It needs a compatible recognizer and a local language pack. On Android 13 and newer you can check the pack in Settings. **Settings → Phone → Allow system speech** enables an optional system recognizer that may send audio to the speech provider. It is off by default. Existing preferences can persist across updates.

Settings → Developer records, for each command, the route, the exact prompt sent to Andy (including the screen list), the confidence and chosen action, and the result. These on-screen details can contain private text. The clipboard export only includes diagnostic metadata. Older exports already written to `benchmark/last-run.json` are left untouched.

## Vision fallback

Vision needs Android 14 or newer so Skyfall can capture just the active app window. On older versions local label reading remains available. In **Settings → Vision**, choose Gemini or an OpenAI-compatible HTTPS endpoint. Skyfall stores the key in app-private preferences and uses it to authenticate requests to the configured provider. A saved key enables requests about the current screen or a referenced visual object, and screen descriptions with too few labels. A request sends the question and a screenshot to your chosen provider. Screenshots may contain private content and provider charges may apply. Changing provider or base URL clears the key and disables hints.

The **Cloud navigation hints** option is off by default. If you enable it and local navigation fails, Skyfall can send the navigation instruction and screenshot for help. Only a suggestion matching a unique eligible visible control can appear. You decide whether to tap it. Leave the key blank for local screen processing.

## Tests

```bash
./gradlew testDebugUnitTest assembleDebug
```

Unit tests include synthetic Clock, messaging and X layouts, routing, prompt scoring, speech callbacks, write checks and stubbed vision responses.

For device tests use a dedicated ARM64 Android 15 Google Play emulator in English with Google Clock, Settings and two disabled sample alarms. The suite can operate a sample alarm and type into a local test form. Import Andy into the debug app to include real inference. Use the [emulator instructions](docs/critical-user-journeys.md#run-the-android-checks) to verify the target, run the suite and identify skipped checks.

## Accessibility button and continuous voice

Tap the status pill, or the system accessibility button, to start listening from any app. Tap either one again to stop. The button keeps listening after each command until you say stop or para, tap Stop, or stay quiet for about 30 seconds. Temporary speech errors retry with a delay. Repeated failures or a missing permission end listening with a message. While a command runs, voice accepts only cancellation. While you speak, the pill shows the recognizer's partial text under the state chip and grows with it, up to three lines and about 80% of the screen, still clear of the side edges. The final text stays for about two seconds while the command runs, then the pill shrinks back to the chip. The same text appears in the chat composer. Drag the pill to move it. × hides it until the accessibility button is pressed again. The service label is Skyfall. The pill stays off the top of the foreground app and clear of the left and right screen edges, and it does not take key focus, so the back gesture still goes to the app behind it.

On a Pixel, use **Settings → Accessibility → Skyfall** to enable the shortcut. Allow the microphone when you start a voice session. Skyfall starts a foreground service for that session and releases it on stop or timeout. Setup, system permissions and update approval require manual interaction. Skyfall cannot approve these steps through voice commands.

"Open Bluetooth settings" (and the same shape for Wi-Fi, network, display, sound, battery, and location) opens that Settings screen directly. A failed write or ambiguous chat or alarm selection stops the command.

## Updates

The in-app updater follows the latest published release. A newer source commit on `main` does not by itself mean a new APK is available.

GitHub Actions runs the unit tests, signs a release APK and checks its package, version and public certificate fingerprint against the existing release identity. A successful release workflow on `main` publishes a GitHub Release. It runs on pushes unless explicitly skipped, and can also be started with **Run workflow**. **Run workflow** on a feature branch creates an unpublished draft that stays off the in-app update feed. Existing tags and releases cannot be overwritten by this workflow. The tag is the versionCode. CI sets `SKYFALL_VERSION_CODE` to the commit count of the checked-out revision. Local Gradle builds without an override use the same count unless the count of `origin/main` is available and differs. In that case the code is the larger of the current commit count and the main count plus one. `SKYFALL_VERSION_NAME` defaults to `0.1.<versionCode>`.

Signing uses three repository secrets. The alias inside the keystore is `skyfall`, and the certificate is `CN=Skyfall Release`. A release build without those secrets fails. Debug keys are not used. Do not commit the keystore or the passwords.

- `SKYFALL_KEYSTORE_BASE64`
- `SKYFALL_KEYSTORE_PASSWORD`
- `SKYFALL_KEY_PASSWORD`

On launch, and from **Check for updates** in Settings, the app calls `GET /repos/elartifice/Skyfall/releases/latest` with no token. Offline and rate limits stay quiet on that automatic check. A newer versionCode shows an **Update available** banner and **Update to vX**. The APK is downloaded into the app cache. Skyfall verifies the GitHub asset URL, size and digest, package name, version and signing certificates before requesting explicit Android installer approval. If Skyfall is not allowed to install unknown apps, the button opens that Settings screen first.

The Andy-Select file at `getExternalFilesDir()/models/andy-select-v2-2b-Q4_K_M.gguf` is not part of the update. The download path is the cache file `skyfall-update.apk`.

Android checks the existing installation's signature. A debug build and a release build have different keys. Keep the existing installation if you see a signature mismatch. Uninstalling removes app data and model weights.

## License

Code is MIT. `andy-select-v2-2b-Q4_K_M.gguf` is not redistributed here. Its license is on the model card.
