# Mobile updates

Install a signed `splatlab-<code>.apk` once from a trusted copy or from the project's GitHub Releases page. A development installation can stay on the device. It uses a different application ID and keeps its scans in its own library. Export anything you need before removing it. The mobile build includes capture, replay, point clouds, CPU splat reconstruction and the PLY viewer. The experimental x86_64 trainer remains in the development build.

## Updating on the phone

1. Tap the sliders at the top right of the library, then **Check for updates**. Optionally turn on **Check daily on launch**. This checks immediately and on a subsequent cold launch after 24 hours. A dot on Settings indicates a newer release was found during this session.
2. Tap **Download update**. Keep the app open while it verifies the APK.
3. Tap **Install update**. If prompted by Android, allow installs from SplatLab, return and tap **Install update** again. Confirm the system update. You can turn the permission off again in Android Settings.

Checks contact the public GitHub API and send the app version in the user agent. Downloads use GitHub's release servers. Neither action uploads scans. Capture and playback require no update check. The development app can check the feed but cannot install a mobile update over itself.

## Preparing a release on Windows

Use PowerShell 7.2 or newer, JDK 21, the local Android SDK with platform 36 and build tools 35.0.0. In a new signing environment only, run `.\tools\release.ps1 -VersionCode 2 -VersionName 0.2.0 -Initialize`. Skip this step if a mobile key already exists.

Keep the original `$HOME\.splatlab\mobile.p12` and its password safe. The script generates a random password and protects it with Windows DPAPI in `password.dpapi` alongside the keystore. That file is bound to the Windows profile. Back up the key and the recovered password separately in secure storage before distributing the first APK. Recover the password in the original profile with `Get-Content "$HOME\.splatlab\password.dpapi" | ConvertTo-SecureString | ConvertFrom-SecureString -AsPlainText` in a private terminal. Never commit signing files. Losing the key prevents in-place updates.

For each release, raise the integer code and set a new display version. For example, from the project root run

```powershell
.\tools\release.ps1 -VersionCode 13 -VersionName 0.10.1
```

The script builds and verifies the signed APK locally. To distribute it, publish a stable release for the intended commit in the configured GitHub repository. Attach only the signed `build/releases/splatlab-12.apk` with that exact naming convention. Mark the release as latest. Leave the optional `.idsig` file out. The script never uploads or pushes.

The updater uses the latest public stable release, requires GitHub’s SHA-256 asset digest, and limits downloads to 256 MiB. It checks the byte count, digest, application ID, higher version code matching the file name, and signing certificates before handing the private cached file to Android. A repository rename or signing key change requires planning before distribution.
