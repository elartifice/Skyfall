# Skyfall

Skydive, but open source, and for your phone. Experiment #1 asks a narrow question: can a small Kotlin app on a Pixel 8 Pro run real multi-step voice commands by settling each step on the accessibility tree with no model, asking an on-device model only to pick an element when that fails, and reaching for an optional vision model only for pixels?

The pass/kill bar is in [SPEC.md](SPEC.md).

## Architecture

```
utterance
  -> CommandParser      what the words mean, as ordered steps        (no screen, no model)
  -> for each step:
       observe          the foreground app's accessibility tree
       Resolver         which element, field or app that step means  (no model)
       not there yet?   the last action is still landing: look again, for up to ~4 s
       still nothing?   the model picks from a numbered list         (one short line)
       hold             a tap on Send / Post / Pay / Delete waits 5 s on the pill
       act, then wait for the screen to change
```

A step that fails ends the command. Nothing later in the sentence runs on a screen it was not meant for.

**The deterministic path does the work.** "Open stopwatch" inside Clock is a tab, "open Marc's chat" is a row, "type how are you" goes to the focused field, "send" is the control whose resource name is `send`, and "write a post on X saying hello" is three steps that stop with the text in the editor. None of these reaches a model. The only per-app knowledge is the `Control` enum in [`CommandParser.kt`](app/src/main/java/dev/skyfall/core/CommandParser.kt): a handful of resource names and labels for Send and Compose.

**The model is a selector, not an author.** It is shown the screen as numbered lines and answers with one of `tap <id>`, `type <id> "<text>"`, `scroll up|down`, `back`, `open "<app>"`, `read <id>…`, `done`. Where the runtime supports it the reply is constrained to that grammar and to the ids on screen. Every reply is checked before anything happens: the id must exist, a typed text must be words the user said, and a question is answered with `read`, which quotes the screen instead of writing prose. An answer whose numbers or quoted words are not on the screen is dropped and the screen is read out instead.

```
app: WhatsApp · keyboard up
[1] button "Navigate up"
[2] item "Marc" — online
…
[13] field "how are you" {focused}
[14] button "Attach"
[15] button "Send"
goal: send it
```

**Two seams.** [`TextModel`](app/src/main/java/dev/skyfall/core/Models.kt) is the runtime: a prompt (and optionally one image) in, text out. LiteRT-LM implements it; llama.cpp or an NPU runtime would implement the same three members. [`ModelFormat`](app/src/main/java/dev/skyfall/core/ModelFormat.kt) is what to say to a model and how to read its reply. `TreeSelectFormat` is the numbered list above. `PointActionFormat` reads a screenshot model's reply (reasoning, then a JSON action with a point on a 0 to 1000 grid) and snaps the point to the accessibility node under it, so the same executor and the same Send hold apply. No screenshot runtime ships yet.

The model is not in the APK. CPU is the default: Mali-G715 on Tensor G3 has corrupted digits in LiteRT-LM output. Thinking is off, sampling is greedy, a reply is capped at 64 tokens, and context is capped at 2048 tokens so the 2.5 GB weights fit a 12 GB phone.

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

The first launch is a short setup: turn on accessibility, allow the microphone, and download the model. Skip lands in the chat. Enable the service from **Settings** with **Turn on Skyfall**, then allow **Skyfall** in Accessibility settings. The status pill appears at the top of the screen.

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

Open **Settings**, then **Advanced**. Run all five, in order, with the phone unlocked. Four of them are multi-step.

| # | Utterance | Pass |
| --- | --- | --- |
| 1 | Open Settings and tap Network & internet | two steps, no model, each under 2s |
| 2 | Open the clock and go to world clock | opens Clock, taps the tab, no model, each under 2s |
| 3 | Open Clock and open stopwatch and then go back | three steps, no model, each under 2s |
| 4 | Write a post on X saying hello from Skyfall | opens X, starts a post, types the text, and stops. Nothing is posted |
| 5 | What is on this screen? | an answer made only of text that is on the screen |

The log line for each step is `path`, `wait`, `ttft`, `total ms`, and pass/fail. Paths are `fast-path`, the model's name (`gemma-4-e2b` by default), and `vlm-fallback`. `wait` is the time spent waiting for the previous action to show up, and is not part of the step's 2 seconds. Command 4 needs X installed and signed in.

Voice uses the platform `SpeechRecognizer` (no extra speech binary). The text field is there for the same commands without talking.

### Model benchmark

**Settings → Advanced → Run model benchmark** sends ten goals over the seven saved screens in `app/src/main/assets/screens`, one at a time, straight to the loaded model and grades the one line it answers. Nothing on the phone is tapped, so the input is identical every time. Use it to compare:

