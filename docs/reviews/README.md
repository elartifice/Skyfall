# Independent reviews, 2026-12-18

Two independent reviews of Skyfall, each run headless on the same brief, from base `fdd3374` (release 7, Gemma era):

| Review | Model, effort | Time | Branch (full code changes) | Tests |
| --- | --- | --- | --- | --- |
| [Claude Code](2026-12-18-claude-fable.md) | `claude-fable-5-2`, xhigh | ~70 min | [`review/claude-fable`](https://github.com/elartifice/Skyfall/tree/review/claude-fable) | 137 pass (self-reported) |
| [Codex CLI](2026-12-18-codex-astra.md) | `gpt-6.3-astra`, max | ~30 min | [`review/codex-astra`](https://github.com/elartifice/Skyfall/tree/review/codex-astra) | 86 pass, lint clean |

## Status against main

`main` moved on after the reviews started: PR #8 (`9485aaf`, release 8) replaced Gemma with Andy-Select v2 2B and fixed most of the root causes both reviews list (fast path for Clock tabs, chats, type and send; X compose flow; insets; mic flicker; listening after errors; typed-text readback). Neither branch merges cleanly (22-27 conflicting files), so treat them as reference, not as merge candidates.

## They agree
- Failures were pipeline, not model size: one action per clause, no verify step, a fast path that only launched apps.
- The model should pick one option from a numbered list; text to type and Send/Post stay deterministic and guarded.
- Sico-GUI-4B should not be the primary model on a Pixel 8 Pro.
- Real Pixel accessibility-tree recordings should replace hand-written replay screens.

## They differ
- Model: Claude keeps Gemma as selector; Codex tests Andy-Select first (main chose Andy-Select).
- Structure: Claude replaces the router with a new parse/look/act/verify loop; Codex widens FastPath (closer to main).
- Write safeguard: Claude moves the 5 s hold from typing to the Send/Post tap and stops X at the draft; Codex keeps the hold and re-reads the screen after it.

## Worth porting onto main
1. Codex: recipient checks (a message or header must not stand in for the contact name, duplicate contacts) and abort if the draft changes during the hold.
2. Claude: edge-case replay tests (no Send button, cancel during hold, Send on a feed must not press Reply, X compose button opening a menu).
3. Claude: screen answers must quote text that is actually on screen.
