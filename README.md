# Player

Player is a customized Android video player based on
[Next Player v0.22.0](https://github.com/anilbeesetti/nextplayer/releases/tag/v0.22.0).
It is written in Kotlin with Jetpack Compose and distributed under the GNU GPL v3.

This fork adds direct online playback, frame screenshots, custom branding,
and a redesigned About page. The optimized APK targets ARMv8 (arm64-v8a) only.

## Custom features

- Paste HTTP, HTTPS, HLS, DASH, or RTSP links in the Network tab and play them directly.
- Capture the visible video frame from the player controls and save it under `Pictures/Player`.
- In Settings → Subtitle, choose a local TTF/OTF font, switch subtitle text between
  white and yellow, and enable a black text shadow. Custom appearance takes precedence
  over styles embedded in subtitle files; system caption style can still be selected.
- Use the supplied Player launcher icon without adaptive-icon zoom.
- Long-press a video for Rename, Share, Info, and Delete. Deletion requests the
  required Android permission and refreshes the library; failed requests show a message.
- Show Mobile Tina Instagram and developer Telegram destinations in a modern About screen.
- Minify, shrink, rename, and repackage release code with R8.
- Keep navigation to Home and Network. The More tab and its History and Trash screens have been removed from the source.
- Start with Videos, List layout, Date / Newest sorting, and all eight metadata fields enabled. Apply these defaults once when upgrading; later Quick settings changes remain saved.

The legacy SMB, FTP, SFTP, and WebDAV browsing and playback implementation and its
third-party protocol dependencies have been removed.

## Build

Use JDK 17 and the checked-in wrapper:

```bash
./gradlew assembleRelease-with-debug-signing
```

The ARM64 APK is written to:

```text
app/build/outputs/apk/release-with-debug-signing/app-arm64-v8a-release-with-debug-signing.apk
```

Pull requests run the minified ARM64 build, unit tests, and ktlint.
The downloadable GitHub Actions artifact is named `Player-arm64-v8a`.

## Upstream

Player retains the original package structure and the upstream player, library,
subtitle, decoder, Android TV, and appearance functionality from
Next Player. See the original project for its full history and contributors:
[anilbeesetti/nextplayer](https://github.com/anilbeesetti/nextplayer).

## License

GNU General Public License v3.0. See [LICENSE](LICENSE).
