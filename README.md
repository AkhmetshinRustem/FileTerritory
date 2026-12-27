# FileTerritory

English · [Русский](README.ru.md)

FileTerritory is an open-source Android file manager for people who work with local storage, network shares, archives, and encrypted volumes on their phones or tablets.

Archive tabs appear alongside local, network and container tabs. When you return to an archive, its folder, scroll position, sorting and selection are restored.

Sorting has separate controls for the field and direction. The display menu includes automatic layout, list, grid, and the tile column limit. File properties share a visual layout, with format-specific details in image, audio, video, PDF, office, and text viewers.

The file-type filter has a shared menu and an active indicator, and is available in FTP, FTPS, SMB, and SFTP folders.

SSH and SFTP support password and keyboard-interactive authentication. Confirm the server fingerprint when connecting for the first time. Named SSH, SFTP, SMB and FTP/FTPS profiles can be saved in encrypted storage on the device.

SSH terminal input and SFTP streaming were improved. Saved connections use a shared card layout, and the FTP transport chooser uses one selection style.

Storage Analysis shows capacity, type totals, duplicate groups verified by SHA-256, and changes since the previous scan in the current session. Screenshot protection is enabled by default and can be changed in Settings.

The privacy audit reports app-managed data and Android security signals in separate sections. It can selectively remove saved connections, file grants, and older cache files, and clear the app copy list and in-memory thumbnails.

The privacy audit opens full-screen, groups related information, and shows explicit USB debugging states. Accessibility service package names are available in service details.

Duplicate groups support reviewing files before deletion. The cleanup chooser shows the logical size of the selected copies and checks them against a retained copy. The privacy audit explains the effects of revoking file permissions and removing saved connections.

The privacy audit can refresh application data and Android signals without closing the screen.

## Changes since v0.45.0

- Cross-storage moves recheck source contents before deletion. The text editor offers Save a copy and reads back ordinary documents after saving.
- SFTP starts in the home folder and allows navigation to the server root as permissions allow. SSH output is processed in shorter batches.
- Connect to WebDAV collections and S3 buckets over HTTPS for read-only browsing and downloads. Enter the full collection or bucket URL. S3 uses the bucket region and long-term access keys. Named profiles are optional.
- Transfer dialogs show average speed and support pausing, resuming and cancelling at transfer checkpoints. A long pause may time out a network connection.
- Inertial panning in zoomed PDFs and photos, scrolling in the editor and terminal history, less work when switching photos and buffering feedback in audio and video playback.
- Container details moved to Properties. Writable local FAT32 and exFAT imports and duplicates support up to 6 MiB within allocation limits. NTFS supports larger directory listings and remains read-only.
- Temporary media conversion, scan, PDF editing and network document data use encrypted scratch storage. Editor drafts survive screen recreation in RAM and are lost when the process ends.
- Duplicate results are paginated. The privacy audit shows old cache file sizes and timestamps. Languages follow an approximate global popularity order. DEX files are compressed in the universal APK.

Android 14+. Device, TalkBack and live server checks are pending.

## Features

- Choose from 50 new themes (40 dark and 10 light) under Settings → Appearance → Theme background. The themes have distinct gradients, card shadows and soft glow. Accent colors and visual effects can be adjusted separately.

- Browse internal storage, SD cards, USB drives, and network folders in tabs. Connect via SMB 3, FTP/FTPS, or SFTP, or open an SSH terminal with password or key authentication.
- Find files by name or search inside text, source code, PDFs with a text layer, and supported office documents. Explore disk usage as a treemap or a folder tree, including open network folders and mounted containers.
- Work with ZIP, TAR, 7z, and RAR archives. Open supported VeraCrypt and TrueCrypt volumes read-only by default. Local FAT32 volumes support creating empty files and folders, importing files up to 6 MiB, renaming, deleting files or empty folders, and saving text edits with a change in file size. Local exFAT volumes with one FAT support the same file and folder actions, including importing to fragmented space and expanding nested folders. Text resizing reuses existing clusters. Writable containers can duplicate files up to 6 MiB. View text and PDFs inside mounted volumes and save edited copies outside them.
- View images, play audio and video, preview documents, and edit source files with syntax highlighting and encoding selection.
- Rotate, reorder, remove, or add PDF pages. Convert media and run offline English or Russian OCR on images and PDFs. OCR exports editable DOCX or plain text. Complex layouts may vary from the original.

## Download and install

**Android 14 or later.** The APK includes ARM and x86 builds, in both 32-bit and 64-bit variants.

1. Download `FileTerritory-0.47.0.apk` from [GitHub Releases](../../releases/tag/v0.47.0).
2. Open the APK on your Android device. If Android asks, allow your browser or file manager to install apps from this source, then complete the installation.
3. If you already have FileTerritory installed, updates require an APK signed with the same certificate.

## Build from source

Use JDK 17, Android SDK Platform 35, and Android SDK Build Tools 35.0.0. From the repository root, run `pwsh -File ./Prepare-FFmpeg.ps1` to fetch and verify the exact FFmpegKit dependency. Windows PowerShell users can run `powershell -ExecutionPolicy Bypass -File .\Prepare-FFmpeg.ps1`.

On Windows run `.\gradlew.bat :app:assembleDebug :app:lintDebug`. On macOS or Linux run `sh ./gradlew :app:assembleDebug :app:lintDebug`. Find the locally signed test APK at `app/build/outputs/apk/debug/app-debug.apk`. The GitHub APK uses the release variant with Android debugging disabled and the previous release signing certificate.

## License

FileTerritory is licensed under [GNU GPL v3 only](LICENSE). See [third-party licenses and source references](THIRD_PARTY.md). The corresponding third-party source archives for the APK are available in [the same release](../../releases/tag/v0.47.0).
