<div align="center">
  <img src="desktopApp/src/desktop-icons/icon-linux.png" width="76" alt="">
  <h1>CloudStream Desktop</h1>
  <p><strong>Find a film, follow a series and pick up where you left off on Windows.</strong></p>
  <p>
    <a href="#install"><img alt="Windows x64" src="https://img.shields.io/badge/Windows-x64-2563eb?style=flat"></a>&nbsp;<a href="docs/ARCHITECTURE.md"><img alt="Kotlin and Compose" src="https://img.shields.io/badge/Kotlin-Compose-7954db?style=flat"></a>
    <a href="https://github.com/snk-016/cloudstream-desktop/releases/latest"><img alt="Latest release" src="https://img.shields.io/github/v/release/snk-016/cloudstream-desktop?label=release&amp;color=5155db&amp;style=flat"></a>&nbsp;<a href="LICENSE"><img alt="GPL-3.0-only" src="https://img.shields.io/badge/license-GPL--3.0--only-4759a8?style=flat"></a>
  </p>
  <p>
    <strong><a href="https://github.com/snk-016/cloudstream-desktop/releases/download/v1.1.0/CloudStream-Desktop-1.1.0-Setup.exe">Download Setup.exe</a></strong> &nbsp;·&nbsp;
    <a href="https://github.com/snk-016/cloudstream-desktop/releases/download/v1.1.0/CloudStream-windows-x64.zip">Portable ZIP</a>
  </p>
  <a href="docs/images/showcase/home.webp"><img src="docs/images/showcase/home.webp" width="100%" alt="CloudStream Home with TMDB selected, Recep Ivedik 8 featured above rows of popular movies and series"></a>
  <p><a href="docs/USER_GUIDE.md">Guide</a> · <a href="#first-run">Quick start</a> · <a href="https://github.com/snk-016/cloudstream-desktop/releases">Releases</a> · <a href="https://github.com/snk-016/cloudstream-desktop/issues">Issues</a></p>
</div>

