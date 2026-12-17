# Changelog / 变更记录

## Unreleased / 未发布

## 1.1.0

- Remove the chapter comments feature, custom comment rules, and the `jsoup` dependency; upgrade the Room schema to v6 with `MIGRATION_5_6` while preserving v1→v6 migrations and existing user data. / 移除章节评论功能、自定义评论规则及 `jsoup` 依赖；Room 数据库升至 v6（`MIGRATION_5_6` 删除评论表），完整保留 v1→v6 迁移链与已有用户数据。
- Add horizontal swipe navigation between the cover and transcript pages with `HorizontalPager`, auto-return to the active transcript line after 5 seconds of idle time during playback (free browsing while paused), and permission-free temporary keep-screen-on presets, chapter-end mode, and always-on controls in the player. / 播放页支持封面与文稿同步页左右滑动切换；播放中手动滑动文稿并在无操作 5 秒后自动平滑回到当前高亮句（暂停时可自由浏览）；新增零权限临时亮屏定时、播完本章前亮屏与播放页常亮控制。
- Add domestic-first `HF-Mirror` → `GitHub Releases` fallback for downloading the SenseVoice model, direct `.tar.bz2` archive import, custom download URLs, and an optional `bundled` product flavor that packages uncompressed ONNX assets for zero-network offline recognition. / 新增国内优先 `HF-Mirror` → `GitHub Releases` 自动回退下载 SenseVoice 离线模型、本地 `.tar.bz2` 压缩包免解压直接导入、自定义直链下载，以及内置未压缩模型资产、开箱即用的 `bundled` 构建风味。
- Prepare the repository for public development under Apache-2.0, with bilingual documentation, contribution and security guides, Android CI, a tag-triggered release draft, and on-demand `sherpa-onnx` 2.0.3 AAR SHA-256 verification. / 以 Apache-2.0 整理开源仓库，包含双语文档、贡献与安全指南、Android CI、标签触发的发布草稿，以及按需下载并校验 SHA-256 的 `sherpa-onnx` 2.0.3 AAR。

## 1.0.0

- Import individual audio files, groups of files, and folders. Detect Nero and QuickTime chapters in single-file M4B, M4A, and MP4 books. / 支持单文件、多文件和文件夹导入，并识别 M4B、M4A 和 MP4 单文件中的 Nero 与 QuickTime 内嵌章节。
- Play audiobooks in the background with Android media controls, saved progress, speed adjustment, sleep timers, and per-book intro/outro skips. / 支持后台播放、系统媒控、断点续听、倍速、睡眠定时和按书跳过片头片尾。
- Generate synchronized transcripts with on-device sherpa-onnx or a Whisper-compatible API. Import TXT and EPUB novels, match chapters by metadata or speech, and align text manually, automatically, or in batches. / 支持端侧与云端转写、TXT 与 EPUB 导入、按元数据或语音匹配章节，以及手动、自动和批量文稿对齐。
- Fetch chapter comments from Douban Books, Bangumi, and custom JSON or HTML rules, with chapter relevance filtering and offline caching. / 支持豆瓣读书、Bangumi 和自定义 JSON 或 HTML 评论源、章节相关性过滤及离线缓存。
- Use Room schema v5 with explicit migrations from v1 through v5. / 使用 Room v5，提供从 v1 到 v5 的显式迁移链。
