# GFN Shortcuts

Generate home-screen shortcuts for GeForce NOW games, compatible with game launchers
like [Cocoon](https://play.google.com/store/apps/details?id=rip.moth.cocoonshell).

Each shortcut opens the game directly in the GeForce NOW app, ready to play.

## What it does

- Lists the full GeForce NOW catalog (title + store) and lets you search it.
- Signs in to GeForce NOW once (NVIDIA device-authorization flow, no password is
  stored — only a session token).
- Resolves each game to its GeForce NOW **app id (UUID)** so the official app opens
  the right title.
- Creates a home-screen shortcut for any game using a **pinned shortcut**
  (`ShortcutManager.requestPinShortcut`) with a legacy `INSTALL_SHORTCUT` broadcast
  fallback. Cocoon supports both.
- Optional **auto-play**: an accessibility service presses the Play button for you.

## Build

Requires JDK 17 and the Android SDK (platform 34).

```bash
export JAVA_HOME=.../jdk17
export ANDROID_HOME=.../Android/sdk
./gradlew assembleDebug          # or: gradle :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## Use

1. Open the app, tap **Sign in**, open the shown link and enter the code, then approve.
   The app polls automatically and loads the game list.
2. Search or scroll to a game, tap it, then **Create**.
3. Confirm the shortcut on screen (Cocoon shows it on your home screen).

## Launch behavior

A shortcut fires `nvidia://deeplink?game-id=<UUID>&action=view-game`, which opens the
game's details page in the official GeForce NOW app.

- **Auto-play off** (default): you press **Play** once to start the stream.
- **Auto-play on**: an accessibility service presses Play for you. Enable it via the
  in-app switch (it opens Accessibility settings) or
  `Settings → Accessibility → GFN Shortcuts auto-play`.

> Note: auto-play relies on the GeForce NOW app honouring accessibility taps. On some
> devices (e.g. this Retroid) the GFN webview ignores synthetic accessibility clicks,
> so the shortcut still opens the game but you press Play manually. This is the same
> one-press behaviour as the official GeForce NOW "add to home screen" shortcuts.

## How it works (technical)

- Sign-in: NVIDIA device flow at `login.nvidia.com/device/authorize` + `/token`
  (client id `q61ddeJrVt7O90Nl-P-N7I36yctih4Ml6FyXLrb6j-U`, default NVIDIA idp).
- Region `vpcId`: `GET https://prod.cloudmatchbeta.nvidiagrid.net/v2/serverInfo`
  (with `GFNJWT <id_token>` headers) → `requestStatus.serverId`.
- Full catalog: `apps.gxn.nvidia.com/graphql`, paginated
  `apps(vpcId, language, first, after, filters) { pageInfo { … } items { id title variants { id appStore } } }`
  (authorised by the `id_token` and the standard LCARS headers). This lists every
  game the account can see — including owned titles that aren't in the public list.

A read-only public list (`static.nvidiagrid.net/.../gfnpc-en-US.json`) is shown before
sign-in as a quick preview; after sign-in it is replaced by the complete catalog. The
deep link uses each game's app UUID.

## CI/CD

GitHub Actions workflows live in `.github/workflows/`:

- **`ci.yml`** — on every push and pull request: builds the debug APK, runs the
  unit tests, runs lint, and uploads the APK as a build artifact.
- **`release.yml`** — on a `v*` tag push (or manual "Run workflow"): builds a
  release APK and publishes it to GitHub Releases with release notes.
- **`deploy.yml`** — optional: installs the APK onto an ADB-connected device from a
  self-hosted runner (see the file header for setup).

Release signing: the release build uses `keystore.properties` when present and falls
back to the debug key otherwise (fine for sideloading). To sign releases properly,
add these repository secrets and the workflow will use them:

| Secret | Value |
| ------ | ----- |
| `KEYSTORE_BASE64` | `base64 -w0 keystore.jks` |
| `KEYSTORE_PASSWORD` | keystore password |
| `KEY_ALIAS` | key alias |
| `KEY_PASSWORD` | key password |

Create the keystore once with:

```bash
keytool -genkeypair -v -keystore keystore.jks -alias gfnshortcuts \
  -keyalg RSA -keysize 2048 -validity 10000
```

The workflows need no other configuration — push the repo to GitHub and they run.