CloudStream Desktop is an independent, unofficial Windows adaptation of [CloudStream](https://github.com/recloudstream/cloudstream). **You choose the sources.** No providers, repositories or shared TMDB key come bundled. Use only services and media you have permission to access.

## Explore the app

| [![TMDB search results for Star Trek](docs/images/showcase/find.webp)](docs/images/showcase/find.webp) | [![Interstellar details with rating, five provider match candidates and library action](docs/images/showcase/movie.webp)](docs/images/showcase/movie.webp) |
| :--- | :--- |
| **Search** · Filter results by provider or type. | **Details** · Check matches and save a title. |
| [![The Expanse season selector, episode list and persistent Back button](docs/images/showcase/seasons.webp)](docs/images/showcase/seasons.webp) | [![Internal and external player choices in Windows settings](docs/images/showcase/players.webp)](docs/images/showcase/players.webp) |
| **Episodes** · Switch seasons or jump ahead. | **Players** · Choose internal or external playback. |

Search across providers, keep a watchlist and resume from **Continue Watching**. Download supported media for offline playback or use **Rescan Downloads** to find existing files.

## Inside the Windows player

[![Big Buck Bunny playing locally with seek, track, subtitle and speed controls visible](docs/images/showcase/watch.webp)](docs/images/showcase/watch.webp)

The experimental internal player integrates **libmpv** with a native Windows playback window, Direct3D 11 video and hardware decoding where supported. Switch audio tracks, subtitles and video fit without leaving playback.

- **Source recovery** can try another available stream after a recoverable failure while keeping your position and pause state.
- **Protected playback** uses a local relay for supported HLS and progressive streams. Authentication, access restrictions and encryption limits still apply.
- **Anime playback** offers a manual skip of up to 85 seconds on eligible titles without a recognized opening chapter.

### Controls

Use **Space** to pause, **← / →** to seek and **F** for fullscreen.

<details>
<summary>All internal player shortcuts</summary>

| Keys | Action |
| --- | --- |
| Space · M | Pause or resume · Mute |
| ← / → · ↑ / ↓ | Seek 10 seconds · Adjust volume |
| F or F11 · Esc | Toggle fullscreen · Close a panel or leave fullscreen |
| S · A · T · V | Sources · Audio · Subtitles · Speed |
| E · P / N | Episodes · Previous or next episode when available |
| R | Cycle Fit, Fill and Stretch |

External players use their own shortcuts. Progress reporting varies by player.

</details>

## Install

**v1.1.0 requires Windows 10 x64 build 19044 or later.** Java 17 is bundled. Install the [Visual C++ x64 Redistributable](https://aka.ms/vc14/vc_redist.x64.exe) 14.40.33810.0 or newer. Internal playback and browser verification also require [WebView2 Evergreen](https://developer.microsoft.com/microsoft-edge/webview2/).

Check your download against [SHA256SUMS](https://github.com/snk-016/cloudstream-desktop/releases/download/v1.1.0/SHA256SUMS), then choose one method.

- **[Setup.exe](https://github.com/snk-016/cloudstream-desktop/releases/download/v1.1.0/CloudStream-Desktop-1.1.0-Setup.exe) · Recommended** — Run under your normal Windows account. Setup includes the MSI. Install any missing prerequisites and select **Recheck**.
- **[Portable ZIP](https://github.com/snk-016/cloudstream-desktop/releases/download/v1.1.0/CloudStream-windows-x64.zip)** — Extract into a writable folder. Run `Check requirements.exe`, then `CloudStream.exe`. Portable and installed copies can share profile data.
- **[MSI](https://github.com/snk-016/cloudstream-desktop/releases/download/v1.1.0/CloudStream-windows-x64.msi) · Advanced** — Use Windows Installer directly if you manage prerequisites yourself.

Upgrading from v1.0.0? Back up your data and follow the [manual migration guide](docs/USER_GUIDE.md#install-and-migrate). The [v1.0.0 Linux release](https://github.com/snk-016/cloudstream-desktop/releases/tag/v1.0.0) remains available.

## First run

1. **Choose a catalog.** For TMDB discovery, open **Settings → TMDB → Get API Key**. Enter your personal v3 key, select **Test Connection**, then **Save**. Choose TMDB on Home or skip this step to browse a provider directly.
2. **Add a trusted repository.** Under **Extensions → Add Repository**, paste its raw JSON URL and select **Add**. Extensions run with your app privileges.
3. **Install a compatible provider.** Choose a **Desktop Ready** extension under **Available** and confirm it appears under **Installed**.
4. **Pick a player.** Open **Settings → Player** and choose the internal player, mpv.net, MPV, VLC, Windows System Default or a custom executable. Check it with **Test Launch Active Player**.
5. **Start watching.** Search for a title, confirm the provider match and choose a source. TMDB supplies metadata. Playback requires a compatible source or a local file.

## Updates and security

**Settings → Check for Updates** finds stable releases. Before installing, the updater checks the Ed25519 signature and expiry of the manifest, then verifies package size and SHA-256. The Windows installers are **not Authenticode-signed**.

Windows protects saved TMDB credentials with current-user DPAPI. Keep backups, cookies and logs private. [Report a security issue privately](SECURITY.md).

<details>
<summary>Known limitations and recovery</summary>

Startup and provider matching may take time. Artwork and playable sources depend on the provider. Intermittent 1080p60 frame loss and memory growth during longer sessions remain under investigation. Keep the matching MSI for repairs and avoid manual downgrades, which can remove a newer installation.

[Release notes](docs/releases/v1.1.0.md#known-limitations) · [Recovery guide](docs/USER_GUIDE.md#updates-and-rollback)

</details>

## Build from source

<details>
<summary>Kotlin, Compose Multiplatform and the Windows build</summary>

The Kotlin desktop app uses Compose Multiplatform for the interface and a native Windows bridge for playback. `:desktopApp` owns the UI and entry point, `:shared` coordinates playback, extensions and downloads, and `:library` provides the JVM provider API, networking and browser sessions.

With a 64-bit JDK 17, run the Gradle wrapper from the repository root in PowerShell.

```powershell
.\gradlew.bat --no-daemon --no-build-cache --no-configuration-cache verifyDesktop
```

The development image is under `build/windows/desktopApp/compose/binaries/main/app/CloudStream`. Use a separate development profile. The installer and native player need additional packaging inputs.

[Architecture](docs/ARCHITECTURE.md) · [Windows packaging](tools/release/BUILD.md)

</details>

## Contribute

[Report a desktop bug or suggest a feature](https://github.com/snk-016/cloudstream-desktop/issues/new/choose). Include the app version, Windows build, installation type, player and steps to reproduce. Remove credentials, personal paths and sensitive URLs. Send provider-specific issues to the extension maintainer.

Discuss substantial changes first. Keep pull requests focused and include tests or Windows reproduction steps. Exclude provider packages, profiles and build outputs.

## Credits and license

[GNU GPL v3 only](LICENSE). Original code, APIs and artwork by [CloudStream contributors](https://github.com/recloudstream/cloudstream/graphs/contributors). The integrated player adapts [errorcode26’s desktop implementation](https://github.com/errorcode26/cloudstream-desktop-unofficial/tree/5892a1ac6acb0469fdd6be64c4a5631090905e18). Thanks to the mpv, FFmpeg, MediaMP, Kotlin, Compose and OpenJDK communities.

[Third-party notices](THIRD_PARTY_NOTICES.md) · [Player credits](tools/release/PLAYER-NOTICES.md) · [Corresponding source](docs/ARCHITECTURE.md#source-and-licenses)

Player frame from [Big Buck Bunny](https://peach.blender.org/about/), © 2008 Blender Foundation / www.bigbuckbunny.org, [CC BY 3.0](https://creativecommons.org/licenses/by/3.0/), shown with CloudStream controls. Catalog artwork belongs to its respective rights holders.

<img src="desktopApp/src/jvmMain/resources/tmdb.svg" width="104" alt="TMDB">

This product uses the TMDB API but is not endorsed or certified by TMDB.
