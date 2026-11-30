# Omdroid (`proot-post`)

Single Android APK (`com.phoshdroid.app`) that boots Omarchy -- Hyprland plus the Quickshell-based Omarchy shell on Arch Linux ARM -- in a proot guest on unrooted Android 12+, through an in-process Termux:X11 (Xlorie). The chain in one line: Android surface -> `com.termux.x11.MainActivity` (X server, `DISPLAY=:0`) -> cage (wlroots, x11 backend, pixman) -> Hyprland -> Omarchy shell, with no systemd anywhere. Repo dir is `proot-post`; product name is Omdroid.

## Repo map

`.claude/repo-map/` holds a detailed map of this repository, one file per area with `path:line` references; start at its `README.md` and open only the section your task needs. `.claude/priority-issues.md` lists what to fix first. Both were written from a read of commit `8f1d263` (0.0.25-alpha) with nothing built or run, so the code wins where they disagree; correct the map in the same change.

## Layout

- `app/` - our Kotlin, namespace `com.phoshdroid.app`. `LauncherActivity` owns the launch; `PhoshdroidApp` creates the notification channel and registers the two monitors; `DisplayShiftMonitor` records display changes; `DockMonitor` reacts to a dock (guest `ui` and `ui-scale` files, moving the X activity to the monitor); `SettingsActivity` hosts `SettingsFragment` for the settings screen.
- `app/src/main/kotlin/com/phoshdroid/app/launch/` - the launch logic, one file per decision:
  - `LaunchDecision.kt` - the single WAIT/FORWARD/START rule behind `onCreate`, `onNewIntent` and `onResume`.
  - `LaunchReadiness.kt` - when to hand over: ready marker, 25 s fallback, 120 s cap, dead session.
  - `FailedLaunch.kt` - which screen a launch that never reached the desktop shows.
  - `SessionPrep.kt` - wipes the guest runtime dir and stale sockets before a session.
  - `SessionRequest.kt` - parses the guest's `stop`/`restart`/`shutdown`/`home` request.
  - `DisplayGeometry.kt` - predicts the X root from the window minus cutout insets. The bottom gap is always 0: the extra-key bar is an overlay.
  - `DisplayLaunch.kt` - starts an activity on a chosen display, falling back to the default one.
  - `DockState.kt`, `DockStatusReader.kt` - the pure dock decision and its Android edge.
  - `GpuMode.kt` - resolves `auto`/`kgsl`/`software`, probing the KGSL node. `SoftwareResolution.kt` - the half-resolution rule for software sessions.
  - `UiScale.kt` - resolves the integer scale from `auto`, `1` or `2`. `UiScaleFile.kt` and `UiMode.kt` - the host-owned guest files `~/.config/omdroid/ui-scale` and `ui`, and the user pin `ui-pin`.
  - `GuestOverlay.kt` - copies the APK's guest scripts into the extracted guest when the bytes differ.
  - `GuestTimezone.kt` - points the guest's `/etc/localtime` at Android's zone.
  - `KeyCapture.kt` - enables Termux:X11's `KeyInterceptor` accessibility service by merging our component into `enabled_accessibility_services`; needs `WRITE_SECURE_SETTINGS` (granted by `install.sh`).
  - `ProcessLimits.kt` - the phantom-process monitor switch.
