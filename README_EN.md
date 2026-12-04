# ListenSync

[简体中文](README.md) · English

ListenSync is a local audiobook player for Android 8.0 (API 26) and newer. It supports background playback, on-device or cloud speech recognition, synchronized novel text, and chapter comments. Import your own audiobook files and start listening. Transcripts, novel text, and comments are available when you want them.

## Import and playback

- Import one audio file, several files, or a folder. Supported formats include MP3, M4A, M4B, MP4, FLAC, OGG, and WAV. Folder imports use natural sorting by path and filename. Android file access persists across device restarts. The library shows available cover art and listening progress and lets you remove books.
- For a book imported from a single M4B, M4A, or MP4 file, ListenSync reads Nero `chpl` chapters first, then QuickTime text tracks referenced via `tref/chap`. Chapters share the audio file and have their own titles, position, transcript timing, and novel mapping. A file without usable embedded chapters becomes one chapter. Existing books keep their chapters and positions when the database is upgraded.
- Scrub within the chapter, skip forward or backward 15 seconds, switch chapters, and adjust playback speed from 0.5× to 3.0×. ListenSync saves progress periodically during playback and when you pause, seek, or switch chapters. You can control playback from notifications, the lock screen, and Bluetooth devices that support Android media sessions.
- Open the sleep timer from the player toolbar. Choose 15, 30, 45, or 60 minutes, a custom 1–180 minute duration, or the end of the current chapter. ListenSync fades the audio over the final three seconds and restores the volume for the next play. In end-of-chapter mode, it pauses at the beginning of the next chapter, including when an outro skip ends the current one. Manually changing chapters cancels end-of-chapter mode. A countdown keeps running with the playback service.
- In the player’s **More** menu, set intro and outro skips per book. Choose 0, 10, 15, or 30 seconds, or enter a value from 0 to 180 seconds. An intro skip applies when a new chapter starts. An outro skip advances playback, or pauses and resets the last chapter to its start. Short chapters are protected from excessive skips.

## Architecture

| Component | Role |
| --- | --- |
| Jetpack Compose and Navigation | Library, player, transcripts, comments, and playback-permission checks |
| Media3 ExoPlayer and MediaSession | Foreground playback service, media controls, chapter ranges, sleep timer, intro/outro skips, and saved positions |
| Android Storage Access Framework, Room, and DataStore | File and model imports, library, positions, transcripts, chapter bindings, comment cache, and preferences |
| MediaExtractor and MediaCodec | Seek, decode, trim, and resample audio for sherpa-onnx or a Whisper-compatible API |
| Novel synchronization and comments | Align TXT or EPUB text to audio chapters and timelines. Fetch comments using OkHttp, Jsoup, and configurable rules. |

The Room schema is at version 5. The registered 1→2→3→4→5 migrations preserve books, chapters, saved positions, novel bindings, cached transcripts, and comments. Existing books start with intro and outro skipping disabled. Existing chapters continue to play from the beginning to the end of their source file.

## Build and verify

