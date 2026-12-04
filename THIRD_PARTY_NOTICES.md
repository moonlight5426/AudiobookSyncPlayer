# Third-party notices / 第三方声明

ListenSync is licensed under [Apache-2.0](LICENSE). Third-party components retain their own copyright and license terms. The Android dependency coordinates and versions are defined in the [Gradle version catalog](gradle/libs.versions.toml). The files in [licenses/](licenses/) accompany distributed APKs.

ListenSync 源码采用 [Apache-2.0](LICENSE)。第三方组件继续适用各自的版权及许可条款，依赖坐标和版本见 [Gradle 版本目录](gradle/libs.versions.toml)。分发 APK 时随附 [licenses/](licenses/) 下的许可证和声明。

## Android runtime dependencies / 应用运行时依赖

| Component / 组件 | License / 许可证 | Upstream and notices / 上游与声明 |
| --- | --- | --- |
| AndroidX Core, Activity, Lifecycle, Compose, Navigation, Media3, Room, DataStore and their AndroidX dependencies | Apache-2.0 | [AndroidX source](https://github.com/androidx/androidx) |
| Kotlin and kotlinx.coroutines / kotlinx.serialization | Apache-2.0 | [Kotlin](https://github.com/JetBrains/kotlin), [coroutines](https://github.com/Kotlin/kotlinx.coroutines), [serialization](https://github.com/Kotlin/kotlinx.serialization) |
| Coil | Apache-2.0 | [Source](https://github.com/coil-kt/coil/tree/2.7.0) |
| OkHttp and its Okio dependency | Apache-2.0 | [OkHttp license](licenses/okhttp-LICENSE.txt), [Okio](https://github.com/square/okio) |
| Apache Commons Compress and its Apache Commons dependencies | Apache-2.0 | [Source](https://commons.apache.org/proper/commons-compress/), [NOTICE](licenses/commons-compress-NOTICE.txt) |
| jsoup | MIT | [License and copyright](licenses/jsoup-LICENSE.txt) |
| sherpa-onnx 2.0.3 | Apache-2.0 | [Upstream release](https://github.com/k2-fsa/sherpa-onnx/releases/tag/v2.0.3), [license](licenses/sherpa-onnx-LICENSE.txt) |
| ONNX Runtime 1.28.2, bundled by sherpa-onnx | MIT and third-party terms | [Android binary source release](https://github.com/csukuangfj/onnxruntime-libs/releases/tag/v1.28.2), [source revision `33ca962`](https://github.com/intel/onnxruntime/tree/33ca9628233dc8f002435e868d4c2e9f82766ca1), [license](licenses/onnxruntime-LICENSE.txt), [upstream third-party notices](licenses/onnxruntime-ThirdPartyNotices.txt) |

## sherpa-onnx native components / sherpa-onnx 原生组件

The native AAR comes from upstream. Its [pinned CMake dependencies](https://github.com/k2-fsa/sherpa-onnx/tree/v2.0.3/cmake) include the components below. / 原生 AAR 来自上游，固定版本的 [CMake 依赖配置](https://github.com/k2-fsa/sherpa-onnx/tree/v2.0.3/cmake) 包括以下组件。

| Component / 组件 | License and source / 许可证及源码 |
| --- | --- |
| Kaldi family | Apache-2.0. [kaldi-native-fbank](https://github.com/csukuangfj/kaldi-native-fbank/tree/v1.23.1), [kaldi_native_io](https://github.com/csukuangfj/kaldi_native_io/tree/v1.23.2), [kaldifst](https://github.com/k2-fsa/kaldifst/tree/v1.9.0), [kaldi-decoder](https://github.com/k2-fsa/kaldi-decoder/tree/v0.4.0), [kaldi-hmm-gmm](https://github.com/csukuangfj/kaldi-hmm-gmm/tree/v1.2.1) |
| OpenFst | Apache-2.0. [Source](https://github.com/csukuangfj/openfst/tree/v1.8.5-2026-07-09), [license](licenses/openfst-LICENSE.txt) |
| simple-sentencepiece and Darts-clone | [Apache-2.0](licenses/simple-sentencepiece-LICENSE.txt) and [BSD-2-Clause](licenses/darts-clone-LICENSE.txt), respectively. [Source](https://github.com/pkufool/simple-sentencepiece/tree/v0.7) |
| KISS FFT | BSD-3-Clause. [Copyright](licenses/kissfft-COPYING.txt), [license](licenses/kissfft-BSD-3-Clause.txt) |
| utf8proc | MIT and Unicode data terms. [License and notices](licenses/utf8proc-LICENSE.md) |
| hclust-cpp | BSD-2-Clause. [License and copyright](licenses/hclust-cpp-LICENSE.txt) |
| JSON for Modern C++ | MIT. [License and copyright](licenses/nlohmann-json-LICENSE.txt) |
| LLVM libc++ | [Apache-2.0 with LLVM exceptions and legacy terms](licenses/libcxx-LICENSE.txt) |

## Build and test dependencies / 构建与测试依赖

The Gradle Wrapper and Android Gradle Plugin use Apache-2.0. The Android SDK, Build Tools and JDK are obtained separately under their respective terms. Test dependencies include JUnit 4 (EPL-1.0), SQLite JDBC and MockWebServer (Apache-2.0), and kXML2 (BSD-style license, with XmlPull API in the public domain).

Gradle Wrapper 和 Android Gradle Plugin 采用 Apache-2.0。Android SDK、Build Tools 和 JDK 由开发者单独获取，遵循各自条款。测试依赖包括 JUnit 4（EPL-1.0）、SQLite JDBC 和 MockWebServer（Apache-2.0），以及 kXML2（BSD 风格许可，内含公有领域的 XmlPull API）。

## Models and external services / 模型及外部服务

The recommended SenseVoice model is a separate download. Refer to the [model card](https://huggingface.co/FunAudioLLM/SenseVoiceSmall) and the [sherpa-onnx model distribution](https://github.com/k2-fsa/sherpa-onnx/releases/tag/asr-models) for model-specific terms. Imported models, media, and novels are subject to their own terms. Cloud transcription providers and comment sites such as Douban and Bangumi are external services and their terms apply when used.

推荐的 SenseVoice 模型单独下载，许可条款请参照[模型卡](https://huggingface.co/FunAudioLLM/SenseVoiceSmall)和 [sherpa-onnx 模型发布页](https://github.com/k2-fsa/sherpa-onnx/releases/tag/asr-models)。用户导入的模型、音频和小说遵循各自条款。使用云转写服务及豆瓣、Bangumi 等外部评论来源时，适用相应服务条款。
