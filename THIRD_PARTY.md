# Сторонние компоненты

Уведомления о лицензиях включены в исходники и APK. В приложении они доступны через «Настройки и инструменты → О программе → Лицензии открытого ПО».

- **Bouncy Castle 1.85.2** используется для криптографии контейнеров и SMB. [Исходники релиза](https://repo.maven.apache.org/maven2/org/bouncycastle/bcprov-jdk18on/1.85.2/bcprov-jdk18on-1.85.2-sources.jar)
- **libarchive-android 1.1.7** используется для чтения RAR, чтения защищённых ZIP и записи ZIP AES-256. Java-библиотека распространяется по Apache-2.0. Файлы `classes.jar`, `proguard.txt` и четыре `libarchive-jni.so` извлечены без изменений из официального AAR. Проект использует эти компоненты напрямую, чтобы сохранить сборку с Android SDK 35. [Исходники JNI и сборочные файлы](https://github.com/zhanghai/libarchive-android/tree/v1.1.7) · [Артефакт Maven Central](https://central.sonatype.com/artifact/me.zhanghai.android.libarchive/library/1.1.7)

SHA-256 оригинального AAR `library-1.1.7.aar` — `060587bbec1b6b79f8b1fd02eebfbe638174d7889a6c3cfd6ce3f34b5da4d46b`.

При сборке libarchive-android версия 1.1.7 закрепляет следующие исходные ревизии. Полный набор можно получить из репозитория libarchive-android командой `git clone --branch v1.1.7 --recurse-submodules https://github.com/zhanghai/libarchive-android.git`.

- [libarchive 3.8.8](https://github.com/libarchive/libarchive/tree/7219b0134d771dc4b51bf86b4d01761b87398b1b)
- [bzip2](https://gitlab.com/bzip2/bzip2/-/tree/6a8690fc8d26c815e798c588f796eabe9d684cf0)
- [XZ/liblzma](https://github.com/tukaani-project/xz/tree/d3e650e63c110e830fd5391e7f8b45df0b91d3da)
- [LZ4](https://github.com/lz4/lz4/tree/ebb370ca83af193212df4dcbadcc5d87bc0de2f0)
- [Zstandard](https://github.com/facebook/zstd/tree/f8745da6ff1ad1e7bab384bd1f9d742439278e99)
- [Mbed TLS](https://github.com/Mbed-TLS/mbedtls/tree/068ff080b369adfac81509f9b57b2afabaf82dc5), используется вариант Apache-2.0 из двойной лицензии.
- [zlib из Android NDK](https://android.googlesource.com/platform/external/zlib/), версия NDK задана в сборочных файлах libarchive-android.

Поддержка 7z использует оригинальные JAR из Maven Central. Уведомления Apache Commons перенесены в assets APK. Исходники точных версий доступны по ссылкам.

- [Apache Commons Compress 1.28.0](https://repo.maven.apache.org/maven2/org/apache/commons/commons-compress/1.28.0/commons-compress-1.28.0-sources.jar), Apache-2.0.
- [Apache Commons IO 2.21.0](https://repo.maven.apache.org/maven2/commons-io/commons-io/2.21.0/commons-io-2.21.0-sources.jar), Apache-2.0.
- [Apache Commons Codec 1.20.0](https://repo.maven.apache.org/maven2/commons-codec/commons-codec/1.20.0/commons-codec-1.20.0-sources.jar), Apache-2.0.
- [Apache Commons Lang 3.18.0](https://repo.maven.apache.org/maven2/org/apache/commons/commons-lang3/3.18.0/commons-lang3-3.18.0-sources.jar), Apache-2.0.
- [XZ for Java 1.12](https://github.com/tukaani-project/xz-java/tree/v1.12), BSD Zero Clause.

SMB и SFTP используют оригинальные JAR из Maven Central. Уведомления о лицензиях включены в APK.

- [JSch 2.28.9](https://repo.maven.apache.org/maven2/com/github/mwiede/jsch/2.28.9/jsch-2.28.9-sources.jar), BSD-3-Clause. Используется для SFTP и интерактивного SSH.
- [Termux v0.118.3](https://github.com/termux/termux-app/tree/v0.118.3), эмулятор терминала и отрисовка экрана. Использованы только Java-файлы из `terminal-emulator` и `TerminalRenderer.java` из `terminal-view`. Уведомления Android Terminal Emulator и Termux, включая Apache-2.0 и MIT, входят в `app/src/main/assets/licenses/terminal.txt`.
- [SMBJ 0.15.0](https://repo.maven.apache.org/maven2/com/hierynomus/smbj/0.15.0/smbj-0.15.0-sources.jar), Apache-2.0.
- [ASN-One 0.6.0](https://repo.maven.apache.org/maven2/com/hierynomus/asn-one/0.6.0/asn-one-0.6.0-sources.jar), Apache-2.0.
- [MBassador 1.3.2](https://repo.maven.apache.org/maven2/net/engio/mbassador/1.3.2/mbassador-1.3.2-sources.jar), MIT.
- SLF4J 2.0.18, MIT. [API](https://repo.maven.apache.org/maven2/org/slf4j/slf4j-api/2.0.18/slf4j-api-2.0.18-sources.jar) · [NOP](https://repo.maven.apache.org/maven2/org/slf4j/slf4j-nop/2.0.18/slf4j-nop-2.0.18-sources.jar)

OCR использует оригинальный Android AAR и языковые модели. Уведомления о лицензиях находятся в `app/src/main/assets/licenses/ocr.txt`.

- [Tesseract4Android 4.9.0](https://github.com/adaptech-cz/Tesseract4Android/tree/4.9.0), [Tesseract 5.5.1](https://github.com/tesseract-ocr/tesseract/tree/5.5.1), [tessdata_best 4.1.0](https://github.com/tesseract-ocr/tessdata_best/tree/4.1.0), [модель OSD](https://github.com/tesseract-ocr/tessdata_fast/blob/4.1.0/osd.traineddata).
- [Leptonica 1.85.0](https://github.com/DanBloomberg/leptonica/tree/1.85.0), [libpng 1.6.48](https://github.com/pnggroup/libpng/tree/v1.6.48), [libjpeg 9f](https://www.ijg.org/files/jpegsrc.v9f.tar.gz).

Редактор PDF использует **PDFBox-Android 2.0.27.0** (PDFBox и FontBox 2.0.27, Apache-2.0). Оригинальный AAR входит без изменений. SHA-256 AAR `30277f879cfd571db2a137582c95516a0d4ea6778e945519bc58ca93d57d88c7`. Лицензия и уведомления PDFBox включены в APK. Встроенный в AAR шрифт Liberation Sans 2.1.5 охвачен отдельным уведомлением SIL OFL 1.1. [Релиз и исходники PDFBox-Android](https://github.com/TomRoush/PdfBox-Android/tree/v2.0.27.0) · [Исходники Liberation Fonts 2.1.5](https://github.com/liberationfonts/liberation-fonts/tree/2.1.5)

Конвертер использует **FFmpegKit Full GPL 2.3.0 с FFmpeg 8.1.3**. `classes.jar` и нативные библиотеки четырёх архитектур извлечены без изменений из оригинального AAR. SHA-256 AAR `42fd50cd5eb4d96402026979c6fe058622bad01977bfeeaedd7d3df32b0fc6b5`. Upstream NOTICE, тексты лицензий, список точных версий и изменения сборки входят в APK в `assets/licenses/ffmpeg-native/`. [Артефакт Maven](https://central.sonatype.com/artifact/com.antonkarpenko/ffmpeg-kit-full-gpl/2.3.0) · [Сборочные файлы AAR](https://github.com/sk3llo/ffmpeg_kit_flutter_android/tree/2c0a6f533bf2b10d664e5ed2288dc913d20546fa) · [FFmpegKit, нативная сборка, патчи и скрипты](https://github.com/sk3llo/ffmpeg-kit/tree/54e7d5839259507f5dff334e949392f40d2af1c1) · [FFmpeg n8.1.3](https://github.com/arthenica/FFmpeg/tree/n8.1.3) · [Точные версии и исходники включённых компонентов](app/src/main/assets/licenses/ffmpeg-native/NOTICE.txt)

Для APK 0.44.14 соответствующие исходники FileTerritory находятся в теге `v0.44.14`, а сторонние исходники доступны в `FileTerritory-0.44.14-third-party-sources.zip` рядом с APK. Архив включает исходники FFmpegKit и FFmpeg, сценарии сборки, изменения и точные ревизии зависимостей из upstream NOTICE. `Prepare-FFmpeg.ps1` проверяет SHA-256 исходного AAR и извлекает двоичные файлы для сборки. Условия использования некоторых кодеков зависят также от страны и способа использования. [Выпуск 0.44.14](../../releases/tag/v0.44.14) · [Условия GPL v3](https://opensource.org/license/GPL-3.0) · [Пояснения FFmpeg о лицензиях и патентах](https://ffmpeg.org/legal.html)

Для встроенного просмотра DOC, XLS и PPT включены оригинальные JAR из Maven Central. Их лицензии и уведомления есть в `app/src/main/assets/licenses/office.txt`.

- [Apache POI 5.5.1](https://repo.maven.apache.org/maven2/org/apache/poi/poi/5.5.1/poi-5.5.1-sources.jar) · [POI Scratchpad 5.5.1](https://repo.maven.apache.org/maven2/org/apache/poi/poi-scratchpad/5.5.1/poi-scratchpad-5.5.1-sources.jar)
- [Commons Collections 4.5.0](https://repo.maven.apache.org/maven2/org/apache/commons/commons-collections4/4.5.0/commons-collections4-4.5.0-sources.jar) · [Commons Math 3.6.1](https://repo.maven.apache.org/maven2/org/apache/commons/commons-math3/3.6.1/commons-math3-3.6.1-sources.jar)
- [SparseBitSet 1.3](https://repo.maven.apache.org/maven2/com/zaxxer/SparseBitSet/1.3/SparseBitSet-1.3-sources.jar) · [Log4j API 2.25.2](https://repo.maven.apache.org/maven2/org/apache/logging/log4j/log4j-api/2.25.2/log4j-api-2.25.2-sources.jar)
