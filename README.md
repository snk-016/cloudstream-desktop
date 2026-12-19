<div align="center">
  <h1>CloudStream Desktop</h1>
  <p>Browse a catalog, organize a watchlist and play media from sources you choose.</p>
  <p>
    <img alt="Release 1.1.0" src="https://img.shields.io/badge/release-1.1.0-4856dc">
    <img alt="Target Windows x64" src="https://img.shields.io/badge/Windows-x64-1768b3">
    <a href="LICENSE"><img alt="GPL-3.0-only" src="https://img.shields.io/badge/license-GPL--3.0--only-237657"></a>
  </p>
  <p><a href="#install">Install</a> · <a href="#first-run">First run</a> · <a href="docs/USER_GUIDE.md">User guide</a> · <a href="docs/releases/v1.1.0.md">Release notes</a> · <a href="docs/ARCHITECTURE.md">Architecture</a></p>
</div>

**An independent, unofficial desktop adaptation of [CloudStream](https://github.com/recloudstream/cloudstream).** This project is maintained separately from the upstream Android app. Desktop extension compatibility varies.

Start with your own TMDB key for discovery, add compatible providers from repositories you trust, or play completed downloads. No streaming providers or shared TMDB key are bundled. Only access content you have permission to use.

## What you can do

| Browse | Watch | Organize |
| --- | --- | --- |
| Search across selected providers, revisit recent searches and browse TMDB recommendations. | Use the experimental internal Windows player or hand off to an external player. | Save titles, track episodes, resume from Continue Watching and rescan downloaded files. |
| Switch seasons, jump to an episode and return to results with Back. | Change sources, tracks, playback speed and video fit from the overlay. | Review queued and completed downloads, grouped by title and season where metadata permits. |

## Install

**v1.1.0 targets Windows x64 only.** [Download Setup (recommended)](https://github.com/snk-016/cloudstream-desktop/releases/download/v1.1.0/CloudStream-Desktop-1.1.0-Setup.exe) · [Portable ZIP](https://github.com/snk-016/cloudstream-desktop/releases/download/v1.1.0/CloudStream-windows-x64.zip) · [All files and checksums](https://github.com/snk-016/cloudstream-desktop/releases/tag/v1.1.0) Linux development is deferred and the historical v1.0.0 Linux release is unchanged.

- Windows 10 x64 build 19044 or later. Java 17 is bundled.
- [Microsoft Visual C++ x64 Redistributable](https://aka.ms/vc14/vc_redist.x64.exe) 14.40.33810.0 or later.
- [Microsoft Edge WebView2 Evergreen Runtime](https://developer.microsoft.com/microsoft-edge/webview2/) for internal playback and browser-based verification.

Check the download’s SHA-256 against the accompanying checksum list. Run **`CloudStream-Desktop-1.1.0-Setup.exe`** under your normal Windows account. It contains the MSI. If Setup reports a missing prerequisite, install it from Microsoft and choose **Recheck**.

Prefer a portable copy? Extract `CloudStream-windows-x64.zip` to a writable folder, run `Check requirements.exe`, then open `CloudStream.exe`. Back up existing data before switching packages. [Installation, migration and recovery](docs/USER_GUIDE.md#install-and-migrate)

## First run

1. **Choose a catalog.** In **Settings → TMDB**, select **Get API Key**, enter your personal v3 API key, then **Test Connection** and **Save**. Select TMDB from the Home provider menu. You can skip this step and browse a provider directly.
2. **Add a provider.** In **Extensions → Add Repository**, enter a trusted raw repository JSON URL and choose **Add**. Install a **Desktop Ready** extension from **Available**. Review **Installed** before searching. TMDB supplies metadata. Playback requires a compatible source or local media.
3. **Choose a player.** Open **Settings → Player**. Select **Internal player**, Windows System Default, mpv.net, Original MPV, VLC or a custom executable. Use **Test Launch Active Player** to check your choice.
4. **Find a title.** Choose a provider or search by title. For a TMDB result, check the title match before selecting a source. Use **Add to Library** to keep the title, or **Download** where supported.

![Windows internal player showing transport controls over a local test pattern](docs/images/playback.png)

### Controls

Use the mouse wheel to scroll, row arrows to browse horizontally and **Back** to return from details. Move the pointer over video to reveal controls. With the internal player focused and menus closed, use these shortcuts.

| Keys | Action |
| --- | --- |
| Space · M | Pause or resume · Mute |
| ← / → · ↑ / ↓ | Seek 10 seconds · Adjust volume |
| F or F11 · Esc | Toggle fullscreen · Dismiss the current panel or leave fullscreen |
| S · A · T · V | Sources · Audio · Subtitles · Speed |
| E · P / N | Episodes · Previous or next episode when available |
| R | Cycle Fit, Fill and Stretch |

External players use their own controls. [More screenshots and troubleshooting](docs/USER_GUIDE.md)

## Updates, privacy and limitations

- **Settings → Check for Updates** checks GitHub Releases. The updater verifies a signed manifest and the matching package size and SHA-256 before installation. Ed25519 authenticates update metadata. The Windows installers do not carry an Authenticode signature.
- Windows protects a saved TMDB key with current-user DPAPI. Treat backups, logs, provider sessions and extension code as sensitive. Extensions execute with your application privileges. Only install code you trust.
- Playback progress depends on player integration. Provider results, subtitles and downloads vary. Hardware decoding depends on the system and media. Intermittent 1080p60 frame loss remains under investigation. See [known limitations](docs/releases/v1.1.0.md#known-limitations).

## Build from source

Use a 64-bit JDK 17 and the checked-in Gradle wrapper. From the repository root in PowerShell, run the desktop verification task.

```powershell
.\gradlew.bat --no-daemon --no-build-cache --no-configuration-cache verifyDesktop
```

The development image is under `build/windows/desktopApp/compose/binaries/main/app/CloudStream`. Keep development data separate from your normal profile. The installer and integrated native player require additional packaging inputs. See the [build and packaging overview](docs/ARCHITECTURE.md#build-and-packaging).

Kotlin and Compose Desktop provide the interface. `:shared` coordinates playback, downloads and library state. `:library` provides the JVM extension API, networking and browser sessions. [How the components work together](docs/ARCHITECTURE.md)

## Contribute

[Report a desktop bug or suggest a feature](https://github.com/snk-016/cloudstream-desktop/issues/new/choose). Include the app version, Windows build, installation type, player, reproduction steps and expected versus actual behavior. Remove personal paths, keys, cookies and media URLs. Send provider-specific issues to the extension maintainer. Never post credentials or sensitive security details publicly.

Discuss substantial changes before coding. Keep pull requests focused and include tests or clear Windows reproduction steps. Leave provider packages, local profiles and build outputs out of submissions.

## Credits and license

Licensed under [GNU GPL v3 only](LICENSE). Original code, APIs and artwork are credited to [recloudstream/cloudstream and its contributors](https://github.com/recloudstream/cloudstream/graphs/contributors). The integrated player adapts work from [errorcode26/cloudstream-desktop-unofficial](https://github.com/errorcode26/cloudstream-desktop-unofficial/tree/5892a1ac6acb0469fdd6be64c4a5631090905e18). Thanks to the mpv, FFmpeg, MediaMP, Kotlin, Compose and OpenJDK communities.

See [third-party notices](THIRD_PARTY_NOTICES.md), [player credits](tools/release/PLAYER-NOTICES.md) and [corresponding source](docs/ARCHITECTURE.md#source-and-licenses). Catalog artwork belongs to its respective rights holders. This product uses the TMDB API but is not endorsed or certified by TMDB.
