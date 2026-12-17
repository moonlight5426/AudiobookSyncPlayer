package com.listensync.audiobook.data.prefs

import android.content.Context
import com.listensync.audiobook.data.asr.ModelMirror
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private val Context.asrDataStore by preferencesDataStore(name = "asr_settings")

enum class AsrEngineChoice(val label: String) {
    OFFLINE("端侧离线"),
    CLOUD("云端 API"),
}

enum class AutoTranscriptMode(val label: String, val description: String) {
    OFF("关闭", "仅手动生成或对齐文稿"),
    AUTO_SMART("智能自动处理", "已绑定小说时自动语音精准对齐，未绑定时自动语音识别"),
    NOVEL_PRECISE("自动语音精准对齐", "播放已绑定小说的章节时自动进行语音精准对齐"),
    NOVEL_ESTIMATE("自动快速估算同步", "播放已绑定小说的章节时自动生成时长估算文稿"),
    ASR_ONLY("自动语音识别文稿", "播放时自动通过识别引擎生成章节文稿"),
}

data class AsrSettings(
    val engine: AsrEngineChoice = AsrEngineChoice.OFFLINE,
    val baseUrl: String = "https://api.openai.com/v1",
    val apiKey: String = "",
    val model: String = "whisper-1",
    val language: String = "zh",
    val autoMode: AutoTranscriptMode = AutoTranscriptMode.OFF,
    val autoPreloadNext: Boolean = false,
    val autoVoiceMatchChapter: Boolean = false,
    val autoVoiceMatchCascade: Boolean = true,
    val mirror: ModelMirror = ModelMirror.AUTO,
) {
    fun endpoint(): HttpUrl {
        val url = requireNotNull(baseUrl.trim().trimEnd('/').toHttpUrlOrNull()) { "请输入有效的 API Base URL" }
        require(url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null) {
            "API Base URL 仅填写服务器地址及 API 路径"
        }
        return url.newBuilder().addPathSegments("audio/transcriptions").build()
    }
}

class AsrPreferences(context: Context) {
    private val store = context.asrDataStore
    private val engine = stringPreferencesKey("engine")
    private val baseUrl = stringPreferencesKey("cloud_base_url")
    private val apiKey = stringPreferencesKey("cloud_api_key")
    private val model = stringPreferencesKey("cloud_model")
    private val language = stringPreferencesKey("cloud_language")
    private val autoMode = stringPreferencesKey("auto_transcript_mode")
    private val autoPreloadNext = booleanPreferencesKey("auto_preload_next")
    private val autoVoiceMatchChapter = booleanPreferencesKey("auto_voice_match_chapter")
    private val autoVoiceMatchCascade = booleanPreferencesKey("auto_voice_match_cascade")
    private val mirror = stringPreferencesKey("offline_model_mirror")
    private val defaults = AsrSettings()

    val settings = store.data.catch {
        if (it is IOException) emit(emptyPreferences()) else throw it
    }.map { prefs ->
        AsrSettings(
            engine = AsrEngineChoice.entries.find { it.name == prefs[engine] } ?: defaults.engine,
            baseUrl = prefs[baseUrl] ?: defaults.baseUrl,
            apiKey = prefs[apiKey].orEmpty(),
            model = prefs[model] ?: defaults.model,
            language = prefs[language] ?: defaults.language,
            mirror = ModelMirror.entries.find { it.name == prefs[mirror] } ?: ModelMirror.AUTO,
            autoMode = AutoTranscriptMode.entries.find { it.name == prefs[autoMode] } ?: defaults.autoMode,
            autoPreloadNext = prefs[autoPreloadNext] ?: defaults.autoPreloadNext,
            autoVoiceMatchChapter = prefs[autoVoiceMatchChapter] ?: defaults.autoVoiceMatchChapter,
            autoVoiceMatchCascade = prefs[autoVoiceMatchCascade] ?: defaults.autoVoiceMatchCascade,
        )
    }

    suspend fun save(settings: AsrSettings) {
        if (settings.engine == AsrEngineChoice.CLOUD) {
            settings.endpoint()
            require(settings.model.isNotBlank()) { "请输入云端模型名称" }
            require(settings.apiKey.all { it.code in 33..126 }) { "API Key 包含无效字符" }
        }
        store.edit { prefs ->
            prefs[engine] = settings.engine.name
            prefs[baseUrl] = settings.baseUrl
            prefs[apiKey] = settings.apiKey
            prefs[model] = settings.model
            prefs[language] = settings.language
            prefs[mirror] = settings.mirror.name
            prefs[autoMode] = settings.autoMode.name
            prefs[autoPreloadNext] = settings.autoPreloadNext
            prefs[autoVoiceMatchChapter] = settings.autoVoiceMatchChapter
            prefs[autoVoiceMatchCascade] = settings.autoVoiceMatchCascade
        }
    }

    suspend fun setAutoOptions(
        mode: AutoTranscriptMode? = null,
        preloadNext: Boolean? = null,
        voiceMatchChapter: Boolean? = null,
        voiceMatchCascade: Boolean? = null,
    ) {
        store.edit { prefs ->
            mode?.let { prefs[autoMode] = it.name }
            preloadNext?.let { prefs[autoPreloadNext] = it }
            voiceMatchChapter?.let { prefs[autoVoiceMatchChapter] = it }
            voiceMatchCascade?.let { prefs[autoVoiceMatchCascade] = it }
        }
    }
}
