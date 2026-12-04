# ListenSync

简体中文 · [English](README_EN.md)

ListenSync 是一款面向 Android 8.0（API 26）及以上版本的本地有声书播放器，支持后台媒控、离线或云端语音转写、小说原文同步和章节评论。导入音频后即可收听。文稿、小说及评论功能可按需使用。

## 导入与收听

- 导入单个音频、一组音频或整个文件夹，支持 MP3、M4A、M4B、MP4、FLAC、OGG、WAV。文件夹内的音频按路径和文件名自然排序，Android 文件访问授权可跨重启保留。书架显示读取到的封面和收听进度，可从书架移除书籍。
- 一本书只有一个 M4B、M4A 或 MP4 时，导入会优先识别 Nero `chpl`，其次识别通过 `tref/chap` 引用的 QuickTime 文本轨。章节共享原文件，标题、播放时间、转写时间和小说匹配均按章处理。读取不到有效章节时按单章导入。已有书籍的章节和断点随数据库升级保留，新导入的单文件会执行内嵌章节识别。
- 播放页支持拖动章节进度、前进和后退 15 秒、切章和 0.5×–3.0× 倍速。播放中定期保存断点，暂停、跳转或切章时立即提交保存。通知栏、锁屏及支持 Android 媒体会话的蓝牙设备可以控制播放。
- 点播放页顶部的定时按钮，可选 15、30、45、60 分钟、自定义 1–180 分钟或「播完本章后暂停」。到期前最后 3 秒渐弱，暂停后恢复音量。播完本章时停在下一章起点，有效的片尾跳过视为本章结束。手动换章会取消「播完本章」定时，分钟定时继续计时。定时随当前播放服务运行。
- 在播放页「更多」菜单中可按书设置片头和片尾跳过秒数，支持 0、10、15、30 秒及手动输入 0–180 秒。播放新章时应用片头跳过，播到片尾范围时自动续章，最后一章跳过片尾后暂停并回到本章起点。短章带有阈值保护。

## 架构

| 模块 | 职责 |
| --- | --- |
| Compose / Navigation | 书架、播放、文稿、评论和系统权限自检 |
| Media3 ExoPlayer / MediaSession | 前台服务、系统媒控、章节区间、睡眠定时、跳过片头片尾和断点保存 |
| SAF / Room / DataStore | 音频、小说及模型导入，书架、断点、文稿、绑定、评论缓存及应用偏好 |
| MediaExtractor / MediaCodec | 区间定位、解码、裁剪 PCM 并重采样，供 sherpa-onnx 或 Whisper 兼容 API 转写 |
| 小说与评论 | 按章节与语音时间轴对齐 TXT 或 EPUB，使用 OkHttp、Jsoup 和可配置规则获取评论 |

Room 架构为 v5。1→2→3→4→5 四次迁移均显式注册，保留既有书籍、章节、断点、小说绑定、转写缓存和评论。v5 新字段默认关闭片头片尾跳过，旧章节仍从原文件起点播放至文件末尾。

## 构建与验证

