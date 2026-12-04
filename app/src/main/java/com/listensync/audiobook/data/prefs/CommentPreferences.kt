package com.listensync.audiobook.data.prefs

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.listensync.audiobook.data.comments.BuiltInCommentSources
import java.io.IOException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private val Context.commentDataStore by preferencesDataStore(name = "comment_settings")

data class CommentSettings(
    val autoFetchEnabled: Boolean = true,
    val enabledBuiltInIds: Set<String> = BuiltInCommentSources.ids,
    val cacheTtlHours: Int = 24,
)

data class CommentSearchOverride(val bookTitle: String = "", val chapterTitle: String = "")

class CommentPreferences(context: Context) {
    private val store = context.commentDataStore
    private val auto = booleanPreferencesKey("auto_fetch_enabled")
    private val builtIns = stringSetPreferencesKey("enabled_builtin_ids")
    private val ttl = intPreferencesKey("cache_ttl_hours")
    private val values = store.data.catch { error ->
        if (error is IOException) emit(emptyPreferences()) else throw error
    }

    val settings = values.map { prefs ->
        CommentSettings(
            autoFetchEnabled = prefs[auto] ?: true,
            enabledBuiltInIds = prefs[builtIns] ?: BuiltInCommentSources.ids,
            cacheTtlHours = prefs[ttl]?.coerceIn(1, 168) ?: 24,
        )
    }.distinctUntilChanged()

    fun searchOverride(bookId: String, chapterId: String) = values.map { prefs ->
        CommentSearchOverride(prefs[bookKey(bookId)].orEmpty(), prefs[chapterKey(chapterId)].orEmpty())
    }.distinctUntilChanged()

    suspend fun setAutoFetch(enabled: Boolean) {
        store.edit { it[auto] = enabled }
    }

    suspend fun setBuiltInEnabled(id: String, enabled: Boolean) {
        require(id in BuiltInCommentSources.ids)
        store.edit {
            val current = it[builtIns] ?: BuiltInCommentSources.ids
            it[builtIns] = if (enabled) current + id else current - id
        }
    }

    suspend fun saveSearchOverride(bookId: String, chapterId: String, override: CommentSearchOverride) {
        store.edit {
            val bookTitle = override.bookTitle.trim().take(160)
            val chapterTitle = override.chapterTitle.trim().take(160)
            val book = bookKey(bookId)
            val chapter = chapterKey(chapterId)
            if (bookTitle.isEmpty()) it.remove(book) else it[book] = bookTitle
            if (chapterTitle.isEmpty()) it.remove(chapter) else it[chapter] = chapterTitle
        }
    }

    private fun bookKey(id: String) = stringPreferencesKey("book_search_$id")
    private fun chapterKey(id: String) = stringPreferencesKey("chapter_search_$id")
}
