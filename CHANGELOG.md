# Changelog / 变更记录

## Unreleased / 未发布

- Prepare the repository for public development under Apache-2.0, with bilingual documentation, contribution and security guides, Android CI, and a tag-triggered release draft. / 以 Apache-2.0 整理开源仓库，新增双语文档、贡献与安全指南、Android CI 和标签触发的发布草稿。
- Fetch the pinned sherpa-onnx 2.0.3 AAR on demand and verify its SHA-256. Build with the official asset, a byte-identical mirror, or a verified local copy. / 构建时按需下载并校验 sherpa-onnx 2.0.3 AAR，支持官方文件、镜像及离线手动放置。

## 1.0.0

- Import individual audio files, groups of files, and folders. Detect Nero and QuickTime chapters in single-file M4B, M4A, and MP4 books. / 支持单文件、多文件和文件夹导入，并识别 M4B、M4A 和 MP4 单文件中的 Nero 与 QuickTime 内嵌章节。
- Play audiobooks in the background with Android media controls, saved progress, speed adjustment, sleep timers, and per-book intro/outro skips. / 支持后台播放、系统媒控、断点续听、倍速、睡眠定时和按书跳过片头片尾。
- Generate synchronized transcripts with on-device sherpa-onnx or a Whisper-compatible API. Import TXT and EPUB novels, match chapters by metadata or speech, and align text manually, automatically, or in batches. / 支持端侧与云端转写、TXT 与 EPUB 导入、按元数据或语音匹配章节，以及手动、自动和批量文稿对齐。
- Fetch chapter comments from Douban Books, Bangumi, and custom JSON or HTML rules, with chapter relevance filtering and offline caching. / 支持豆瓣读书、Bangumi 和自定义 JSON 或 HTML 评论源、章节相关性过滤及离线缓存。
- Use Room schema v5 with explicit migrations from v1 through v5. / 使用 Room v5，提供从 v1 到 v5 的显式迁移链。