- **CPU and GPU.** Run it, switch to GPU in **Settings** (the engine reloads), run it again. A backend that corrupts digits shows up as ids that are not on the screen. If GPU is not clean, stay on CPU.
- **Two models.** **Import from file** accepts any `.litertlm` file; its file name labels the results.

A model meets the bar at 7 of 10 right, each within 3 seconds. The result line also carries prompt and reply token counts and tokens per second from the runtime. The ten screens are the files in [`app/src/main/assets/screens`](app/src/main/assets/screens). In the app, eight of those ten decisions are settled without a model; the benchmark measures the model alone.

### When a command fails

**Copy JSON** writes `benchmark/last-run.json` under the app's external files dir and copies the same text. For every step that failed it also writes the screen the step failed on, as `benchmark/run<N>-step<M>.tree`:

```text
package com.whatsapp
app WhatsApp
keyboard up

FrameLayout
  EditText #com.whatsapp:id/entry click edit focused "Message" [170,1650,860,1770]
  ImageButton #com.whatsapp:id/voice_note_btn click desc="Voice message"
```

That file is a test fixture. Copy it into `app/src/main/assets/screens`, replace real names and messages, and add the command to [`ReplayTest`](app/src/test/java/dev/skyfall/ReplayTest.kt) with the action it should have produced. The `.tree` files hold what was on your screen and stay on the phone; only the JSON goes to the clipboard.

## Vision fallback

In **Settings**, pick Gemini or an OpenAI-compatible endpoint, paste a key, and optionally set the model and base URL. The key is stored in app preferences and is not logged. Vision runs only when the accessibility tree is too thin to answer, or the question is about color, a photo, or an image. Screenshot calls use the accessibility service.

## What this repo checks without a phone

```bash
./gradlew testDebugUnitTest assembleDebug
```

`ReplayTest` runs the commands that failed on a Pixel through the whole agent against screen fixtures for Clock, the WhatsApp chat list, a WhatsApp chat, and X's home and compose screens, and asserts the action for each one, and that no model is asked. Other unit tests cover the command parser, name matching, UI-tree compaction, both model reply formats, the checks on a model's reply, the Send hold, the benchmark judges, the listening loop's error policy, speech-recognizer error text, the status-pill position, and the release version check.

The fixtures are written by hand from each app's layout. They are not recordings, and an app update can move a label or a resource name. What the tests cannot show is in the phone's hands: real trees, model latency, and the 2 second bar.

## Accessibility button and continuous voice

Tap the status pill, or the system accessibility button, to start listening from any app. Tap either one again to stop. The button keeps listening after each command until you say stop or para, tap Stop, or stay quiet for about 30 seconds. While you speak, the pill shows the recognizer's partial text under the state chip and grows with it, up to three lines and about 80% of the screen, still clear of the side edges. The final text stays for about two seconds while the command runs. When there is nothing to show, the pill shrinks to a dot and a close mark, so it does not cover the app's toolbar. The same text appears in the chat composer. Drag the pill to move it. × hides it until the accessibility button is pressed again. The service label is Skyfall. The pill sits below the status bar, clear of the left and right screen edges, and does not take key focus, so the back gesture still goes to the app behind it.

On a Pixel: Settings → Accessibility → Skyfall, and turn the shortcut on as **Accessibility button**. After this update, turn Skyfall off and on once so the service label is read. The button is the person-shaped icon at the bottom of the screen. The same shortcut screen can use **Hold volume keys** or the accessibility gesture instead. Allow the microphone when Skyfall asks. Android 14 and later only let a background app use the mic while a microphone foreground service is running. Skyfall starts that service straight from the accessibility service. If Android refuses, Skyfall comes forward for a moment, starts the service, and returns, and it does not try the direct way again until it restarts. That service does not record audio itself. Speech uses the on-device recognizer when it returns words, and otherwise the default recognizer. A recognizer error ends one listening session, not the conversation: Skyfall listens again after a short pause, and gives up after four errors in a row with no words in between. Errors show on the pill in plain words.

"Open Bluetooth settings" (and the same shape for Wi-Fi, network, display, sound, battery, and location) opens that Settings screen directly. "Send" never goes to the model: with no send button on the screen it fails and says so.

## Updates

GitHub Actions (push to `main`, or **Run workflow**) runs the unit tests, signs a release APK, and publishes a GitHub Release. The tag is the versionCode. The workflow checks out full history and sets `SKYFALL_VERSION_CODE` from `git rev-list --count HEAD`, so the number is the commit count of the built commit and is the same on a local build of that commit. A build on a feature branch uses the `origin/main` count plus one, which matches the squash-merge commit on main. `SKYFALL_VERSION_NAME` defaults to `0.1.<versionCode>`.

Signing uses three repository secrets. The alias inside the keystore is `skyfall`. Without the secrets, a local release build is signed with the debug key. Do not commit the keystore or the passwords.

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