Use JDK 17, Android SDK Platform 35, and Build Tools 35.0.0. Open the project in Android Studio or set `JAVA_HOME` and `ANDROID_HOME` and run the commands below. On Windows, use `gradlew.bat`. The first build downloads Gradle and its dependencies, including the official [sherpa-onnx v2.0.3 Android AAR](https://github.com/k2-fsa/sherpa-onnx/releases/tag/v2.0.3).

```sh
./gradlew assembleDebug
./gradlew testDebugUnitTest lintDebug
```

The debug APK is at `app/build/outputs/apk/debug/app-debug.apk`. The Lint report is at `app/build/reports/lint-results-debug.html`. To check the complete SQLite upgrade path, including retained data, default values, indexes, foreign keys, and cascades, run the migration tests directly.

```sh
./gradlew testDebugUnitTest --tests '*LibraryMigrationTest'
```

`./gradlew assembleRelease` builds `app/build/outputs/apk/release/app-release-unsigned.apk` with R8. Sign it before installation or distribution. Use the same signing key as the installed version for an in-place upgrade. See the [contribution and release guide](CONTRIBUTING.md).

### AAR mirrors and offline builds

Gradle checks `app/libs/sherpa-onnx-2.0.3.aar`, reuses a valid file, and downloads a replacement if the file is missing or invalid. On macOS or Linux you can also prefetch the AAR before the first Android Studio sync.

```sh
./scripts/fetch-sherpa-onnx.sh
SHERPA_ONNX_AAR_URL=https://mirror.example/sherpa-onnx-2.0.3.aar ./scripts/fetch-sherpa-onnx.sh
./gradlew assembleDebug -PsherpaOnnxAarUrl=https://mirror.example/sherpa-onnx-2.0.3.aar
```

Gradle checks `-PsherpaOnnxAarUrl` first, then `SHERPA_ONNX_AAR_URL`, then the default GitHub URL. A mirror must serve the same bytes as the [official AAR](https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.3/sherpa-onnx-2.0.3.aar). For offline setup, create `app/libs/` and copy the AAR there. Verify it against the SHA-256 below. Once the Gradle distribution, other build dependencies, and Android SDK are available locally, run `./gradlew --offline assembleDebug`.

```text
4c766e2e74c9d33d595338c21fe3b305c73ba45d47e96a235675c33142a2ec50
```

## Device checks for vivo OriginOS 7

```sh
adb devices -l
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell dumpsys media_session
```

| Check | Steps and expected behavior |
| --- | --- |
| Playback permissions | Open **后台与原子岛设置** (background playback and Atomic Island settings) from the library toolbar or the player’s **More** menu. Change permissions in system notification settings or app info and verify the status updates when you return. |
| Atomic Island and Atomic Walkman | Enable both features in system settings. In the player card’s audio source settings, allow ListenSync if the system lists it. Allow background power use and lock-screen notifications. Menu labels, source availability, and media actions vary by device and firmware. |
| Background and Bluetooth controls | Play a book with cover art, move to a middle chapter, and set speed to 1.25×. Go home, lock the screen, and connect a headset. Check the cover, title, position, and available controls. Use `dumpsys media_session` to confirm the session shows the current title, position, and speed. Check that disconnecting a headset pauses playback. |
| Embedded chapters and transcripts | Import separate Nero and QuickTime chapter samples. Verify titles and chapter-relative position. Seek within chapter two, restart the app, resume, then generate a transcript and align novel text. Check the opening line and time range. Repeat with a chapterless MP4 and a book made up of several MP3 files. |
| Sleep timer | Set a one-minute timer, lock the screen, and verify the fade, pause, and volume restoration. Check end-of-chapter mode both with and without an outro skip. Verify that the next chapter is paused at 0:00 and that manual chapter changes cancel this mode. |
| Per-book skips | Configure two books differently and check that settings take effect and survive a restart. Test a new chapter’s intro, a short chapter, a transition after an outro, and the reset at the end of the book. |
| In-place upgrade | Keep books, positions, ASR transcripts, novel bindings, and cached comments in the prior version, then install an APK signed with the same key. Verify retained data, offline and cloud ASR, transcript highlighting and seek, and live and cached comments. Check model loading and offline recognition separately in a signed Release APK. |

See vivo’s [Atomic Walkman guide](https://kefu.vivo.com.cn/robot/imgmsgData/9ce81582ecfd49ec88d88736f29fce71/index_1.html?t=1641643370734) and [background power guide](https://kefu.vivo.com.cn/robot/imgmsgData/2616a9cd7cd64a5083a264d16e5767da/index_1.html) (Chinese).

## Speech transcripts

Open a book and choose **文稿同步** (transcript sync), then **生成本章文稿** (generate transcript). Results are saved on the device per chapter. The current line highlights as you listen. Scroll manually to pause following, then tap **回到当前句** (return to current line) to resume. Tap a line to seek and start playback. You can regenerate or clear the chapter’s transcript.

### On-device model

In the player’s **More** menu, open **ASR 设置** (ASR settings) and select **端侧离线** (on-device).

- Use **下载 SenseVoice** (download SenseVoice) for the recommended quantized multilingual model. The archive is about 155 MiB, and installation needs space for both the archive and its contents. The app checks the SHA-256, extracted contents, and model directory.
- To use your own model, extract it and choose **导入模型文件夹** (import model folder). Select the directory containing `tokens.txt` and `model.int8.onnx` or `model.onnx`. Single-ONNX sherpa-onnx exports of SenseVoice and Paraformer are supported. The app copies the model into its private `filesDir/asr_models/` directory before using it.

The APK includes native runtime libraries for `arm64-v8a`, `armeabi-v7a`, `x86`, and `x86_64`. The [recommended SenseVoice model archive](https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17.tar.bz2) is a separate in-app download.

### Cloud transcription API

In ASR settings, choose **云端 API** (cloud API). Set the base URL (default `https://api.openai.com/v1`), API key, model (default `whisper-1`), and language (default `zh`). Use `auto` if the server supports language detection. For a self-hosted endpoint without authentication, leave the API key empty. HTTP sends audio and credentials in cleartext.

ListenSync uploads 16 kHz mono PCM WAV chunks sequentially to `<Base URL>/audio/transcriptions` and requests `verbose_json` with segment timestamps. An endpoint that returns only `text` produces one line per chunk with the chunk’s time range. Use the base URL and model ID supported by your provider, such as OpenAI, Groq, or a self-hosted service.

## Sync a TXT or EPUB novel

1. In **文稿同步** (transcript sync), import a TXT or EPUB novel. TXT import supports UTF-8, UTF-16 with a BOM, and GB18030 and recognizes common chapter heading formats. EPUB import follows the spine and uses EPUB 3 navigation or NCX titles when available.
2. Check the novel chapter shown under **对应小说** (linked novel). Automatic binding uses chapter numbers, similar titles, and offsets inferred from existing matches. Use **切换章节** (switch chapter) to search by number or title and rebind. Selecting a novel chapter already bound elsewhere moves that binding to the current audio chapter.
3. Choose **快速估算同步** (quick timing estimate) to distribute the chapter duration by text length, or **语音精准对齐** (speech alignment) to use ASR timestamps. Speech alignment reuses existing raw ASR anchors where possible and calls the selected engine when they are missing. With a cloud engine, the necessary audio chunks go to the configured API. If matching confidence is low, the app offers estimated timings and prompts you to check the chapter binding.
4. Read along with highlighting, pause following by scrolling, or tap a line to seek and play. Replacing or removing a novel or changing its chapter bindings clears the affected synchronized text. Independent speech anchors stay available for realignment.

TXT files can be up to 16 MiB. EPUB import supports readable XHTML, with a 5 MiB limit per XML file and a 128 MiB total extraction limit. Use an unencrypted, DRM-free copy.

### Match novel chapters by speech

Open voice matching under **对应小说** (linked novel) when titles or chapter numbers do not line up. Use speech anchors to infer an offset for the entire book, match just the current chapter, match up to ten chapters starting at the current one, or match each chapter in the whole book. Chapter-by-chapter matching is useful for combined or out-of-order audio. Optional automatic matching during playback looks for a chapter when the binding is missing or weak and can apply a successful offset to subsequent chapters.

### Batch and automatic transcripts

- Under **文稿同步 → 批量 / 自动** (transcript sync → batch and automatic), run batch ASR, speech alignment, or quick timing estimates. Select the rest of the book, up to ten chapters starting at the current one, or the entire book. You can skip existing results of the same type, see completed, skipped, and failed counts, and cancel the run.
- Automatic processing during playback is off by default. Smart mode aligns a linked novel when available and runs ASR otherwise. You can also select ASR only, speech alignment, or timing estimates and optionally process the next chapter in advance. With the cloud engine selected, ASR, speech matching, and speech alignment send the required audio clips to the configured service.

## Chapter comments

Open **章节评论** (chapter comments) in the player to view the cache. Automatic fetching is enabled by default and requests sources whose results are missing or older than 24 hours when you first open the view or change chapters. Built-in sources return book-level short reviews or comments. ListenSync reuses fresh results for the same book and checks their relevance to the current chapter locally. A manual refresh requests all enabled sources again. Tap the search title to edit the book title and the chapter search term.

Chapter-related comments appear first. Filter by source and chapter relevance, expand long entries, or browse cached results for the current search offline. The footer shows the cache timestamp and offers an option to clear the chapter cache. In **管理评论源** (manage comment sources), configure automatic fetching, built-in sources, and custom rules.

- **Douban Books** uses public search and short-review pages. It reads the first page for the matched book. Reviews without a chapter reference appear as general book reviews.
- **Bangumi** uses public `POST /v0/search/subjects` with book type `1` and `User-Agent: ListenSync/<version>`. It then reads the matched title’s public comments page.
- If a site requests a login or human verification, or imposes a rate limit, the app stops that request and shows the source status. Other sources’ cached results remain available.

### Custom comment source examples

In **管理评论源** (manage comment sources), add a rule and substitute your own URLs and fields. URL placeholders are `{bookTitle}`, `{chapterTitle}`, `{chapterNumber}`, and `{chapterIndex}`. The chapter index starts at 1. An unrecognized chapter number expands to an empty string. The app encodes inserted values. The optional `chapterMatchKeyword` controls chapter relevance matching.

#### JSON rule

```json
{
  "requestUrlTemplate": "https://example.com/api/comments?book={bookTitle}&chapter={chapterNumber}",
  "mode": "JSON",
  "itemsPath": "data.comments",
  "authorField": "user.name",
  "contentField": "content",
  "timeField": "createdAt",
  "likesField": "likes"
}
```

#### HTML rule

```json
{
  "requestUrlTemplate": "https://example.com/reviews?book={bookTitle}&chapter={chapterTitle}",
  "mode": "HTML",
  "itemSelector": ".comment",
  "authorSelector": ".author",
  "contentSelector": ".body",
  "timeSelector": "time",
  "likesSelector": ".likes"
}
```

Optional `headers` can contain values such as `{"Authorization":"Bearer <token>"}`. HTTP sends request contents in cleartext. Use a directly reachable HTTP(S) URL. If the server returns a redirect, the app prompts you to update the URL.

## Privacy and networking

ListenSync opens audio through Android’s file picker. The library, listening positions, transcripts, novel bindings, cached comments, and settings are stored on the device. On-device ASR uses a local model. The app connects to the network to download the recommended model, use your configured cloud ASR, or fetch enabled comment sources. Comment sources receive search titles and the chapter information that their rules use. Prefer HTTPS for custom endpoints.

## Project links

[Changelog](CHANGELOG.md) · [Contributing](CONTRIBUTING.md) · [Security reporting](SECURITY.md) · [Third-party notices](THIRD_PARTY_NOTICES.md)

The ListenSync source code is licensed under the [Apache License 2.0](LICENSE).
