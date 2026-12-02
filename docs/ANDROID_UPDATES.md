# Android update channel

The installable 1.4 channel is `v1.4.0-debug`. Its `update.json` is uploaded
**after** the APK, with an increasing CI build code, APK SHA-256 and size.
The old 1.3 download channel is retained for historical links, not used by 1.4 clients.

## Device flow

- A unique WorkManager task checks every six hours with a network constraint;
  Android battery/Doze/force-stop policies can postpone work.
- The resumed activity also checks when due and offers new cached metadata.
- The clock editor and wallpaper tools have a manual check button.
- A live-glass banner offers a download. DownloadManager owns the transfer, so
  it can continue after the activity/process is gone. The banner supports cancel/retry.
- On completion, while the app is resumed, verify size, SHA-256, application ID,
  increasing version code and **identical installed signer(s)** before opening
  Android's installer via a narrowly scoped FileProvider URI.
- Unknown-source permission and installation require Android's system consent.
  There is no root/silent-install bypass. Android may terminate the app while
  replacing it; automatic relaunch is not promised. The next app launch detects
  a higher installed version and shows a success notice. Cancelling the installer
  does not delete the app or its data, and installation can be retried.

## Signing / maintenance

Previous 1.3 builds used AGP's runner-local debug key and may not be upgrade
compatible. The 1.4 channel explicitly uses `.signing/debug.keystore`, cached
under `oclock-update-signer-v2` **before** building. Keep this file out of Git.
This is still a test/debug distribution, not a production signing infrastructure.

A long-term encrypted backup of this signing key should be held by the maintainer.
The workflow optionally restores it from the repository Actions secret
`OCLOCK_UPDATE_KEYSTORE_B64`; its password/alias are the standard debug values.
Configure that secret only in GitHub settings, never in source or chat.
If both cache and backup are missing once the channel exists, the workflow
**fails instead of generating an incompatible new signer**. Release publication
also rejects a changed signing certificate or an older build code.

Changing keys cannot update existing Android installs transparently. Do not ask
users to uninstall (and lose settings) as an automatic recovery strategy.

## Checks

`npm test` covers source integration, original vector glyph contours, update
security guards and persistent signer configuration. JVM tests exercise release
URL restrictions, hashes, increasing build codes and polling interval. CI runs
native unit tests, lint, browser smoke tests and APK signature/alignment checks.
Real-device validation is still needed for system installer UX and OEM background
restrictions; neither browser tests nor the build prove those flows on a phone.

## 1.4.1: live resizing and bounded video wallpaper (superseded by 1.4.2)

- Drag handles immediately preview the latest geometry against the **configured**
  committed size, not the already-auto-fitted glyph size. A single render at a time
  refines the glass mask; rapid MOVE events no longer cancel every render. Config
  persistence happens on release rather than on every preview tick.
- Wallpaper picker accepts local videos up to 5,000 ms, 1080p and 40 MiB. Files
  are copied and validated off the UI thread before replacing the saved clip.
- A muted TextureView/MediaPlayer loops that short clip for a bounded 10-second
  viewing session, then freezes a captured frame and releases decoder/surface.
- Playback is scoped to this app's wallpaper, not an Android WallpaperService.
  It starts on entry/wake while the activity is visible and unlocked, stops on
  pause/screen-off, and is skipped in system power-saver mode. No wake lock,
  continuous background service or audio-focus request is used.
- Glass gets small 360px snapshots at most 4 fps (2 fps before Android 13), with
  one blur task in flight. Per-frame updates never reselect white/black UI ink.
  Depth cutouts remain available for static photos, not video frames.
- These are bounded-work measures, not a measured battery-life guarantee. Verify
  frame cropping, codec support, touch responsiveness and power use on a device.


## 1.4.2: stationary resize, system biometrics and update capsule

- Video wallpaper has been removed: no picker, decoder, frame sampler, executor
  or screen receiver remains. Existing video selection migrates to the angel
  still preset and the private video/poster files are deleted. Photo/depth paths
  and the global fixed wallpaper ink selection are retained.
