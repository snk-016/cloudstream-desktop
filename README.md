<p align="center"><img src="desktopApp/src/desktop-icons/icon-linux.png" width="112" alt="CloudStream Desktop logo"></p>

# CloudStream Desktop

CloudStream Desktop is an unofficial community adaptation of [CloudStream](https://github.com/recloudstream/cloudstream) for Windows and Linux. Browse movies and series with TMDB, search your installed extensions, organize your library, and play or download supported media from a native desktop interface.

[GitHub Releases](https://github.com/snk-016/cloudstream-desktop/releases) · [Report an issue](https://github.com/snk-016/cloudstream-desktop/issues/new/choose)

## Download and installation

All Windows and Linux packages below include Java 17. Source archives, checksum files, and license bundles are reference downloads. They cannot install the app.

### Windows x64 — Recommended installation

**Setup.exe alone cannot install CloudStream Desktop.** Download **both** files into the **same folder**, keep their original names, and then run Setup.exe.

1. [Download Setup.exe](https://github.com/snk-016/cloudstream-desktop/releases/download/v1.0.0/CloudStream-Desktop-1.0.0-Setup.exe)
2. [Download the matching Windows x64 MSI](https://github.com/snk-016/cloudstream-desktop/releases/download/v1.0.0/CloudStream-Desktop-1.0.0-windows-x64.msi)
3. Open Setup.exe. Follow its prerequisite checks, select **Recheck** if you installed a missing runtime, and then select **Install application**. The MSI creates a **CloudStream Desktop (Public)** desktop shortcut and Start Menu group.

The Windows installers are unsigned. Windows may show a publisher or SmartScreen warning. Verify the files against the release [SHA256SUMS](https://github.com/snk-016/cloudstream-desktop/releases/download/v1.0.0/SHA256SUMS) before running them.

### Windows x64 — Direct MSI installation

[Download and run the Windows x64 MSI](https://github.com/snk-016/cloudstream-desktop/releases/download/v1.0.0/CloudStream-Desktop-1.0.0-windows-x64.msi) when the prerequisites are ready. Use Windows 10 build 19044 or later, or Windows 11, on x64. The application needs the Microsoft Visual C++ v14 Redistributable for x64, version 14.40.33810.0 or later. Install it separately if it is missing. [Microsoft Visual C++ Redistributable downloads](https://learn.microsoft.com/en-us/cpp/windows/latest-supported-vc-redist)

WebView2 Evergreen Runtime and .NET Framework 4.6.2 or later are optional for browser verification. Configure mpv.net, mpv, or VLC separately for external playback. [Microsoft WebView2 Runtime](https://developer.microsoft.com/microsoft-edge/webview2/)

### Windows x64 — Portable ZIP

[Download the Windows x64 portable ZIP](https://github.com/snk-016/cloudstream-desktop/releases/download/v1.0.0/CloudStream-Desktop-1.0.0-windows-x64.zip), extract the entire archive, and run `CloudStream Desktop.exe`. The same Windows and Visual C++ requirements apply.

### Linux x64 — Portable archive

[Download the Linux x64 tar.gz](https://github.com/snk-016/cloudstream-desktop/releases/download/v1.0.0/CloudStream-Desktop-1.0.0-linux-x64.tar.gz) and extract it. Use a glibc-based x64 Linux desktop with X11 or XWayland, OpenGL dispatch, Fontconfig, and installed fonts.

```sh
tar -xzf CloudStream-Desktop-1.0.0-linux-x64.tar.gz
cd 'CloudStream Desktop'
./Start-CloudStream-Desktop.sh --check
./Start-CloudStream-Desktop.sh
```

[Release assets](https://github.com/snk-016/cloudstream-desktop/releases/tag/v1.0.0) · [Windows notices and packaging source](https://github.com/snk-016/cloudstream-desktop/releases/download/v1.0.0/CloudStream-Desktop-1.0.0-Windows-Notices-and-Source.tar.gz) · [Linux licenses and notices](https://github.com/snk-016/cloudstream-desktop/releases/download/v1.0.0/CloudStream-Desktop-1.0.0-Linux-Licenses.tar.gz) · [Corresponding source and build scripts](https://github.com/snk-016/cloudstream-desktop/releases/download/v1.0.0/CloudStream-Desktop-1.0.0-Corresponding-Source.tar)

## Screenshots

CloudStream Desktop running on Windows with sample titles and extensions.

![Home carousel and content rows](assets/screenshots/home.png)

| Title details and extension availability | Keyboard focus in the stream source picker |
| --- | --- |
| ![Title details with scrollable extension matches](assets/screenshots/details.png) | ![Stream source picker with visible keyboard focus](assets/screenshots/sources.png) |

## What you can do

- Discover movies and TV with TMDB. Browse the Home carousel, view artwork, ratings and release dates, search the catalog, and see matching titles from installed extensions.
- Add your own extension repositories by URL. Install, update and manage compatible JVM extensions from the Extensions screen. The app ships with zero extensions and zero predefined repository URLs.
- Play supported streams in mpv.net, mpv or VLC. Configure an executable path if your player is installed in a custom location.
- Save titles to your library and manage watch history and downloads. Downloaded media can be played offline when the source supports downloads.
- Navigate provider and source selectors with the mouse or keyboard. Use the arrows or horizontal scrolling to move through providers and press Enter to select the focused entry.

## Extensions

CloudStream Desktop ships with zero bundled extensions and zero preset repositories. To add the independent 3arabi Desktop repository, open **Extensions → Add Repository** and follow its installation instructions. [3arabi Desktop repository](https://github.com/snk-016/3arabi-desktop) · [Import instructions](https://github.com/snk-016/3arabi-desktop#install)

## TMDB catalog

Obtain an API key authorized for your use from [TMDB](https://developer.themoviedb.org/docs/getting-started). Set the `CLOUDSTREAM_TMDB_API_KEY` environment variable for the application process and restart the app. The public source and builds omit a shared TMDB key. Your library and extension management remain available before TMDB is configured.

<img src="assets/tmdb-logo.svg" width="92" alt="The Movie Database">

This product uses the TMDB API but is not endorsed or certified by TMDB.

Movie and TV metadata and artwork come from [The Movie Database](https://www.themoviedb.org). See the [third-party notices](THIRD_PARTY_NOTICES.md) for logo attribution.

## Known limitations

- Catalog availability, playback and downloads depend on the media source and your extensions. Progressive and HLS support varies by player and source. Some DASH or authenticated streams require a compatible external player.
- The public build keeps SDK compatibility types for the legacy CineMM redirect, Videa and NineAnime helpers. Extensions that rely on those implementations may have fewer working sources.
- Google account sign-in requires an authorized Desktop OAuth client. Extensions may also have separate access requirements.

## Build from source

Use Temurin JDK 17 x64, preferably the exact version pinned in the [release workflow](.github/workflows/release.yml). The Gradle wrapper resolves the locked dependencies.

```sh
./gradlew :desktopApp:run
./gradlew verifyDesktop
```

On Windows, use `gradlew.bat` from PowerShell. Building the Windows bridge uses Windows PowerShell 5.1, the x64 .NET Framework C# compiler and the pinned WebView2 SDK. MSI assembly also requires WiX 3. The [Desktop CI](.github/workflows/desktop-independent.yml) and [release workflow](.github/workflows/release.yml) show the build and packaging commands.

To verify the provider SDK, run `bash tools/provider-sdk/verify-stage.sh EMPTY_OUTPUT_DIR` with a fresh output directory. See the [SDK workflow](.github/workflows/provider-sdk-stage-a.yml) for build and distribution steps.

## Contribute

Open an [issue](https://github.com/snk-016/cloudstream-desktop/issues/new/choose) with the app version, operating system, reproduction steps and expected result. Keep credentials, cookies and personal data out of screenshots and logs. For security issues, follow the [private reporting instructions](SECURITY.md).

For code changes, open a focused pull request and run `verifyDesktop` on the affected platform. Keep application changes independent of provider packages and repository URLs.

## Credits and license

CloudStream Desktop builds on the work of the [original CloudStream project](https://github.com/recloudstream/cloudstream) and its [contributors](https://github.com/recloudstream/cloudstream/graphs/contributors). This repository is maintained independently and uses the original project name and artwork to identify its origin.

The application is distributed under the [GNU General Public License version 3](LICENSE). See the [third-party notices](THIRD_PARTY_NOTICES.md) and source headers for other applicable terms.
