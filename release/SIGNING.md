# HoloVoice Release Signing & Versioning (T05)

This document covers the Android release signing setup, the version alignment
rule, and the CI signed-release job. It is the partition-E deliverable for
task T05. The actual store keystore, passwords, CI secrets, tags and GitHub
Release assets are handled by the repository owner (see the backlog section
"必须由用户本人做的事项"); this file only defines the reproducible setup.

## Version rule

- `android/app/build.gradle.kts` is the single source of truth for the Android
  version: `versionName` (marketing version) and `versionCode` (monotonic
  integer).
- `versionName` follows the release train used by the Go daemon
  (`engine/internal/api/server.go` `const Version`, with the mDNS fallback in
  `engine/internal/discovery/mdns.go`) and by the README / GitHub Release
  strings. All three must agree for a release.
- `versionCode` is a strictly increasing integer: bump it by one for every APK
  that is built for a release track (signed release or store upload). It is
  never reused, even when `versionName` stays the same for a hotfix.
- The debug build keeps `applicationIdSuffix = ".debug"` and
  `versionNameSuffix = "-debug"`, so debug and release packages can coexist on
  a headset during QA. The store/release package id is exactly
  `dev.holovoice.xr`.

Current alignment after T05: Android `versionName = 0.2.0`,
`versionCode = 2` (previously `0.1.0` / `1`); daemon and docs already report
`0.2.0`. If PR #1 is released as a new train instead of `0.2.0`, the owner
bumps `versionName` (and the daemon `Version` constant / README strings, owned
by partitions B and D) before the T30 release build; `versionCode` continues
from `2`.

## Keystore

Generate one dedicated release keystore per application identity. Do **not**
reuse the Android debug keystore. Keep the keystore file and both passwords in
the owner's private password manager / encrypted storage, and back them up:
losing the release key means the app cannot be updated under the same package
name.

```sh
keytool -genkeypair -v \
  -keystore "$HOME/private/holovoice-release.jks" \
  -alias holovoice-release \
  -keyalg RSA -keysize 2048 -validity 10000 \
  -dname "CN=HoloVoice Release, O=HoloVoice, C=CN"
```

The keystore, `android/keystore.properties`, passwords and base64 secrets must
never be committed, printed in logs, or pasted into chat. The repository audit
(`make audit`) scans for keys and token patterns; the CI zero-leak job runs it
on every push.

## Local signed release build

Two credential inputs are supported; environment variables take precedence.

Option A — environment variables (also what CI uses):

```sh
export JAVA_HOME="$HOME/.local/share/mise/installs/java/temurin-21"
export ANDROID_HOME="$HOME/Library/Android/sdk"
export HOLOVOICE_KEYSTORE_PATH="$HOME/private/holovoice-release.jks"
export HOLOVOICE_KEYSTORE_PASSWORD='<keystore password>'
export HOLOVOICE_KEY_ALIAS='holovoice-release'
export HOLOVOICE_KEY_PASSWORD='<key password>'

cd android
./gradlew :app:assembleRelease --offline --max-workers=2 --no-daemon
```

Option B — properties file: copy `android/keystore.properties.example` to
`android/keystore.properties`, fill in the four values (a relative
`storeFile` is resolved from the `android/` directory), then run the same
Gradle command without the `HOLOVOICE_*` variables.

When no signing credentials are present, the release variant is built unsigned
as `android/app/build/outputs/apk/release/app-release-unsigned.apk`; this is
the path used by ordinary PR CI and by the existing 16 KB / ABI / icon checks.

A configured build produces
`android/app/build/outputs/apk/release/app-release.apk`. Verify it with:

```sh
release/scripts/verify-release-apk.sh \
  android/app/build/outputs/apk/release/app-release.apk 0.2.0 2
```

The script checks `zipalign -c -P 16 4`, `apksigner verify --verbose
--print-certs` (APK Signature Scheme v2/v3), reads back
package/versionName/versionCode with `aapt2`, and asserts the release package
id has no `.debug` suffix.

## CI signed-release job

`.github/workflows/ci.yml` adds the `android-release-signed` job:

- Triggers: manual `workflow_dispatch` and pushes of `v*` tags (the tag/release
  decision itself stays with the owner per T30).
- Requires repository secrets:
  - `HOLOVOICE_KEYSTORE_BASE64` — base64 encoding of the release keystore
    (`base64 -i holovoice-release.jks | tr -d '\n'`, stored as a secret),
  - `HOLOVOICE_KEYSTORE_PASSWORD`,
  - `HOLOVOICE_KEY_ALIAS`,
  - `HOLOVOICE_KEY_PASSWORD`.
- The keystore is decoded into `$RUNNER_TEMP` (never into the checkout), the
  build runs with the `HOLOVOICE_*` environment variables, and the job runs
  `release/scripts/verify-release-apk.sh` before uploading the signed APK as a
  workflow artifact. It does not create GitHub Releases or tags automatically.

Before the secrets exist, the job fails fast with an explicit configuration
error instead of producing an unsigned package labeled as a release.

## Verification status of T05 (first partition-E round)

- A throwaway test keystore (generated in `/tmp`, never committed) was used to
  run `:app:assembleRelease` with the `HOLOVOICE_*` variables; the signed APK
  passed `verify-release-apk.sh` for `0.2.0` / `2` (zipalign 16 KB, apksigner
  v2/v3, package `dev.holovoice.xr`).
- The no-credentials path still produces `app-release-unsigned.apk`.
- `make audit` and `bash -n release/scripts/*.sh` pass; the workflow YAML
  parses.
- CI itself and the real store-keystore signature chain on a headset remain
  owner/device steps (T30, 真机待验).

## Follow-up for the integrator

The root `.gitignore` does not yet list the local secret files. A handoff note
`docs/iterate/contracts/E-T05.md` requests adding `android/keystore.properties`,
`*.jks` and `*.keystore` ignore patterns during integration (partition E does
not own the root `.gitignore` in this round).