- `app/src/main/kotlin/com/phoshdroid/app/proot/` - `ProotCommandBuilder.kt` (proot args and env, for the session and for the root broker), `ProotService.kt` (session process, notification, retry, guest requests, keyboard show/hide, exit reporting), `SessionExit.kt` (the retry rule), `ProotDistroManager.kt`, `ProcessStop.kt` and `ProcTree.kt` (bounded TERM-then-KILL of a process tree), `NativeAudio.kt` (the bundled pulseaudio on `127.0.0.1:4715`).
- `app/src/main/kotlin/com/phoshdroid/app/extraction/AssetExtractor.kt` - untars an asset stream into its target, choosing gzip or zstd from the magic bytes, and writes `.extraction_complete`; the launcher opens `assets/bootstrap.bin` (gzip) and `assets/rootfs.bin` (zstd) and passes them in.
- `app/src/main/kotlin/com/phoshdroid/app/ime/` - the Android keyboard follows guest text focus: `TextFocusWatcher` reads the three records `omdroid-text-focus`, `-a11y` and `-cursor` in the guest runtime dir, `ImeFocusRule` decides SHOW/HIDE/LEAVE, `HardwareKeyboardUse` holds it back while a real keyboard is typing.
- `app/src/main/kotlin/com/phoshdroid/app/settings/` - `PhoshdroidPreferences.kt`, and the Android bridge: `AndroidControls.kt` publishes `state.json` and serves the request mailboxes under `<prefix>/tmp/omdroid-android/` (guest `/tmp/omdroid-android/`), with `AndroidWifiNetworks.kt`, `AndroidBluetooth.kt`, `MediaVolume.kt`, `AndroidRotationLock.kt` and their pure models. `ProotConfigWriter.kt` is unused.
- `app/src/main/kotlin/com/phoshdroid/app/storage/` - `ShareRule.kt` (the `on`/`auto`/`off` rule behind the `/sdcard` bind and `~/Phone`), `OmdroidDocumentsProvider.kt` and `GuestTree.kt` (the guest home in Android's file picker).
- `termux-x11/` - submodule `tc2fh/termux-x11` on the `phoshdroid-integration` branch (Gradle `:termux-x11-app` and `:shell-loader:stub`), the X server. Three of its classes are tested from `app/src/test/kotlin/com/termux/x11/utils/`.
- `rootfs/` - the current scripts are `package-omarchy-rootfs.sh` (guest image: pinned upstream bundle, overlay, cage/wlroots/libliftoff, zstd tar) and `build-bootstrap.sh` (Termux prefix + `jniLibs`, via `fetch-termux-packages.py`). `build-text-focus.sh`, `build-text-focus-a11y.sh` and `build-text-focus-cursor.sh` build the three text-focus sensors from `rootfs/text-focus/`, `rootfs/text-focus-a11y/` and `rootfs/text-focus-cursor/` and install them into the overlay's `bin/`. `build-rootfs.sh`, `package-rootfs.sh` and `rootfs/overlay/usr/` are pmOS-era and not part of this build.
- `rootfs/patches/aquamarine/` - four patches on aquamarine 0.14.0: 0001 carries the proven Android KGSL buffer pipeline, 0002 adds `wl_touch` to the Wayland backend, 0003 sends the committed damage, 0004 caps the nested swapchain at two buffers. `rootfs/build-aquamarine.sh` applies them in a container under qemu-user and prints an ABI comparison; its output is copied to `rootfs/overlay/etc/phoshdroid/lib/libaquamarine.so.13`. This and the text-focus builds use `docker`.
- `rootfs/overlay/etc/phoshdroid/` - the files the packager installs and the APK carries:
  - `start.sh` - session entry: env, GPU mode, UI mode, plugin index, resize helper, `session.env`, the four hooks, watcher, text-focus sensors, `exec dbus-run-session ... cage -- session-child.sh`.
  - `session-child.sh` - bounded wait for cage's geometry, then exec Hyprland, with a one-shot KGSL-to-software retry.
  - `fit-x11.py` - keeps cage's window equal to the X root, each side rounded down to even.
  - `omarchy-watch.py` - writes the ready marker, then keeps the monitor and the shell layers in step with the X root, and follows live UI-mode and UI-scale changes.
  - `omarchy-plugin-index.sh` - builds the plugin index Quickshell reads under proot.
  - `omdroid-ui.sh` - reads `~/.config/omdroid/ui` (`mobile`, the default when missing, or `desktop`) and installs or removes the mobile UI: `shell.toml` sizes, `shell.json` bar and panels, a marked `looknfeel.lua` block, plugin and icon links.
  - `sudo`, `fakeroot`, `yay`, `omdroid_root.py`, `omdroid-rootd.py` - fake root: the shims send commands to the broker, which the host runs in a second proot.
  - `omdroid-text-focus-run.sh`, `omdroid-text-focus-a11y-run.sh` and `bin/` - the three committed aarch64 text-focus sensors and their supervisors.
  - `omdroid-repair-links.sh`, `hardlinks.txt` - one-time restore of hard links an old extractor dropped.
  - `mem/`, `share/`, `complete/`, `audio/` - the per-feature trees; `start.sh` runs each one's `session-start.sh` in that order.
  - `omamobile/` - five Omamobile plugin trees vendored (MIT, upstream commit and every local change in `SOURCE.md`); only the pointer-clean ones, the rest need hardware or systemd. `plugins/omdroid.android/` beside them is ours: the guest side of the Android bridge.
  - `lib/` - the patched `libaquamarine.so.13`, first in `start.sh`'s `LD_LIBRARY_PATH`, with its README and BSD-3-Clause licence.
  - `fake-proc/` - the `/proc` files bind-mounted over the guest's.
  - `bwrap-shim.sh` and `config.defaults` are Phosh relics; the packager does not install them.
- `docs/omarchy/` - `launch-contract.md` (the host/guest interface), the round reports and research notes `r2-*` to `r16-*` with their `brief-*` files, `coding-agents.md` (user guide for the agents panel), `fullscreen.md`, `ime-text-focus.md`, `ime-text-focus-host.md`, `device-bringup-report.md`, `payload-findings.md`, `bootstrap-findings.md`, and `tools/` (adb helpers, `build-chain.sh`, `install.sh`, host-side tests of the guest scripts). `ARCHITECTURE.md`, `CONTRACT.md` and `device-debug.md` date from the earlier weston design and are history, not reference.
- `docs/brand/` - the logo generator, the SVGs, the contact sheets and the staged Android icon resources.

## Dev environment

Java 17, Gradle 8.11.1, AGP 8.7.3, Kotlin 2.1.0. `compileSdk`/`targetSdk` 35, `minSdk` 31, NDK `27.2.12479018`. Clone with submodules:

```bash
git clone --recursive https://github.com/zweck/omdroid.git
git config core.hooksPath .githooks   # pre-push runs unit tests
```

`local.properties` is gitignored (SDK path). `gradle.properties` sets `-Xmx32g` so asset packaging does not OOM.

## Build & test

CI (`.github/workflows/ci.yml`) is the gate - checkout `--recursive`, Temurin 17, on pushes and pull requests to `main` only:

```bash
./gradlew :app:lintDebug
./gradlew :app:test
python3 docs/omarchy/tools/complete-scale-test.py
python3 docs/omarchy/tools/watch-ipc-test.py
python3 docs/omarchy/tools/test_fullscreen.py
node docs/omarchy/tools/test-android-model.cjs
python3 docs/omarchy/tools/test_network_panel.py
python3 docs/omarchy/tools/test_network_backend.py
node docs/omarchy/tools/test-bluetooth-model.cjs
python3 docs/omarchy/tools/test_bluetooth_panel.py
python3 docs/omarchy/tools/test_agents.py
bash docs/omarchy/tools/complete-hook-test.sh
python3 docs/omarchy/tools/test_audio.py
```

`docs/omarchy/tools/` holds more host-side tests that CI does not run (`session-env-test.sh`, `mobile-ui-test.sh`, `rootd-selftest.py`, `watch-bgfit-test.py`, `watch-fast-refit-test.py`, `watch-relayout-test.py`, `complete-menu-test.py`, `test-rotation-tile.py`); run the ones that cover the file you change.

`docs/omarchy/tools/build-chain.sh` is the local build: repack unless `--no-repack`, verify the overlay inside the image, delete the old APK, `:app:assembleDebug`, `:app:test`; log `/tmp/omarchy-build-chain.log`. By hand:

```bash
./rootfs/package-omarchy-rootfs.sh   # guest image (zstd) -> app/src/main/assets/rootfs.bin
./rootfs/build-bootstrap.sh          # Termux prefix -> jniLibs + assets/bootstrap.bin
./gradlew :app:assembleDebug
docs/omarchy/tools/install.sh        # sideload; HyperOS refuses adb install
```

Bump `versionCode` + `versionName` together in `app/build.gradle.kts`. A release is a `release: 0.0.N-alpha` commit on `main`, the tag `v0.0.N-alpha`, and a GitHub pre-release titled `Omdroid 0.0.N-alpha` with the debug APK attached as `omdroid-0.0.N-alpha.apk` and its sha256 in the notes.

## Conventions

- **Every change lands through a pull request.** No direct pushes to `main`, releases included: a release PR carries the version bump, the `release: 0.0.N-alpha` commit and the round report, and the tag goes on `main` after the merge. Inside a round, each stream's branch is a PR into that round's integration branch (`r11/integration`, `r12/integration`, …) and the integration branch is a PR into `main`. Draft while the work is unfinished; ready when its gates pass.
- Conventional commits: `feat(scope):`, `fix(scope):`, `perf(…)`, `build:`, `chore(scope):`, `release: 0.0.N-alpha`. Scopes in use: `rootfs`, `launcher`, `proot`.
- Own code lives under `app/src/main/kotlin/com/phoshdroid/app/`. JUnit 5 tests sit in the same package; method names are backtick sentences (`writes default config`).
- Lint only our app (`:app:lintDebug`). `abortOnError = false`; do not lint Termux:X11 submodule sources. Root `build.gradle.kts` forces all Android subprojects to `compileSdkVersion(35)` and pins `ndkVersion = "27.2.12479018"` and `abiFilters += "arm64-v8a"` on `:termux-x11-app` (`app/build.gradle.kts` also pins `ndkVersion` and restricts `abiFilters` to `arm64-v8a`) - do not fight the Groovy Termux:X11 build file.
- `android.nonTransitiveRClass` uses the AGP default (`true`), and no `listenablefuture` conflict workaround is needed now that `termux-app` has been removed.
- `docs/omarchy/launch-contract.md` is the host/guest interface: neither side changes it alone, and a change that alters it updates it in the same round.
- No file below the repo root may be named `agents.md` in any letter case. On a case-insensitive filesystem (Windows, default macOS) agent tools load it as nested instructions for everything under its directory.

## Pitfalls

- Submodules are required. CI checks them out recursively; a bare clone will not compile.
- Guest scripts must reach the APK with LF line endings. The repo has no `.gitattributes`, so a checkout with `core.autocrlf=true` (the Git for Windows default) turns every script under `rootfs/overlay/` into CRLF, and `syncGuestOverlay` copies those bytes into the APK unchanged. Before assembling or packaging, `git ls-files --eol rootfs/overlay` must show `w/lf` for the text files.
- Do not hand-edit `app/src/main/assets/{rootfs,bootstrap}.bin` (gitignored, generated). Overlay edits live in `rootfs/overlay/` and reach an install two ways: `etc/phoshdroid/` is re-synced from the APK on every cold start, the rest only through an image repack.
- **The X root is the size authority, and odd sizes are normal** (3200x1971 on the tablet). The host passes a prediction as a hint; the guest ignores it and derives everything from the root, rounding each side down to even for cage's window.
- `<prefix>/tmp/omarchy-runtime/` (the guest's `XDG_RUNTIME_DIR`) must be wiped before a session. A stale `omarchy-plugin-scan.txt` makes the shell load the previous session's plugins.
- A live size change (rotation, fold, soft keyboard) recovers inside the session: `omarchy-watch.py` first relays out the shell layers without restarting anything, and restarts only the shell if they still do not fit after its grace period - the bar and wallpaper then blink for 2-3 s. Do not restart the session for a size change.
- Delete the output APK before assembling after an asset change; the package step otherwise appends to it and doubles the size. Run gradle in the foreground - an assemble takes minutes.
- The device tools in `docs/omarchy/tools/` need `TABLET_SERIAL` (the adb serial) and refuse to run without it, so a second attached device is never picked by accident.
- `adb install` is refused on HyperOS/MIUI (`INSTALL_FAILED_USER_RESTRICTED`); `docs/omarchy/tools/install.sh` tries `pm install -r -t` from `/data/local/tmp` first, falls back to the on-device installer, grants `POST_NOTIFICATIONS` + `WRITE_SECURE_SETTINGS` (the key interceptor needs the second), sets the `WRITE_SETTINGS` and `MANAGE_EXTERNAL_STORAGE` app-ops (the rotation tile and the `~/Phone` share need them), and verifies the installed sha256.
- `GuestOverlay` re-syncs every `etc/phoshdroid` file from the APK on each cold start when the bytes differ, so a fix pushed into the guest by hand (`gpush.sh`) is reverted on the next start until the APK carries it. The `syncGuestOverlay` list in `app/build.gradle.kts`, the packager's "Applying overlay" block and `rootfs/overlay/etc/phoshdroid/` must name the same files or a fresh install and an updated install run different guests; no test compares them. The trees `omamobile/`, `fake-proc/`, `lib/`, `bin/`, `mem/`, `share/`, `complete/` and `audio/` are named whole in both places, so a new file inside one of them needs no list edit; a new top-level file needs both. `start.sh` runs each per-feature tree's optional `session-start.sh` right after `session.env` is read.
- `GuestOverlay` never deletes a file and marks only `.sh` and `.py` files executable. A suffix-less script or a binary must be made executable by whatever runs it, as `start.sh` does for `sudo`, `fakeroot` and `yay`.
- Quickshell's `ScreencopyView` kills the shell under proot: Hyprland offers `zwp_linux_dmabuf_v1` at version 3 and a `ScreencopyView` asks for version 4, so the shell exits with a Wayland protocol error the moment any app maps. The vendored switcher draws each card as the app's icon and window title instead.
- In-process Termux:X11: `conn_fd` is split into `server_conn_fd` / `client_conn_fd` on purpose. Merging them again makes the desktop render into a void. Touch path: the launcher always writes `touchMode` `3` (direct touch), which only works with the patched aquamarine in `lib/`; `2` (tap -> cursor move + click) is the manual alternative and nothing switches to it automatically. Keep identical `XI_TouchUpdate` dedup (zero-motion dupes kill swipe-unlock).
- `start.sh` quoting is fragile: its last command is a `bash -lc '...'` block, and an apostrophe anywhere inside that block, comment or not, ends the string. An apostrophe in a comment has already broken the script, so prefer no single quotes in comments in that file.
- `LauncherActivity` is `singleTask`; the `bootstrapCompleted` / `bootstrapInProgress` flags must stay process-scoped or a second instance races the X server.
- CI does not assemble the APK (asset too large). A green `:app:test` is not a bootable image.
