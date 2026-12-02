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
