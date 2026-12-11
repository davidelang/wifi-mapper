# project-facts.md — wifi-mapper

- Host: multi-agent host cloned from orchestration-example
- Sandbox: `@@SANDBOX_PATH@@/` (absolute: @@ORCH_ROOT@@/@@SANDBOX_PATH@@/)
- Layout: `@@ORCH_ROOT@@/` branch `orchestration`; `@@ORCH_ROOT@@/master/` branch `master`
- git_home: @@GIT_HOME@@
- Launch: `./run-grok-*` via `.grok/lib/grok-launch-common.sh` + `agent-landlock`
- Groups: source `./orch/env` (refresh-shell setuid)
- Before adding or changing user-visible wording, translations, or the user manual: read `docs/facts/translations.md`.

## Build and commit
- **Build type:** android-gradle
- **Standard build:** debug
- **Test build:** qa
- **Unit tests:** testDebugUnitTest
- There are no unit tests, and the named task succeeds with none.
- Build: `./build_app --standard --test`. Never `--play`: it needs David at a terminal. The Build line alone is never a commit.
- Commit: a coder finishes with `./build_app <flags> "<message>" <every changed path>`, then `./orch/done-check`. `<flags>` is `--standard --test`. It commits exactly the named paths, builds, and moves this branch's builds tag. Do not push.
