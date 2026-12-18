# Skyfall

Skyfall operates Android apps by voice or text. The experiment asks whether a small on-device model and the accessibility tree can make everyday phone tasks feel fast on a Pixel 8 Pro. [REVIEW.md](REVIEW.md) covers the design, replay results and the remaining device tests. [SPEC.md](SPEC.md) records the original experiment.

## Try it

- “Open the clock and go to world clock”
- “Open Marc’s chat in WhatsApp and type how are you” with Marc visible in the chat list
- “Write a post on X saying how amazing Skyfall is”

These are English commands. The last two leave drafts. Speak “send message” or “click send” separately to send a message. The rest of a typing or post command belongs to the text. A separate five-second Cancel window precedes each write. Watch the preview and use Cancel if the name or text is wrong. Use a test chat for demos.

## Architecture

1. Resolve the next action against the foreground app and visible controls. Reobserve after navigation. Stop on an ambiguous recipient, missing editor or changed screen during confirmation.
2. Answer general screen descriptions with up to eight visible accessibility labels. Configured cloud vision can answer visual questions or read an empty tree.
3. For an unresolved navigation request, give an on-device selector a small numbered list of controls and allowed actions. Recheck its choice on a fresh tree. Only the app can execute actions.

`ActionSelector` is the model interface. The live baseline uses Gemma 4 E2B through LiteRT-LM with thinking off, a 2048-token context and constrained JSON. CPU is the default. Live GPU routing requires five successful JSON probes after loading the engine. Model weights stay outside the APK.

## Build

Java 17+ and Android SDK 35. LiteRT-LM 0.21.0 is Java 25 bytecode, so the build uses Android Gradle Plugin 9.5.3 and Gradle 9.6, whose D8 can dex it. Compose stays on the 2026.06 BOM, which still compiles against SDK 35.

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

The first launch is a short setup: turn on accessibility, allow the microphone, and download the model. Skip lands in the chat. Enable the service from **Settings** with **Turn on Skyfall**, then allow **Skyfall** in Accessibility settings. The status pill starts about a third of the way down the screen. Drag it to reposition it.

### Download Gemma 4 E2B

On the phone, open **Settings**. While the model is missing, tap **Download model** (about 2.5 GB; the screen says to use Wi-Fi) or **Import from file** for a `.litertlm` already on the device. A file under 100 MB is rejected, then Skyfall loads the file from the path below. The commands here are the computer-side alternative.

Accept the Gemma license on Hugging Face, then download `gemma-4-E2B-it.litertlm` from [`litert-community/gemma-4-E2B-it-litert-lm`](https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm) (about 2.5 GB):

```bash
pip install -U huggingface_hub
huggingface-cli download litert-community/gemma-4-E2B-it-litert-lm \
  gemma-4-E2B-it.litertlm --local-dir .
```

Or, with a token:

```bash
curl -L -H "Authorization: Bearer $HF_TOKEN" \
  -o gemma-4-E2B-it.litertlm \
  https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm
```

### Push the model

The app loads `getExternalFilesDir(null)/models/gemma-4-E2B-it.litertlm`:

```text
/sdcard/Android/data/dev.skyfall/files/models/gemma-4-E2B-it.litertlm
```

Install and launch the app once so the directory exists, then:

```bash
adb shell mkdir -p /sdcard/Android/data/dev.skyfall/files/models
adb push gemma-4-E2B-it.litertlm /sdcard/Android/data/dev.skyfall/files/models/gemma-4-E2B-it.litertlm
```

Android 14+ often rejects `adb push` into `Android/data`. The debug build also accepts the same file name under the app's internal files dir. Pipe it in as the app user (the shell can read `/data/local/tmp`; the app user can write its own files):

```bash
adb push gemma-4-E2B-it.litertlm /data/local/tmp/gemma-4-E2B-it.litertlm
adb shell run-as dev.skyfall mkdir -p files/models
adb shell "cat /data/local/tmp/gemma-4-E2B-it.litertlm | run-as dev.skyfall sh -c 'cat > files/models/gemma-4-E2B-it.litertlm'"
```

A file under 100 MB is treated as a truncated download. Reopen Skyfall. The model row should leave "missing" and warm for a few seconds (about 5–10s the first time). The accessibility service keeps the process, and the engine, alive.

## Run the five commands

Open **Settings**, then **Advanced**. Run all five, in order, with the phone unlocked:

| # | Utterance | Pass |
| --- | --- | --- |
| 1 | Open Settings and tap Network & internet | fast path, each step under 2s |
| 2 | Scroll down and then scroll up | fast path, each step under 2s |
| 3 | Open Clock and tap Alarm | fast path, each step under 2s |
| 4 | Go back | fast path, under 2s |
| 5 | What is on this screen? | quotes visible labels, with the result checked against the screen. Cloud answers require manual review |

The log line for each step is `path`, `ttft`, `total ms`, and pass/fail. Paths are `fast-path`, `gemma-4-e2b`, and `vlm-fallback`. **Copy JSON** writes `benchmark/last-run.json` under the app's external files dir and copies the same text. Ad hoc commands are excluded. Review results before sharing because a screen description can include private labels.

