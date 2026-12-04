<!--
Thanks for contributing to HoloVoice XR. This template is used for PR #1
governance (task T29) and future pull requests. Fill every section; unchecked
items are fine only when explained. Do not include secrets, device serial
numbers, private addresses, or personal data in the PR body or comments.
-->

## Summary

<!-- What changed and why. Reference task IDs from docs/iterate/HOLOVOICE_BACKLOG.md (T01..T34) where applicable. -->

- Task(s):
- Partition(s) touched (A / B / C / D / E / F):
- User-visible change (English / 中文 if applicable):

## Scope & partition check

- [ ] All changed files belong to the declared partition's directory range in `docs/iterate/HOLOVOICE_BACKLOG.md` section 3, or a cross-partition contract note was added under `docs/iterate/contracts/`.
- [ ] No changes to files owned by another partition without a contract / coordinated handoff.
- [ ] No new permissions beyond what the feature needs; no network endpoints added without documentation.

## Test evidence

<!-- Paste the exact commands and their result summaries. -->

- [ ] Android JVM tests: `JAVA_HOME=...temurin-21 ANDROID_HOME=.../Android/sdk ./gradlew :app:testDebugUnitTest --offline --max-workers=2` — tests: ___ passed, 0 failures.
- [ ] Android release build / signature (if touching Gradle or release): `./gradlew :app:assembleRelease` and `release/scripts/verify-release-apk.sh <apk> <versionName> <versionCode>` — result:
- [ ] Go (engine changes): `cd engine && go vet ./... && go test -race -count=1 ./...` — result:
- [ ] Python worker (if touched): `cd engine/local_asr && python3 -B -m py_compile diarizer.py worker.py tests/test_worker.py && python3 -B -m unittest discover -s tests` — result:
- [ ] Web (if touched): `cd web && npm run typecheck && npm test` — result:
- [ ] `make audit` (zero-leak: serials, private addresses, tokens, keys, internal hostnames) — result:
- [ ] New/changed functionality has tests; no existing tests were weakened or deleted.

## Real-device evidence (T06 gate)

<!-- Required for core headset/space/audio changes. Use release/DEVICE_ACCEPTANCE_CHECKLIST.md.
     Evidence files contain device serials and stay private; summarize results here only. -->

- [ ] Device/package readback recorded (model, PICO/Android version, versionName/versionCode, signer).
- [ ] AC-01..AC-14 results table attached or linked (PASS / FAIL / BLOCKED with defect IDs).
- [ ] 30-minute multi-window stability window: no crash/ANR; memory/log sampling reviewed.
- [ ] Multi-speaker anchoring + bilingual galgame card real-person evidence (photos/video referenced from private QA notes).
- [ ] Mic coexistence / no self-monitoring confirmation.
- Mark items still pending as `真机待验` with the planned session date.

## Release & compliance

- [ ] Version alignment checked: Android `versionName/versionCode` vs `engine/internal/api/server.go` `Version` vs README/Release strings (rule in `release/SIGNING.md`).
- [ ] No keystore, `keystore.properties`, passwords, tokens, or base64 key material committed; signing via `HOLOVOICE_*` env / GitHub secrets.
- [ ] User-facing strings added to both `android/app/src/main/res/values/strings.xml` and `res/values-zh-rCN/strings.xml` (or the existing i18n mechanism for web/companion).
- [ ] Privacy-relevant changes (microphone, camera, voiceprints, network paths) reflected in `docs/PRIVACY.md` (T07, partition D) when that file lands.
- [ ] Documentation links and commands verified; no demo personas / synthetic fixture sentences presented as real experience.

## Review threads

- [ ] All automated review threads classified (see `release/PR1_REVIEW_TRIAGE.md` for the PR #1 snapshot): fixed in this PR, answered with a commit SHA / rationale, or tracked as a follow-up task.
- [ ] No unresolved thread is left without a conclusion before merge.

## Screenshots / media

<!-- Current light Cloud Crystal UI only; label rehearsed data explicitly. -->

- [ ] Screenshots / recordings attached or linked (current light Cloud Crystal UI; rehearsed/drill data labeled as such, no device serials or private evidence paths).

## Checklist

- [ ] Commit subjects start with the task ID (e.g. `T05: ...`) for backlog work.
- [ ] Commit messages contain no Co-Authored-By or other attribution trailers.
- [ ] Diff reviewed; no debug logs, commented-out code, or local machine paths left in.
