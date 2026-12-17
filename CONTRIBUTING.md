# Contributing / 贡献指南

## 开发与提交

1. 使用 JDK 17、Android SDK Platform 35 和 Build Tools 35.0.0。首次构建与 AAR 镜像配置见 [中文 README](README.md#构建与验证)。
2. 在自己的分支修改，提交 PR 时描述复现方式、改动依据和验证结果。界面修改可附脱敏截图。请使用有权提供的测试素材，并从日志中删除 API Key、私有服务地址和个人信息。
3. 运行 `./gradlew testStandardDebugUnitTest assembleStandardDebug lintStandardDebug`。涉及 Room 时请保留历史 schema、提交新 schema 和迁移路径，并运行 `./gradlew testStandardDebugUnitTest --tests '*LibraryMigrationTest'`。涉及音频、系统媒控或 ASR 时，按 README 的真机用例验证。
4. 用户可见的变化请同步更新中英文 README 和 `CHANGELOG.md`。提交代码前确认 AAR、APK、签名文件、IDE 配置和 Gradle 缓存处于忽略状态。

## Development and pull requests

1. Use JDK 17, Android SDK Platform 35, and Build Tools 35.0.0. See the [English build instructions](README_EN.md#build-and-verify) for first-build and AAR mirror setup.
2. Work on a branch and describe the problem, changes, and verification in your PR. Redacted screenshots are helpful for UI changes. Use test media you have permission to share, and remove API keys, private endpoints, and personal data from logs.
3. Run `./gradlew testStandardDebugUnitTest assembleStandardDebug lintStandardDebug`. For Room changes, retain historical schemas, include the new schema and migration path, and run `./gradlew testStandardDebugUnitTest --tests '*LibraryMigrationTest'`. For audio, media controls, or ASR changes, use the device checks in the README.
4. Update both READMEs and `CHANGELOG.md` for user-facing changes. Keep local AARs, APKs, signing files, IDE settings, and build caches out of the commit.

## Release / 发布

- Merge the release commit with the intended `versionName`, an increasing `versionCode`, and the changelog. A tag such as `v1.0.0` must match `versionName`. / 发布前确认 `versionName`、递增的 `versionCode` 和变更记录。标签须与 `versionName` 一致。
- The tag workflow tests and builds an unsigned R8 APK, packages the licenses, and stages a GitHub Release draft with a SHA-256 file. Sign locally with the established release key and verify `apksigner verify` and an in-place upgrade before distributing an installable APK. Keep the licenses with the APK and regenerate checksums for any signed artifacts added to the draft. / 标签工作流会测试并构建未签名的 R8 APK，附带许可证和 SHA-256 校验文件生成发布草稿。分发可安装版本前，请使用既有发布密钥在本地签名，运行 `apksigner verify` 并验证覆盖安装。签名产物须随附许可证和重新生成的校验值。
- Enable private vulnerability reporting in the repository’s **Settings → Advanced Security**. / 在仓库的 **Settings → Advanced Security** 启用私密漏洞报告。 [GitHub Docs](https://docs.github.com/en/code-security/how-tos/report-and-fix-vulnerabilities/configure-vulnerability-reporting/configure-for-a-repository)
