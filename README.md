# Skyfall

Skyfall is a small Kotlin app for a Pixel 8 Pro. It runs voice commands with a deterministic accessibility fast path, then on-device Gemma 4 E2B, then an optional vision model.

The pass/kill bar is in [SPEC.md](SPEC.md).

## Architecture

```
utterance
  -> split on "and then" / "then" / "and tap|open|scroll|..."
  -> each clause
       obvious?  fast-path   tap a visible label, type, send, scroll, back, openApp
       pixels?    vlm-fallback   only if you saved an API key
       else       gemma-4-e2b    one tool call, thinking off
write action (type, or a tap labeled Send / Delete / Pay / Confirm / Submit)
  -> 5 second countdown on the status pill
  -> Cancel does nothing
```

Tool arguments stay at one or two: `tap(nodeId)`, `scroll(direction)`, `type(nodeId, text)`, `back()`, `openApp(name)`, `answer(text)`.

`AgentModelBackend` is the seam for another runtime (Hexagon, Tensor G5). The fast path, safeguard, and benchmark do not know about LiteRT.

The model is not in the APK. CPU is the default: Mali-G715 on Tensor G3 has corrupted digits and punctuation in LiteRT-LM JSON. Thinking is off. Context is capped at 2048 tokens so the 2.5 GB weights fit a 12 GB phone.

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

The first launch is a short setup: turn on accessibility, allow the microphone, and download the model. Skip lands in the chat. Enable the service from **Settings** with **Turn on Skyfall**, then allow **Skyfall** in Accessibility settings. The status pill rests in the lower middle of the screen. Drag it if you want it somewhere else.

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
| 5 | What is on this screen? | non-empty answer from Gemma, or from the vision model if the tree is empty and a key is set |

The log line for each step is `path`, `ttft`, `total ms`, and pass/fail. Paths are `fast-path`, `gemma-4-e2b`, and `vlm-fallback`. **Copy JSON** writes `benchmark/last-run.json` under the app's external files dir and copies the same text.

Voice uses the platform `SpeechRecognizer` (no extra speech binary). The text field is there for the same commands without talking.

### CPU vs GPU JSON self-test

In **Settings → Advanced**, run **JSON self-test** on CPU. Switch to GPU in **Settings** (the engine reloads) and run it again. Each of the five prompts must come back as valid tool JSON. If GPU fails validity or mangles digits, stay on CPU.

## Vision fallback

In **Settings**, pick Gemini or an OpenAI-compatible endpoint, paste a key, and optionally set the model and base URL. The key is stored in app preferences and is not logged. Vision runs only when the accessibility tree is too thin to answer, or the question is about color, a photo, or an image. Screenshot calls use the accessibility service.

## What this repo checks without a phone

```bash
./gradlew testDebugUnitTest assembleDebug
```

Unit tests cover UI-tree compaction, fast-path routing (including the five commands, without calling a model), the tool-call JSON parser, the write-action detector, the benchmark judge, speech-recognizer error text, the status-pill position (so it stays off the back-gesture edges), and the release version check (versionCode comparison and GitHub release JSON). Loading Gemma and measuring the 2 second bar happens on the Pixel.

## Accessibility button and continuous voice

Tap the status pill, or the system accessibility button, to start listening from any app. Tap either one again to stop. The button keeps listening after each command until you say stop or para, tap Stop, or stay quiet for about 30 seconds. A speech error does not end the session. While you speak, the pill shows the recognizer's partial text under the state chip and grows with it, up to three lines and about 80% of the screen, still clear of the side edges. The final text stays for about two seconds while the command runs, then the pill shrinks back to the chip. The same text appears in the chat composer. Drag the pill to move it. × hides it until the accessibility button is pressed again. The service label is Skyfall. The pill stays off the top of the foreground app and clear of the left and right screen edges, and it does not take key focus, so the back gesture still goes to the app behind it.

On a Pixel: Settings → Accessibility → Skyfall, and turn the shortcut on as **Accessibility button**. After this update, turn Skyfall off and on once so the service label is read. The button is the person-shaped icon at the bottom of the screen. The same shortcut screen can use **Hold volume keys** or the accessibility gesture instead. Allow the microphone when Skyfall asks. Android 14 and 15 only let a background app open the mic after a microphone foreground service is started while an activity of ours is visible. Skyfall starts that service from the chat screen, and keeps it running, so later taps on the accessibility button do not bring the chat forward. The service does not record audio itself. Speech uses the on-device recognizer when it returns words, and otherwise the default recognizer. Errors show on the pill in plain words and listening continues.

"Open Bluetooth settings" (and the same shape for Wi-Fi, network, display, sound, battery, and location) opens that Settings screen directly. If a fast-path action fails, that step is handed to Gemma.

## Updates

GitHub Actions (push to `main`, or **Run workflow**) runs the unit tests, signs a release APK, and publishes a GitHub Release. The tag is the versionCode. The workflow checks out full history and sets `SKYFALL_VERSION_CODE` from `git rev-list --count HEAD`, so the number is the commit count of the built commit and is the same on a local build of that commit. A build on a feature branch uses the `origin/main` count plus one, which matches the squash-merge commit on main. `SKYFALL_VERSION_NAME` defaults to `0.1.<versionCode>`.

Signing uses three repository secrets. The alias inside the keystore is `skyfall`, and the certificate is `CN=Skyfall Release`. A release build without those secrets fails. Debug keys are not used. Do not commit the keystore or the passwords.

Settings → Developer records, for each command, the route, the exact prompt sent to Gemma (including the screen list), Gemma's raw output, the parsed action, and the result. **Copy JSON** writes that trace to `benchmark/last-run.json` and the clipboard.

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
