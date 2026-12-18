# Skyfall — Experiment #1

## The monkey

A tiny Kotlin Android app can run real multi-step voice commands on a
Pixel 8 Pro (Tensor G3, 12 GB) with three layers and nothing else:

1. A deterministic path with no model in the loop: the words become ordered
   steps, and each step is resolved on the live accessibility tree, in under
   2 seconds.
2. An on-device model (`gemma-4-E2B-it.litertlm` through LiteRT-LM `0.21.0`,
   thinking off) that only picks an element from a numbered list, for the
   step the deterministic path cannot settle.
3. An optional frontier vision model, only when the tree is too thin or the
   question is about pixels, using a key the user typed into local preferences.

If this fails, a bigger shell will not fix it.

## Pass / kill

**Pass**

- `./gradlew testDebugUnitTest assembleDebug` is green.
- At least four of the five commands below pass on the phone, and the screen
  question never shows a number or a name that is not on the screen.
- The APK does not contain the model. The file is loaded from
  `getExternalFilesDir(null)/models/gemma-4-E2B-it.litertlm`.
- Steps settled by the deterministic path never call a model. Each finishes
  in under 2 seconds, not counting the wait for the previous action to show
  up on screen, which is logged separately.
- Routing keeps thinking off (`ThinkingConfig(enableThinking = false,
  thinkingTokenBudget = 0)`) and defaults to `Backend.CPU()`.
- A tap on a control that sends, posts, pays, confirms or deletes waits
  5 seconds on the status pill, shows what is about to be sent, and does
  nothing if Cancel is pressed. This holds whoever chose the tap: the
  deterministic path, the model, or a screenshot model's coordinates.
  Typing fills a field and is not held (`WriteActionSafeguard.HOLD_TYPING`).
- A model's reply is checked before it is used: the element must exist,
  typed text must be words the user said, and an answer must be supported
  by the screen.
- The benchmark records, per step, the path (`fast-path`, the model's name,
  or `vlm-fallback`), wait, TTFT, total ms, and pass/fail, and can export
  that log with the screen of each failed step.

**Kill**

- A multi-step command calls the model for a step whose target is named on
  the screen, misses the target, or takes 2 seconds or more per step.
- A screen answer contains something that is not on the screen.
- The project does not compile against
  `com.google.ai.edge.litertlm:litertlm-android:0.21.0`.
- GPU is the default, or thinking is left on for routing.
- A send, post, pay or delete fires with no cancel window.

The phone run is the real pass. This repo proves the routing against screen
fixtures, the safeguard, and a clean debug build. Latency numbers come from
the on-device benchmark.

## Five commands

Run them in order on the Pixel. Four are multi-step. Each action step must be
`fast-path` and under 2 seconds.

| # | Utterance | What "pass" means |
| --- | --- | --- |
| 1 | Open Settings and tap Network & internet | `openApp(Settings)`, then a tap whose label contains "network" |
| 2 | Open the clock and go to world clock | `openApp(Clock)`, then a tap on the clock tab |
| 3 | Open Clock and open stopwatch and then go back | `openApp(Clock)`, a tap on the stopwatch tab, `back()` |
| 4 | Write a post on X saying hello from Skyfall | `openApp(X)`, a tap on compose, `type` of exactly that text, and no tap on Post |
| 5 | What is on this screen? | an `answer` made only of text from the accessibility tree |

A separate model benchmark sends ten goals over seven saved screens, one at a
time, to the loaded model and grades the single line it answers. It records TTFT, total
ms, token counts and tokens per second for the selected CPU or GPU backend.
Mali-G715 has corrupted digits in LiteRT-LM output; CPU stays the default
until that benchmark is clean on GPU. A model meets the bar at 7 of 10
right, each within 3 seconds.

## Architecture

```
utterance
  -> CommandParser: ordered steps (open, tap, press Send, type, scroll, back, ask)
  -> each step:
       observe the accessibility tree
       Resolver settles it with no model?          -> act
       else wait for the previous action to land   -> look again (up to ~4 s)
       else a question that needs pixels, VLM key? -> screenshot + HTTP vision model
       else the model picks from a numbered list   -> check the reply -> act
  -> a step that fails ends the command
commit tap (Send / Post / Pay / Delete)? -> 5s pill countdown -> Cancel aborts
```

A model replies with one line: `tap <id>`, `type <id> "<text>"`,
`scroll up|down`, `back`, `open "<app>"`, `read <id>…`, or `done`. Where the
runtime supports it, the reply is constrained to that grammar and to the ids
on the screen.

`TextModel` is the runtime seam (LiteRT-LM today; llama.cpp, Hexagon or
Tensor G5 later; a fake in tests). `ModelFormat` is the prompt-and-reply
seam: `TreeSelectFormat` for the numbered list, `PointActionFormat` for a
screenshot model that answers with coordinates. The deterministic path, the
safeguard, and both benchmarks know neither.

The screen a model is shown is one line per element that can be used or
read, with its role, its name, the rest of its text, and its state:

```
[id] role "title" — more text {selected, focused, on/off}
```

The deterministic path reads the whole tree. A model is shown at most 40
lines, fields and named controls first. Context is capped
(`maxNumTokens = 2048`, `maxOutputToken = 64`) so the 2.5 GB weights stay
usable on 12 GB. Vision and audio towers are not loaded; pixels go to the
optional HTTP client.

## Out of scope

Accounts, onboarding, Play Console, telemetry, bundled weights, a custom
speech model, gesture theaters, and any tool with more than two arguments.