Voice uses the platform `SpeechRecognizer` (no extra speech binary). The text field is there for the same commands without talking.

### CPU vs GPU JSON self-test

In **Settings → Advanced**, run **JSON self-test** on CPU. Switch to GPU in **Settings** (the engine reloads) and run it again. Each of the five prompts must come back as valid tool JSON. If GPU fails validity or mangles digits, stay on CPU.

### Compare models

In **Settings → Advanced**, use **Compare models** for ten synthetic decisions per available selector on the selected backend. The test bypasses command rules and never touches other apps. It compares Gemma with a separate optional `models/andy-select-v2-2b.litertlm` conversion. A GGUF is a different file format. See [the review](REVIEW.md#model-comparison) for the GGUF probe and how to interpret the results.

## Vision fallback

In **Settings**, pick Gemini or an OpenAI-compatible endpoint, paste a key, and optionally set the model and base URL. The key is stored in app preferences and is not logged. A configured provider receives a screenshot, the question and a bounded tree for visual questions or an empty screen description. Screenshot calls use the accessibility service. Leave the key blank for local operation.

## What this repo checks without a phone

```bash
./gradlew testDebugUnitTest assembleDebug
```

Unit tests cover UI-tree compaction, fast-path routing (including synthetic Clock, WhatsApp and X replays), the tool-call JSON parser, the write-action detector, the benchmark judge, speech-recognizer error text, the status-pill position (so it stays off the back-gesture edges), and the release version check (versionCode comparison and GitHub release JSON). Loading Gemma and measuring the 2 second bar happens on the Pixel.

## Accessibility button and continuous voice

Tap the status pill, or the system accessibility button, to start listening from any app. Tap either one again to stop. The button keeps listening after each command until you say stop or para, tap Stop, or stay quiet for about 30 seconds. While you speak, the pill shows the recognizer's partial text under the state chip and grows with it, up to three lines and about 80% of the screen, still clear of the side edges. The final text stays for about two seconds while the command runs, then the pill shrinks back to the chip. The same text appears in the chat composer. Drag the pill to move it. × hides it until the accessibility button is pressed again. The service label is Skyfall. The non-focusable pill stays clear of the back-gesture edges. Keep it visible to allow writes.

On a Pixel: Settings → Accessibility → Skyfall, and turn the shortcut on as **Accessibility button**. After this update, turn Skyfall off and on once so the service label is read. The button is the person-shaped icon at the bottom of the screen. The same shortcut screen can use **Hold volume keys** or the accessibility gesture instead. Allow the microphone when Skyfall asks. With permission granted, a short-lived translucent activity starts the microphone foreground service from the shortcut. Granting permission still opens Skyfall. That service does not record audio itself. Speech uses the on-device recognizer when it returns words, and otherwise the default recognizer. The default recognizer may use the network. While a voice write is pending, Skyfall listens only for cancellation. Use the Cancel button if speech is unreliable.

"Open Bluetooth settings" (and the same shape for Wi-Fi, network, display, sound, battery, and location) opens that Settings screen directly. An unresolved launch can fall through to local navigation. Failed writes are never retried by a model.

## Updates

GitHub Actions (push to `main`, or **Run workflow**) runs the unit tests, signs a release APK, and publishes a GitHub Release. The tag is the versionCode. The workflow checks out full history and sets `SKYFALL_VERSION_CODE` from `git rev-list --count HEAD`, so the number is the commit count of the built commit and is the same on a local build of that commit. A build on a feature branch uses the `origin/main` count plus one, which matches the squash-merge commit on main. `SKYFALL_VERSION_NAME` defaults to `0.1.<versionCode>`.

Signing uses three repository secrets. The alias inside the keystore is `skyfall`. Without the secrets, a local release build stays unsigned. Do not commit the keystore or the passwords.

- `SKYFALL_KEYSTORE_BASE64`
- `SKYFALL_KEYSTORE_PASSWORD`
- `SKYFALL_KEY_PASSWORD`

On launch, and from **Check for updates** in Settings, the app calls `GET /repos/elartifice/Skyfall/releases/latest` with no token. Offline and rate limits stay quiet on that automatic check. A newer versionCode shows an **Update available** banner and **Update to vX**. The APK is downloaded into the app cache and installed with PackageInstaller. If Skyfall is not allowed to install unknown apps, the button opens that Settings screen first.

The Gemma file at `getExternalFilesDir()/models/gemma-4-E2B-it.litertlm` is not part of the update. The download path is the cache file `skyfall-update.apk`.

The first release-signed install cannot replace a debug-signed one:

1. Uninstall Skyfall. This deletes the downloaded model.
2. Install the release APK, and allow Skyfall under **Install unknown apps**.
3. Turn the accessibility service back on, and download the model again.

Later updates install from the button and leave the model in place.

## License

Code is MIT. `gemma-4-E2B-it.litertlm` is Gemma, under Google's Gemma license, and is not redistributed here.