使用 JDK 17、Android SDK Platform 35 和 Build Tools 35.0.0。用 Android Studio 打开项目，或设置 `JAVA_HOME` 和 `ANDROID_HOME` 后运行以下命令。Windows 可用 `gradlew.bat`。首次构建会下载 Gradle 和依赖，包括 [sherpa-onnx v2.0.3 官方 Android AAR](https://github.com/k2-fsa/sherpa-onnx/releases/tag/v2.0.3)。

```sh
./gradlew assembleDebug
./gradlew testDebugUnitTest lintDebug
```

调试 APK 位于 `app/build/outputs/apk/debug/app-debug.apk`，Lint 报告位于 `app/build/reports/lint-results-debug.html`。可单独运行 SQLite 链式迁移测试，验证历史数据、架构、默认值、索引、外键及级联行为。

```sh
./gradlew testDebugUnitTest --tests '*LibraryMigrationTest'
```

`./gradlew assembleRelease` 使用 R8 生成 `app/build/outputs/apk/release/app-release-unsigned.apk`。安装和分发前须签名，覆盖安装须沿用旧版本的签名。详见 [贡献与发布说明](CONTRIBUTING.md)。

### AAR 镜像与离线构建

Gradle 会校验 `app/libs/sherpa-onnx-2.0.3.aar`，有效时直接复用，缺失或损坏时自动下载。Android Studio 首次同步前也可以在 macOS 或 Linux 上预拉取。

```sh
./scripts/fetch-sherpa-onnx.sh
SHERPA_ONNX_AAR_URL=https://mirror.example/sherpa-onnx-2.0.3.aar ./scripts/fetch-sherpa-onnx.sh
./gradlew assembleDebug -PsherpaOnnxAarUrl=https://mirror.example/sherpa-onnx-2.0.3.aar
```

Gradle 的取值顺序是 `-PsherpaOnnxAarUrl`、`SHERPA_ONNX_AAR_URL`、官方地址。镜像须提供与 [官方 AAR](https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.3/sherpa-onnx-2.0.3.aar) 字节一致的文件。离线时可创建 `app/libs/` 并手动放入文件，校验值如下。Gradle 发行版、其他构建依赖和 Android SDK 已缓存或安装后，可运行 `./gradlew --offline assembleDebug`。

```text
4c766e2e74c9d33d595338c21fe3b305c73ba45d47e96a235675c33142a2ec50
```

## vivo OriginOS 7 真机验收

```sh
adb devices -l
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell dumpsys media_session
```

| 验收项目 | 操作与预期 |
| --- | --- |
| 权限自检 | 从书架右上角或播放页「更多」打开「后台与原子岛设置」。打开系统通知设置和应用详情，修改权限后返回时确认状态已刷新。 |
| 原子岛与原子随身听 | 在系统设置打开原子岛和原子随身听。进入随身听大卡的设置并查看「音源管理」，如 ListenSync 可选则允许该音源。在「后台耗电管理」允许 ListenSync 后台高耗电，打开锁屏通知。固件版本和机型决定菜单名称、是否收录音源及可用操作。 |
| 后台与蓝牙媒控 | 播放一本有封面的多章书，切到中间一章并设为 1.25×。返回桌面、锁屏并连接蓝牙，检查封面、书名、章名、进度及可用的暂停、15 秒进退和切章。通过 `dumpsys media_session` 确认活动会话、标题、位置及倍速随播放更新。测试耳机断开暂停。 |
| M4B、MP4 与文稿 | 分别导入 Nero 和 QuickTime 章节样本，确认章名及相对进度。打开第二章并进退 15 秒、保存断点、重启后续播，再生成本章文稿和精准对齐小说，核对起句和时间范围。导入无章节 MP4 和多文件 MP3 回归原有流程。 |
| 睡眠定时 | 设为自定义 1 分钟，锁屏等待，确认最后约 3 秒淡出、到期暂停且继续播放时音量恢复。重设为「播完本章后暂停」，分别测试自然结束和设置跳过片尾时暂停，确认下一章停在 0:00，并验证手动换章是否取消该模式。 |
| 按书跳过 | 对两本书设置不同的秒数，确认当场生效且重启保留。检查新章片头、短章节、片尾跨章和末章暂停归位。 |
| 升级回归 | 在旧版中保留书架、断点、ASR 文稿、小说绑定与评论缓存，使用同签名 APK 覆盖安装。验证原数据、端侧与云端转写、小说文稿高亮和点击播放、豆瓣／Bangumi／规则源与离线缓存。使用已签名的 Release APK 另验 sherpa-onnx 模型加载与离线转写。 |

系统入口可参考 [vivo 原子随身听使用说明](https://kefu.vivo.com.cn/robot/imgmsgData/9ce81582ecfd49ec88d88736f29fce71/index_1.html?t=1641643370734) 和 [vivo 后台耗电管理说明](https://kefu.vivo.com.cn/robot/imgmsgData/2616a9cd7cd64a5083a264d16e5767da/index_1.html)。

## 语音文稿

打开一本书，进入「文稿同步」并选择「生成本章文稿」。识别结果按章节保存在本地。当前句随播放高亮，手动滚动会暂停跟随，点「回到当前句」可继续跟随。点击任意一句会跳到该句并开始播放。可重新生成或清空本章文稿。

### 准备离线模型

在播放页的「更多」菜单打开「ASR 设置」，选择「端侧离线」并保存。可用以下任一方式准备模型。

- 点「下载 SenseVoice」获取官方中文多语种量化模型。压缩包约 155 MiB，安装期间同时需要存放压缩包与解压后的模型。应用会校验 SHA-256、解压内容和模型目录。
- 如果已下载模型，先在手机上解压，再点「导入模型文件夹」，选择直接包含 `tokens.txt` 和 `model.int8.onnx` 或 `model.onnx` 的目录。支持 sherpa-onnx 导出的 SenseVoice 和 Paraformer 单 ONNX 模型。模型复制到应用私有的 `filesDir/asr_models/` 后启用。

APK 包含 `arm64-v8a`、`armeabi-v7a`、`x86` 和 `x86_64` 的原生运行库。推荐的 [SenseVoice 模型归档](https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17.tar.bz2) 在应用内单独下载。

### 配置云端 API

在「ASR 设置」中选择「云端 API」。填写接口前缀（默认 `https://api.openai.com/v1`）、API Key、模型（默认 `whisper-1`）与语言（默认 `zh`）。服务器支持自动语言检测时可填 `auto`。免认证的自建服务可留空 API Key。HTTP 自建接口会明文传输音频和密钥。

生成时，应用按顺序向 `<Base URL>/audio/transcriptions` 上传 16 kHz 单声道 PCM WAV 片段，请求 `verbose_json` 与段级时间戳。兼容接口只返回 `text` 时，每个片段显示为一条带片段时间范围的文稿。更换 OpenAI、Groq 或自建服务时，请填写该服务对应的模型 ID 和接口前缀。

## TXT 与 EPUB 小说同步

1. 打开有声书的播放页，进入「文稿同步」，点「导入小说（TXT／EPUB）」。TXT 支持 UTF-8、带 BOM 的 UTF-16 和 GB18030，并按常见章名分章。EPUB 按书内 spine 阅读顺序读取，优先使用 EPUB 3 导航或 NCX 的目录标题。
2. 查看「对应小说」下显示的当前匹配。自动绑定依次比较章节编号、标题相似度和由已有匹配推断出的章节序号偏移。点「切换章节」可按章号或标题搜索并重新绑定。选择已绑定其他音频的小说章节会将它移到当前音频章。
3. 点「快速估算同步」可直接按有效字数分配章节时长。点「语音精准对齐」会尝试复用本章已有的原始 ASR 锚点，缺少缓存时使用当前识别引擎生成锚点。选择云端引擎时，首次获取锚点会将音频分片发送到配置的 API。匹配度过低时会提供估算时间轴并提示检查章节绑定。
4. 生成后可跟随高亮阅读、手动滚动应用「回到当前句」，或点任一句跳转播放。重新导入、移除小说或调整绑定会清理受影响的小说文稿，保留独立的语音锚点以便重新对齐。

TXT 原文件上限 16 MiB。EPUB 仅解析可访问的 XHTML 正文，限制单个 XML 为 5 MiB、总解压量为 128 MiB。加密或 DRM 保护的 EPUB 需要使用可直接读取的版本。

### 语音匹配小说章节

章节编号或标题对不上时，可在「对应小说」打开语音匹配。可用语音锚点推算全书偏移、只匹配当前章，或从当前章起逐章匹配 10 章及逐章匹配全书。逐章模式适合合章或顺序不规则的音频。也可以开启「播放时自动语音匹配小说章节」，在未绑定或匹配度低时按语音定位，并选择是否在命中后顺延绑定后续章节。

### 批量与自动文稿

- 「文稿同步 → 批量 / 自动」可批量执行语音转写、小说精准对齐或快速估算。范围可选从当前集到末尾、从当前集起最多 10 集或全书，也可跳过已有同类文稿。处理过程中可查看进度、成功、跳过和失败数，并可取消。
- 播放时自动处理默认关闭。可选择智能模式（有小说绑定时精准对齐，无绑定时转写）、始终转写、自动精准对齐或自动估算。开启后可提前处理下一集。使用云端引擎的转写、语音匹配和精准对齐会将所需语音片段发送至所配置的服务。

## 章节评论

在播放页打开「章节评论」即可查看缓存。自动抓取默认开启，初次打开或切章时，应用只请求缺失或超过 24 小时的来源。两个内置源返回的是条目级短评，同一本书切章时会复用未过期的条目缓存，再在本地重新判断本章相关性。手动「刷新」会重新请求当前启用的来源。点工具栏中的检索标题，可修改全书搜索书名和本章搜索词并立即刷新。

列表按本章相关性优先展示。可同时选择来源和「本章相关」，点长评展开，离线也能查看当前检索条件下已缓存的评论。底部可查看缓存时间及清空本章缓存。「管理评论源」可关闭自动抓取、启停内置源或增删改自定义规则。

- **豆瓣读书**使用公开检索和短评页面。书名匹配成功后读取短评首页，无法从短评正文判断章节的内容作为通用书评展示。
- **Bangumi** 使用公开 `POST /v0/search/subjects`，限定书籍类型 `1`，发送 `User-Agent: ListenSync/<version>`，再读取匹配条目的公开吐槽页。
- 站点要求登录、人机验证或触发限流时，该源本轮停止并给出提示，其他来源的缓存仍可查看。

### 自定义评论源示例

在「管理评论源」选择「新建规则源」，可填入示例并替换地址与字段。四个 URL 占位符为 `{bookTitle}`、`{chapterTitle}`、`{chapterNumber}`、`{chapterIndex}`。目录序号从 1 开始，未识别到章号时 `chapterNumber` 为空。占位内容会自动编码，可选 `chapterMatchKeyword` 可指定本章相关的判断词。

#### JSON 规则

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

#### HTML 规则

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

`headers` 可选，例如 `{"Authorization":"Bearer <token>"}`。HTTP 会明文传输请求内容。应用使用直接可访问的 HTTP(S) 地址，收到重定向会提示更新地址。

## 隐私与网络

音频通过 Android 文件选择器访问。书架、断点、文稿、小说绑定、评论缓存和设置保存在设备上。离线转写使用本地模型。应用在下载推荐模型、调用已配置的云端 ASR 或抓取已启用的评论源时联网。评论源接收用于检索的书名及规则配置所需的章节信息。通过 HTTP 配置的服务会明文接收请求，请优先选用 HTTPS。

## 参与项目

[变更记录](CHANGELOG.md) · [贡献指南](CONTRIBUTING.md) · [安全报告](SECURITY.md) · [第三方声明](THIRD_PARTY_NOTICES.md)

ListenSync 源码采用 [Apache License 2.0](LICENSE)。
