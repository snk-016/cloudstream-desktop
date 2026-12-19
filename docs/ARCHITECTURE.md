# CloudStream Desktop architecture

[Overview](../README.md) · [User guide](USER_GUIDE.md) · [v1.1.0 release notes](releases/v1.1.0.md)

The v1.1.0 distribution target is **Windows x64**. Kotlin Multiplatform keeps shared domain logic and JVM compatibility code separate from Windows-specific playback, credential storage and packaging. The existing Linux sources remain in the tree for future work.

## Component boundaries

| Component | Responsibility |
| --- | --- |
| `:desktopApp` | Compose Desktop window, navigation, screen state, Windows player host integration and application updates |
| `:shared` | Library, search, downloads, extension coordination, external player launching, media preparation and playback relay |
| `:library` | CloudStream API compatibility, JVM networking, browser-session resolution and TMDB access |
| Native player host | JNI bridge, Windows video surface, libmpv and local WebView2 control overlay |

A repository supplies extension manifests. The JVM loader registers compatible providers dynamically. A provider can support browsing, search, details and source extraction independently. A successful search does not establish that extraction, playback or download will work. Android API compatibility shims support existing provider interfaces. An Android-only DEX package cannot run directly on this JVM.

**Trust boundary.** A repository checksum can detect a changed download. Extensions still execute with application privileges. The Windows application ships without provider packages. TMDB discovery is a separate metadata path using a personal credential. Windows protects a locally saved key with current-user DPAPI.

## From a title to a frame

1. Compose opens a provider title or asks installed providers to match a TMDB title. The selected episode and source become a playback request.
2. The playback coordinator selects the internal or external path. For internal playback, media preparation distinguishes local downloads, supported direct URLs and requests requiring a relay. Unsupported combinations are rejected.
3. The Windows host attaches a native child surface to the desktop window. libmpv owns video presentation using `vo=gpu`, Direct3D 11 and D3D11VA where supported. The qualified Windows audio path used WASAPI. Video frames do not need to be copied into Compose on every refresh.
4. WebView2 presents local controls over the video. The overlay passes commands to the host and receives playback state. Browser-based provider verification uses a separate bridge. The player overlay is not a general-purpose provider browser.
5. On a source change, the controller tracks the intended position and pause state. A bounded recovery cycle considers alternate sources and previous successes. Access denial, interruption, an unsupported stream and a stalled source require different responses. User pause and startup buffering alone are insufficient evidence of failure.

The external path launches the selected player or Windows association. Capabilities vary by player. In particular, process launch alone does not provide playback position. Supported integrations use a player-specific communication channel.

## Sessions and relay lifetime

The application resolves applicable cookies and supported headers for a media destination. Selected protected requests are routed through an expiring loopback listener. The player receives a scoped local URL. Treat that URL as sensitive while the session is active.

- Outbound requests use explicit cookie handling, normal TLS verification, destination validation and controlled redirects. Credentials are scoped to permitted destinations. The relay is not an arbitrary URL proxy.
- Progressive requests validate byte ranges and upstream responses. HLS playlists are parsed and rewritten into known local routes. The route table has both a count limit and a URL budget. Legacy cache hints can be handled without granting new access.
- Interrupted segment reads and lack of progress are considered alongside player state. Repeated failures can end the attempt. The relay does not bypass authentication, DRM or access controls.
- Closing a relay cancels outstanding calls, clears playlist mappings, stops its HTTP server and workers, and returns its session slot. The player releases media separately from destruction of the native host and WebView2 controller. This distinction matters when switching episodes inside one window.

## Downloads and measurements

The download queue retains identity, status and destination metadata. Rescan previews candidate files and rechecks them before import. The Windows UI previously measured every episode in an expanded series. Stable keys and lazy season and episode rows now allow the list to render visible content without laying out the entire collection.

A controlled Windows 10 x64 comparison used a Ryzen 5 3500U, integrated Radeon Vega 8, about 18 GiB usable RAM and a synthetic expanded series of **2,000 episodes**. These are reported first-view results from the before/after qualification, with two runs per build.

