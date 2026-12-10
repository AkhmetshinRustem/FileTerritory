# FileTerritory

English · [Русский](README.ru.md)

FileTerritory is an open-source Android file manager for people who work with local storage, network shares, archives, and encrypted volumes on their phones or tablets.

## Features

- Browse internal storage, SD cards, USB drives, and network folders in tabs. Connect via SMB 3, FTP/FTPS, or SFTP, or open an SSH terminal with password or key authentication.
- Find files by name or search inside text, source code, PDFs with a text layer, and supported office documents. Explore disk usage as a treemap or a folder tree, including open network folders and mounted containers.
- Work with ZIP, TAR, 7z, and RAR archives. Open supported VeraCrypt and TrueCrypt volumes in read-only mode. View text and PDFs inside mounted volumes and save edited copies outside them.
- View images, play audio and video, preview documents, and edit source files with syntax highlighting and encoding selection.
- Rotate, reorder, remove, or add PDF pages. Convert media and run offline English or Russian OCR on images and PDFs. OCR exports editable DOCX or plain text. Complex layouts may vary from the original.

## Download and install

**Android 14 or later.** The APK includes ARM and x86 builds, in both 32-bit and 64-bit variants.

1. Download `FileTerritory-0.43.4.apk` from [GitHub Releases](../../releases/tag/v0.43.4).
2. Open the APK on your Android device. If Android asks, allow your browser or file manager to install apps from this source, then complete the installation.
3. If you already have FileTerritory installed, updates require an APK signed with the same certificate.

## Build from source

Use JDK 17, Android SDK Platform 35, and Android SDK Build Tools 35.0.0. From the repository root, run `pwsh -File ./Prepare-FFmpeg.ps1` to fetch and verify the exact FFmpegKit dependency. Windows PowerShell users can run `powershell -ExecutionPolicy Bypass -File .\Prepare-FFmpeg.ps1`.

On Windows run `.\gradlew.bat :app:assembleDebug :app:lintDebug`. On macOS or Linux run `sh ./gradlew :app:assembleDebug :app:lintDebug`. Find the locally signed test APK at `app/build/outputs/apk/debug/app-debug.apk`. The GitHub APK uses the release variant with Android debugging disabled and the previous release signing certificate.

## License

FileTerritory is licensed under [GNU GPL v3 only](LICENSE). See [third-party licenses and source references](THIRD_PARTY.md). The corresponding third-party source archives for the APK are available in [the same release](../../releases/tag/v0.43.4).