- Resize handles use the immutable DOWN configuration and absolute pointer
  displacement, ignore touch slop, skip duplicate geometry, and perform no
  recurring render while held. Only the View preview moves until release, when
  the full glyph/glass artifact is rebuilt and configuration is saved. CANCEL
  restores the starting geometry. The original font contours remain unchanged.
- Optional device biometric unlock is disabled by default. Change the default
  PIN first, then enable “فتح التطبيق ببصمة الجهاز”. Enabling requires a successful
  AndroidX BiometricPrompt authentication with BIOMETRIC_STRONG. The OS chooses
  the enrolled strong modality (fingerprint on fingerprint devices; another
  strong device biometric can also qualify). No fingerprint data is accessed.
- Tapping the fingerprint affordance starts the real OS prompt. Its bounded
  press/scan/success animation cannot authorize an unlock. Only the successful
  system callback can. Cancellation, rejection, lockout and missing enrollment
  leave the app locked, with the existing PIN path available. The negative prompt
  button opens the PIN interface. Stale callbacks are invalidated on stop/destroy;
  screen-off/background callbacks cannot unlock. Enabled biometric app locks
  relock on background, and disabling the lock/biometric or changing the PIN
  requires the current app session to be unlocked.
- This is the app's visual lock, NOT an Android keyguard replacement, encryption
  boundary, banking security product or protection against a rooted/device owner
  attack. The system fingerprint prompt owns sensor feedback and cannot be
  restyled by the app. UI transitions use bounded ease-out animations; system
  animation-scale accessibility settings are respected by Android animators.
- Update progress is passed as a numeric fraction, not parsed from localized
  text. A glass capsule displays a rounded gradient arc and a retargetable
  interpolated percentage, with no perpetual animation or repeated entrance on
  polling. Unknown totals show a static download glyph rather than a false %.
  Signature/hash/version checks and Android installation consent remain intact.
- CI validates JVM math, source regressions, browser smoke, Android lint/build,
  APK signature and stable-channel publication. Real-device testing is still
  required for stationary finger/multi-touch behavior, OEM biometric prompts,
  sensor enrollment/lockout and frame pacing. No such device test is claimed.


## 1.4.3: PIN setup repair and release-available system notifications

- The opening animator is assigned before it is started. Its first/zero frame
  no longer tears down or resets PIN setup to UNLOCK. Painting progress does not
  own session teardown. Setup also waits for the editor's actual close callback,
  instead of a guessed 160 ms delay while the editor may still intercept touches.
- A separate setup session requires two matching ASCII-numeric 4/6-digit entries,
  preserves leading zeroes, rejects the unchanged 000000 default, and clears
  candidates on mismatch, cancellation or length changes. Only confirmed values
  reach StateStore.save. Existing saved PINs are not changed by migration.
- Robolectric tests exercise the real overlay opening animator, zero-frame
  regression, confirmation/save, mismatch, cancellation and reopening. JVM tests
  additionally cover the platform-independent setup state and notification policy.
- The existing six-hour network-constrained WorkManager check now posts an Android
  system notification when a newer build is discovered, even without the activity
  visible. Foreground/manual checks use the same path. This is periodic discovery,
  NOT server push or a guarantee of immediate delivery: Android/OEM scheduling,
  network, notification settings and force-stop restrictions can delay/prevent it.
- Notifications use a dedicated “تحديثات التطبيق” channel and a monochrome small
  icon. Android 13+ POST_NOTIFICATIONS is requested once while the app is resumed
  outside the editor/PIN screen. Denial does not consume an update notice; users
  can enable it later from “إشعارات التحديث” in customization. Revoked permissions
  and disabled app/channel notifications are respected without a crash.
- Deduplication is persisted per monotonically increasing build only after
  successful notify. Dismissing a notice does not cause it to repeat every poll.
  An installed/current build cancels the stale update notification. Tapping opens
  MainActivity and checks/offers the update; it does not download, unlock the app,
  or bypass the verified system-installer consent flow.
- This notification capability starts after installing 1.4.3 and allowing notices;
  older installed binaries cannot be retroactively sent a notification by a GitHub
  release. Real-device/OEM notification delivery and PIN touch testing remain needed.