| Main application metric | Before lazy rows | With lazy rows |
| --- | ---: | ---: |
| Mean peak working set | 1,270.7 MiB | 301.6 MiB |
| Mean peak private bytes | 1,409.3 MiB | 385.2 MiB |
| Mean worst sampled event-thread delay | 7,981 ms | 372 ms |

Working set includes resident shared pages. Private bytes measure private commitment. Neither measures retained Java objects. The event-thread sample is a responsiveness proxy, not a frame-time percentile. These figures describe the fixture and hardware above. They do not measure every provider, total process-tree memory or the difference from the published v1.0.0 build.

A separate 24-cycle session showed about **1.89 MiB per cycle** of fitted private growth after four warm-up cycles. JVM heap capacity stayed flat at the sampled boundaries. No surviving WebView2 children were observed there. This does not establish a leak or identify an allocation owner. Intermittent 1080p60 output loss also remains open. Successful long playback did not eliminate shorter failures.

## Update verification

The update manager checks stable GitHub Releases for the configured repository. Installation requires an Ed25519 signature over the manifest bytes, verified against the application’s pinned public key. The updater checks repository, tag, newer version, expiration, a unique asset for the installation type, size and SHA-256. The update helper verifies the package again before handoff.

Windows Installer handles the MSI path. The portable updater stages a separate image, checks that it starts and then atomically replaces the active-image pointer. Preserve the original launcher. This mechanism does not roll back user data. A detached manifest signature, Windows executable signing and a published checksum list are separate controls.

## Build and packaging

Use Temurin JDK 17 x64 and the Gradle wrapper. The [README build command](../README.md#build-from-source) runs the desktop verification task. Keep the build profile independent of normal user data. A development image and a release installer have different inputs.

For a release reconstruction, start with the matching **Application Source** archive. Its `tools/release/BUILD.md` and `native/README.md` describe the prepared source tree, Windows toolchain, JNI build and packaging. Keep the matching native host and control definitions together. Package the Windows dependency set, WebView2 bridge, player binaries, Java runtime and license resources. Preserve separate MSI and portable identities. The Setup wrapper embeds the standalone MSI and checks external prerequisites.

The Windows updater selects the MSI for installed copies and the Windows ZIP for portable copies. Review the Windows-only asset list before generating metadata. Older cross-platform packaging examples may still enumerate Linux files.

## Source and licenses

CloudStream Desktop and its integrated host use [GPL-3.0-only](../LICENSE). The original application and API come from [recloudstream/cloudstream](https://github.com/recloudstream/cloudstream). Native integration adapts [errorcode26's GPLv3 desktop player](https://github.com/errorcode26/cloudstream-desktop-unofficial/tree/5892a1ac6acb0469fdd6be64c4a5631090905e18), with MediaMP interop attribution in the [player notices](../tools/release/PLAYER-NOTICES.md). libmpv is dynamically loaded and replaceable with a compatible build. Preserve the component-specific terms and notices.

The Windows release inventory pairs the binaries with these files. Consult [GitHub Releases](https://github.com/snk-016/cloudstream-desktop/releases) for published versions. A GitHub source snapshot alone does not contain all dependency sources.

| Companion | Contents |
| --- | --- |
| `CloudStream-Desktop-1.1.0-Application-Source.tar.gz` | Prepared application, native host, bridge and packaging sources |
| `CloudStream-Desktop-1.1.0-Player-Source.tar` | libmpv, FFmpeg, supporting source trees and build recipes |
| `CloudStream-Desktop-1.1.0-Runtime-Source.tar` | Temurin/OpenJDK and installer tool sources |
| `CloudStream-Desktop-1.1.0-Notices.zip` | Distribution licenses and attributions |
| `SOURCE-ACCESS.md` · `SHA256SUMS` | Source instructions and checksums for the set |

See [third-party notices](../THIRD_PARTY_NOTICES.md) for upstream credits, individual licenses and distribution information.
