# Skyfall — Experiment #1

## The monkey

A tiny Kotlin Android app can run five real voice commands on a Pixel 8 Pro
(Tensor G3, 12 GB) by stacking three routers and nothing else:

1. A deterministic accessibility fast path for obvious actions, with no model
   in the loop, in under 2 seconds.
2. On-device Andy-Select v2 2B (`andy-select-v2-2b-Q4_K_M.gguf`) through
   llama.cpp on the CPU, for up to five UI-tree steps the fast path cannot see.
3. An optional frontier vision model, only when the tree is too thin or the
   question is about pixels, using a key the user typed into local preferences.

If this fails, a bigger shell will not fix it.

## Pass / kill

**Pass**

- `./gradlew testDebugUnitTest assembleDebug` is green.
- The APK does not contain the model. The file is loaded from
  `getExternalFilesDir(null)/models/andy-select-v2-2b-Q4_K_M.gguf`.
- Fast-path commands never call Andy. Each fast-path step finishes in
  under 2 seconds, not counting the window-settle wait after `openApp`.
- Andy runs on the CPU (4 threads, arm64 dotprod and i8mm). A pick below
  the published confidence threshold, or `handoff`, does not touch the screen.
- Typing, and taps whose label is Send, Delete, Pay, Confirm, Submit, or Post,
  wait 5 seconds on the status pill and do nothing if Cancel is pressed.
- The log records, per step, `fast-path` / `andy-select` /
  `vlm-fallback`, total ms, and pass/fail, and can export that log.

**Kill**

- The four obvious action commands call the model, miss the target, or
  take 2 seconds or more on the fast path.
- The project does not compile the llama.cpp JNI for arm64-v8a.
- Andy is asked to invent the text of a type or a post.
- A write action fires with no cancel window.

The phone run is the real pass. This repo proves the routing, the safeguard,
and a clean debug build. Latency numbers come from the on-device benchmark.

## Five commands

Run them in order on the Pixel. Each action step must be `fast-path` and
under 2 seconds. The question must return a non-empty answer.

| # | Utterance | What "pass" means |
| --- | --- | --- |
| 1 | Open Settings and tap Network & internet | `openApp(Settings)`, then a tap whose label contains "network" |
| 2 | Scroll down and then scroll up | `scroll(down)` then `scroll(up)` |
| 3 | Open Clock and tap Alarm | `openApp(Clock)`, then a tap whose label contains "alarm" |
| 4 | Go back | `back()` |
| 5 | What is on this screen? | `answer` from `vlm-fallback` when a key is set and the tree is thin or the question is visual. Andy does not describe the screen. |

## Architecture

```
utterance
  -> clause split ("and then" / "then" / "and tap|open|scroll|...")
  -> each clause:
       fast path?  -> execute
       else screen question that needs pixels, and a VLM key is set?
                   -> screenshot + HTTP vision model
       else        -> Andy-Select, one scored action, up to 5 steps
write action? -> 5s pill countdown -> Cancel aborts
```

`ActionModel` scores candidate JSON strings. Another backend implements
`score()` and leaves the fast path and the safeguard alone.

The prompt is the published Andy-Select v2 template: accessibility-tree
lines with class, label, resource id, centre, and flags, then the allowed
actions as compact JSON. Andy picks one of tap, type, scroll, open_app,
back, home, wait, done, or handoff, with a confidence. The text of a type
action is taken from the command.

Context is 4096 tokens. The Q4_K_M file is about 1.3 GB. Pixels go to the
optional HTTP client.

## Out of scope

Accounts, onboarding, Play Console, telemetry, bundled weights, a custom
speech model, gesture theaters, and any tool with more than two arguments.
