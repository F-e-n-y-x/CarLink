# Releasing CarLink

CarLink releases are built, signed and uploaded **on the maintainer's computer**, never by GitHub
Actions. Two things exist only on that computer: the release signing key and the CarPlay
accessory identity (`offline-mfi/`). The project uses no GitHub Actions at all: tests run locally
(`dev.sh test`, and `scripts/release.sh` runs them before every release).

Installed copies of CarLink find new versions through GitHub's "latest release" API and install
them only after checking them (see "What the app checks" below). A release is therefore
published exactly as `scripts/release.sh` produces it.

## Versions

- `versionName` in `app/build.gradle.kts` is `major.minor.patch` (for example `1.2.3`). It is the
  only number you change.
- `versionCode` is computed from it: `major * 10000 + minor * 100 + patch` (1.0.0 → 10000,
  1.2.3 → 10203). Minor and patch must stay below 100; the build fails otherwise.
- The Git tag and GitHub release are `vX.Y.Z`; the assets are the universal `CarLink-X.Y.Z.apk`
  (all ABIs) and one APK per ABI, `CarLink-X.Y.Z-arm64-v8a.apk`, `-armeabi-v7a.apk` and
  `-x86.apk`, plus `CarLink-X.Y.Z.apk.sha256`. The app ignores releases with other tags or asset names and
  drafts, and offers pre-releases only to copies set to Beta (see "Beta
  versions"). **The universal `CarLink-X.Y.Z.apk` must always be published:** copies up to 1.0.18
  look for that name only, and newer copies fall back to it. **So must its `.sha256`:** copies up to
  1.1.0 don't update without it (they take the universal APK, as the others have no `.sha256`). Newer
  copies use the SHA-256 GitHub's API gives for every asset (`digest`), so the per-ABI APKs need no file.
- All four APKs have the same versionCode (an ABI split changes only the native libraries), so
  any of them updates any older CarLink, and one can replace another of the same version when
  installed by hand. The in-app updater downloads the APK for the device's primary ABI
  (`Build.SUPPORTED_ABIS[0]`) when that asset has a checksum (`digest` or `.sha256`), else the universal
  one (`ReleaseParser`). It never steps down to a later ABI: an x86_64 unit, which may run the
  universal APK as translated arm64, and an arm64 unit missing its asset keep the universal APK.
- Native libraries are stored compressed (`useLegacyPackaging`), so Android extracts them at
  install: smaller download, slower install, and the installed app takes the extracted libraries'
  space in addition to the APK.
- `CHANGELOG.md` gets a `## [X.Y.Z] - YYYY-MM-DD` section, written for drivers. Its text becomes
  the release notes that the update popup shows (unless you pass `--notes-file`).

## The release page

The GitHub release page is the changelog text, then a line that is exactly `<!-- more -->`,
then `scripts/release-notes-footer.md` with its placeholders filled in (`{{TAG}}`, `{{APK}}`,
`{{DOWNLOADS}}` (the table of APKs with sizes), `{{CERT}}`): screenshots, download
and install steps, how to check a download, the signing certificate, the CarPlay notice, and source and license. `scripts/release.sh`
refuses to publish a page that still contains a `{{placeholder}}`.

- **The in-app popup shows only the text above `<!-- more -->`** (`ReleaseInfo.MORE_MARKER`), so
  keep everything a driver should read in the popup above it, and the install material below.
- If your notes file already contains a `<!-- more -->` line, the script adds no footer: you
  then write the whole page yourself.
- Keep the footer consistent with the README: the same CarPlay notice, the same "Android 7.1 or
  newer", the same certificate fingerprint and the same Diagnostics path. When you change one,
  change the other. A published page can be edited on GitHub (or with `gh release edit`)
  without touching its assets.

## The signing key

| File | Holds |
|---|---|
| `~/.carlink-private/release/carlink-release.jks` | the release keystore |
| `~/.carlink-private/release/signing.env` | `ANDROID_KEYSTORE_PATH`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD` (read by `app/build.gradle.kts`) |
| `~/.carlink-private/offline-mfi/` | the CarPlay accessory identity (`identity.pk8`, `certificate.p7b`) |

The certificate's SHA-256 is
`03:74:68:CA:5B:EB:70:EA:5F:68:54:33:29:B0:33:68:24:7D:FB:39:3D:3F:62:6A:6B:47:2D:10:E5:65:7D:21`.
It is pinned in `app/src/main/java/com/carlink/app/update/UpdateVerifier.kt` (`ReleaseKey`), and
`scripts/release.sh` reads it from there.

**Back the key up.** Copy `~/.carlink-private/` (keystore, `signing.env` and `offline-mfi/`) to
at least two places you control and that are not this computer, for example an encrypted USB
stick and an encrypted password-manager attachment. Keep the passwords with it.

**If the key is lost, nobody can update CarLink any more.** Android installs an update only when
it is signed with the same key as the installed app, and the in-app updater refuses any other
key. A new key would mean a new app: every user would have to uninstall CarLink (losing its
settings and phone pairings) and install it again by hand. If the key leaks, anyone can sign an
"update" that installed copies would accept; treat it like a password.

Never commit any of these files. `.gitignore` blocks `*.jks`, `*.keystore`, `*.pk8`, `*.p7b`,
`*.apk` and `dist/`, but check `git status` anyway.

## Release steps

1. On `main`, with everything committed and pushed: set `versionName` in
   `app/build.gradle.kts` and add the `CHANGELOG.md` section. Commit and push.
2. Build and check, without publishing:

   ```sh
   scripts/release.sh 1.0.0
   ```

   It stops with `release: ERROR: …` at the first problem. In order it checks that:
   1. the tree is clean, the branch is `main`, and `versionName` is `1.0.0`;
   2. `~/.carlink-private/release/signing.env` exists and sets all four signing variables (it is
      sourced, never printed);
   3. `~/.carlink-private/offline-mfi/identity.pk8` exists (`DIPLAY_AUTH_ASSETS_DIR` is set to
      `~/.carlink-private`, so the APK carries CarPlay's identity);
   4. `dev.sh test` passes (resource collisions and all unit-test suites);
   5. `:app:assembleRelease -Pcarlink.abiSplits=true` builds (R8 and lint vital) the universal
      APK and one per ABI;
   6. for every APK, `apksigner verify --print-certs` shows exactly one signer, the pinned
      certificate; the APK contains `assets/offline-mfi/`; it is not debuggable; its package,
      versionCode and versionName are right; and it carries native libraries for exactly its
      ABI (the universal one for all three);
   7. it copies the APKs to `dist/` (`CarLink-1.0.0.apk`, `CarLink-1.0.0-arm64-v8a.apk`, …) and
      writes a `.sha256` next to each (only the universal one's is uploaded).
3. Install `dist/CarLink-1.0.0.apk` (and the per-ABI APK for the tablet) on the test tablet and check CarPlay and Android Auto over
   USB and wirelessly (the `carlink-device` skill). The release package `com.carlink.app` installs
   next to the debug build; stop or uninstall one of them for a clean test.
4. Publish:

   ```sh
   scripts/release.sh 1.0.0 --publish                 # notes from CHANGELOG.md
   scripts/release.sh 1.0.0 --notes-file notes.md --publish
   ```

   This repeats every check and the build, then also requires that `main` equals `origin/main`
   (the release's source must be public under the AGPL), that the tag does not exist yet, and
   that `gh` is logged in. It then creates the annotated tag `v1.0.0`, pushes it, and runs
   `gh release create v1.0.0 <the four APKs and CarLink-1.0.0.apk.sha256> --title
   "CarLink 1.0.0" --notes-file … --latest` (a full release, not a pre-release, marked latest),
   with the notes followed by `<!-- more -->` and the footer (see "The release page").
   Last, it compares the SHA-256 GitHub gives for each file with the one in `dist/`.
   Installed copies see the release within six hours.

## Beta versions (pre-releases)

A beta is an ordinary release (same `vX.Y.Z` tag, same assets, same key and checks)
that GitHub marks as a pre-release. Only copies set to Settings › About › Versions you get › **Beta**
see it: they read `GET /repos/F-e-n-y-x/CarLink/releases?per_page=20` instead of
`releases/latest` and take the highest usable version, pre-release or not
(`ReleaseParser.newest`). Every other copy keeps reading `releases/latest`, which GitHub never
points at a pre-release. The download is verified exactly as for a release.

```sh
scripts/release.sh 1.0.16                          # build and check, as for a release
scripts/release.sh 1.0.16 --prerelease --publish   # tag v1.0.16, "CarLink 1.0.16 (beta)"
```

`--prerelease` changes only the last step: `gh release create … --prerelease --latest=false`.
All checks (branch `main` equal to `origin/main`, the changelog section, tests, signer) still run.

- The `test-<date>` builds for one reporter are something else: the separate package
  `com.carlink.app.hudtest`, with a tag the updater never offers.
- The version number is used up: the next build, test or release, needs a higher version.
- To make a tested pre-release the release for everyone, without rebuilding:
  `gh release edit v1.0.16 --prerelease=false --latest` (and edit the title).
- A driver who goes back to Stable keeps the installed beta until a higher release
  appears; Android cannot install a lower versionCode over it.

A rehearsal on another branch: `CARLINK_RELEASE_ALLOW_BRANCH=1 scripts/release.sh 1.0.0`. It runs
every check except the branch and refuses `--publish`.

If publishing fails after the tag was pushed, finish the release in GitHub's web page with the four
APKs and `CarLink-1.0.0.apk.sha256` from `dist/`, or delete the tag (`git push origin :refs/tags/v1.0.0` and `git tag -d v1.0.0`)
and run the script again. Never replace the assets of a published release: copies that already
downloaded it would see a checksum mismatch. Publish a new patch version instead.

## What the app checks

The updater lives in `app/src/main/java/com/carlink/app/update/` (logic, no UI) and
`ui/update/UpdateDialog.kt` (the popup).

- Only the release package `com.carlink.app`, signed with the pinned key, checks for updates.
  Debug builds (`com.carlink.app.hudtest`) and builds signed with any other key never do.
- `GET https://api.github.com/repos/F-e-n-y-x/CarLink/releases/latest` (on
  Beta, `releases?per_page=20`, pre-releases included; choosing it checks at once), at most every 6 hours
  (Home in front, setup finished, "Automatically check for updates" on, and no projection
  session starting, running or asking to switch), or when the driver taps Check for updates.
  GitHub's rate limits (403/429) are handled quietly. Only an answer starts the 6 hours: a check
  without one is tried again after 5 minutes, or as soon as Android
  reports a network if there was none (an hour when rate-limited or still without a network). GitHub cannot push to the
  app: that needs a server and Google services, which many stereos lack.
- A release is offered when its tag `vX.Y.Z` is newer than the installed version and the driver
  has not chosen "Ignore this version" for that tag.
- The APK is downloaded into the app's cache. Before installing, all three must pass, or the file
  is deleted and the popup says why: its SHA-256 equals GitHub's `digest` of the asset (else the `.sha256` asset); PackageManager reads
  it as `com.carlink.app` with a higher versionCode; its only signer is the pinned certificate.
- It is installed with a PackageInstaller session. When Android does not yet allow CarLink to
  install apps, the popup explains it and opens "Install unknown apps" for CarLink; the install
  continues when CarLink comes back to the front.
