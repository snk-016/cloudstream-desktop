# CloudStream Desktop for Windows

[Overview](../README.md) · [Install](#install-and-migrate) · [Providers](#add-a-provider) · [TMDB](#connect-tmdb) · [Playback](#choose-a-player) · [Updates](#updates-and-rollback) · [Troubleshooting](#troubleshooting)

This guide covers the **v1.1.0 Windows x64 release**. Only use repositories and media you are authorized to access.

## Install and migrate

**Before upgrading**, close the application and back up your data. Keep the previous installer and a copy of any portable folder. Use the same Windows account so saved credentials remain associated with the right user.

| Requirement | What to check |
| --- | --- |
| Windows | x64, Windows 10 build 19044 or later. The package includes Java 17. |
| Microsoft Visual C++ | [x64 Redistributable](https://aka.ms/vc14/vc_redist.x64.exe) 14.40.33810.0 or newer. The x86 package alone is insufficient. |
| Browser components | [WebView2 Evergreen Runtime](https://developer.microsoft.com/microsoft-edge/webview2/) for internal controls and browser verification. The optional managed bridge also uses .NET Framework 4.6.2 or later. |
| Network | Required for online catalogs, providers, prerequisites you need to download and update checks. |

Choose **one** package. Check the filename and compare the full hash with the matching entry in a trusted copy of `SHA256SUMS`. In PowerShell, from the download folder, run the following command for Setup.

```powershell
Get-FileHash .\CloudStream-Desktop-1.1.0-Setup.exe -Algorithm SHA256
```

- **Setup** — Run `CloudStream-Desktop-1.1.0-Setup.exe`. It embeds the MSI. Follow the Microsoft prerequisite links if prompted, then choose **Recheck**. Finish the per-user Windows installation.
- **MSI** — Use `CloudStream-windows-x64.msi` directly if you manage prerequisites yourself. Setup and MSI install the same application.
- **Portable** — Extract all of `CloudStream-windows-x64.zip` into a writable folder. Run `Check requirements.exe`, then `CloudStream.exe`. Keep the folders alongside the executable. Portable builds can still use the same Windows profile as an installed copy.

When moving from v1.0.0, keep the same installation type. Do not uninstall first solely to upgrade. Check the product name and publisher if Windows lists multiple similarly named applications. Stop if an unexpected repair or removal prompt appears. After installation, verify the version in **Settings**, then check your library, progress and download location before changing anything.

## Add a provider

A **repository** lists extensions. An **extension** can register one or more providers. A successful import only establishes that the repository could be read.

1. Get the raw repository JSON address from a maintainer you trust. Prefer HTTPS. A GitHub page displaying a file is different from its raw contents.
2. Open **Extensions → Add Repository**, paste the address and choose **Add**.
3. Open **Available** and check the compatibility badge. Choose **Install** for a **Desktop Ready** extension. An **Android Only** package requires a JVM build from its maintainer.
4. Check **Installed**. On Home, use the top-right selector to choose a provider with a catalog. For a search-only provider, use **Search** and select its filter.

![Add Extension Repository dialog with an empty URL field](images/repository.png)

Extensions run with the application's privileges. Keep checksum verification enabled. If verification fails, stop and check with the maintainer. A checksum does not establish that code is trustworthy. Never submit a private feed or session URL in an issue.

## Connect TMDB

TMDB is optional. It supplies posters, metadata and recommendations. You can browse extensions without connecting TMDB.

1. Open **Settings → TMDB → Get API Key**. Follow TMDB's instructions for a personal **v3 API key**.
2. Paste the key into **API key (v3)**. Use **Test Connection**, then **Save**. Saving validates the key before replacing the existing configuration.
3. Return Home and select **TMDB**. Open a title and review **Provider title matches**. Check the title, year, season and episode before proceeding.

Windows uses current-user DPAPI for saved keys. If you see **Connected for this session only**, the key expires on exit. A saved key takes precedence over the optional `CLOUDSTREAM_TMDB_API_KEY` environment variable. **Remove Key** removes the local copy. To disconnect completely, also remove any environment fallback and restart.

## Find and organize titles

![Search before any queries have been entered](images/search.png)

Use **Search** to enter a title, select a provider and narrow the results by type. Selecting a recent query reuses it. The × on a history chip removes that entry. Avoid **Clear History** if you want to keep other queries.

On series details, choose a season before using **Episode number → Jump**. Filter by watched state, or scroll through episodes. **Back** stays at the top of the details page. Use the arrows beside a row heading to move across the row.

Choose **Add to Library** on a title. In **Library**, use the status filters to find it again. **Continue Watching** shows titles with saved progress. External-player progress reporting depends on that player's integration.

## Choose a player

Open **Settings → Player**, select a player and use **Test Launch Active Player**. The test uses bundled media. A successful test confirms that the selected player can open the sample. Individual provider streams may have additional requirements.

![Default Video Player choices and the Test Launch button](images/players.png)

- **Internal player** is experimental. Use the overlay to adjust **Fit** (show the whole frame), **Fill** (crop to fill) or **Stretch** (change the aspect ratio). When an anime title has no recognized intro chapter, a manual opening skip can advance up to 85 seconds.
- **External players** include Windows System Default, mpv.net, Original MPV, VLC and Custom Executable. Install the player separately. For a custom player, select its executable and keep the media URL placeholder in the argument template. Avoid putting secrets into arguments.
- **Switch sources** with **S**. When alternatives exist, choose another source. Automatic recovery can try an alternative after supported failures. If the error persists, check provider access or select another episode.

![Source panel in the internal player with one controlled local file](images/sources.png)

See the [keyboard controls](../README.md#controls). Escape closes an open panel before leaving fullscreen.

## Downloads and local files

![Downloads before importing or downloading any media](images/downloads.png)

Set the destination in **Settings → Downloads & Storage**. Use **Download** where offered, then open **Downloads** to check progress or play a completed file. Expand grouped seasons to find episodes.

If a file exists but its entry is missing, check the destination and choose **Rescan Downloads**. Review the preview and choose **Import** or **Import all**. The scan checks for existing entries and leaves imported files in place. A rescan cannot recover deleted media.

## Back up your data

Use **Settings → Backup & About** for the built-in backup options. The export covers settings, library and repository records. Keep it private. For a migration, close the application and separately preserve the Windows data folder `%APPDATA%\CloudStream`, the download destination and any other media locations. Do not assume the export contains videos, extension binaries, active sessions or a transferable TMDB key. Keep the original backup until the new installation is verified.

## Updates and rollback

**Settings → Check for Updates** checks stable GitHub releases. A version check and package verification are separate steps. The app checks the signed manifest for the target version and installation type, then verifies the package size and SHA-256. Expired metadata blocks that update. Installed applications continue to work and can discover later releases.

If verification fails, keep the current version. Check the Windows clock, connection and release availability. Never bypass the verification check. Keep launching a portable installation from the original launcher after updating.

For manual recovery, close the app and save a separate copy of current data. For portable installations, restore the entire known-good application folder. For installed copies, confirm the exact product in Windows and use the previous verified installer after removing only the affected application if required. Restore compatible user data separately. Avoid overwriting newer data or deleting the profile to resolve an installer conflict.

## Troubleshooting

| Symptom | First action |
| --- | --- |
| No Home feed | Choose a provider in the Home menu. **None** disables the feed. Check TMDB or Extensions if no provider is available. |
| Repository loads but no installable items appear | Check the raw manifest address, compatibility badge and language filters. Ask the maintainer about a Desktop JVM package. |
| Posters appear but playback is unavailable | Check for a compatible provider match. Catalog access and playback authorization are separate. |
| Player controls are missing | Check WebView2 Evergreen, restart the app and try Test Launch. For an external player, check its path and file association. |
| A source repeatedly buffers | Try another available source. Record the displayed error category without copying playback links. |
| Update or installation fails | Verify the package type and prerequisites. Keep the last working copy and your backup. |

For an unresolved issue, [open a desktop report](https://github.com/snk-016/cloudstream-desktop/issues/new/choose) with safe reproduction steps. Omit private paths, viewing history, keys, cookies, private feeds and signed URLs.
