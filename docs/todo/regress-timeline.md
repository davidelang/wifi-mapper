# TODO: step the app's timeline in regression tests

Date: 2026-11-18. Status: not started. This is the stage after the first regression tool (`regress/` flows, see `regression-tool-design-20261118-1733.md`), which loads only complete files and has no time advance.

## Goal

Test live behaviour (recording, the at-AP card, live map updates, placement as a walk grows) on an emulator or phone, with fixed and repeatable results. Time moves only when the test says so.

## Design

- **A `--test` build of the app.** It's built only for tests, like the `qa` build type or a flavour of it, and never shipped. This build adds an on-screen **Advance** button. The real build doesn't have the button, or the code behind it.
- **Input files:** the test build reads its sensor input from one or more prepared files (Wi-Fi scans, BLE, GNSS, motion, RTT, and so on) in place of the live sources.
- **A stop-points file** sits beside the inputs and lists the sample times where the app stops, for example the time of each record a check needs, or "every 5th scan". The app loads it with the inputs.
- **Each press of Advance:**
  1. The app reads the input file(s) up to the next stop-point's sample time.
  2. It processes them exactly as live data, then stops and waits.
  3. The test then runs its next steps: checks, screenshots, reported text.
- **All of time and input stays inside the app.** The app decides what "the next sample time" means, which records it reads, and how its clocks map to file times. The regression tool knows nothing about time or input formats. It only taps the Advance button (`tap: {res_id: ...}`) and then checks the screen, as in every other flow.
- **No timers:** nothing advances on its own, and a test never waits for time to pass. If a check can't be satisfied at a stop, the stop-points file needs another point.
- **The end of input** is shown on screen (for example the button is disabled, or a "no more stops" label appears), so a flow can assert that it reached the end.

## Open questions

- Whether `--test` is a build type, a flavour, or a build_app option.
- The stop-points format: absolute sample times, record indexes, or both.
- How the wrapper places the input and stop-points files: the same push-to-Downloads and in-app import as the first version, or a test-build-only "load test inputs" screen.
- Which current unit tests this replaces: `AtApTest` card behaviour first, then live placement and map-update tests.

## Where to keep it when committed

This repo keeps TODO items as one short line in `TODO.md` that points to a details file (`./orch/todo-append`, per AGENTS.md). Suggested:
- Details file: `docs/todo/regress-timeline.md` (or `work-history/regress-timeline.md` if work-history is where pending design notes belong).
- TODO line (via `./orch/todo-append`): `Regression tests: --test build Advance button + stop-points file to step the app's timeline (docs/todo/regress-timeline.md)`.
