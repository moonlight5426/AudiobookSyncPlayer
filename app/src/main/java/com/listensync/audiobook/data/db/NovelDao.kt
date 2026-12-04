package com.listensync.audiobook.data.db

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Relation
import androidx.room.Transaction
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.listensync.audiobook.data.novel.NovelChapterCandidate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

enum class NovelFormat { TXT, EPUB }

@Entity(
    tableName = "novels",
    foreignKeys = [ForeignKey(
        entity = Book::class, parentColumns = ["id"], childColumns = ["bookId"], onDelete = ForeignKey.CASCADE,
    )],
)
data class Novel(
    @PrimaryKey val bookId: String,
    val title: String,
    val format: NovelFormat,
    val chapterCount: Int,
    val importedAtMs: Long,
)

@Entity(
    tableName = "novel_chapters",
    foreignKeys = [
        ForeignKey(entity = Novel::class, parentColumns = ["bookId"], childColumns = ["bookId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = Chapter::class, parentColumns = ["id"], childColumns = ["mappedAudioChapterId"], onDelete = ForeignKey.SET_NULL),
    ],
    indices = [
        Index(value = ["bookId", "ordinal"], unique = true),
        Index(value = ["bookId", "mappedAudioChapterId"], unique = true),
        Index("mappedAudioChapterId"),
    ],
)
data class NovelChapter(
    @PrimaryKey val id: String,
    val bookId: String,
    val ordinal: Int,
    val title: String,
    val content: String,
    val mappedAudioChapterId: String?,
)

data class NovelChapterSummary(
    val id: String,
    val ordinal: Int,
    val title: String,
    val mappedAudioChapterId: String? = null,
)

data class LinkedNovel(
    @Embedded val novel: Novel,
    @Relation(
        parentColumn = "bookId",
        entityColumn = "bookId",
        entity = NovelChapter::class,
        projection = ["id", "ordinal", "title", "mappedAudioChapterId"],
    )
    val chapters: List<NovelChapterSummary>,
)

@Entity(
    tableName = "chapter_asr_cache",
    foreignKeys = [ForeignKey(
        entity = Chapter::class, parentColumns = ["id"], childColumns = ["chapterId"], onDelete = ForeignKey.CASCADE,
    )],
)
data class ChapterAsrCache(
    @PrimaryKey val chapterId: String,
    val engineLabel: String,
    val cuesJson: String,
    val updatedAtMs: Long,
)

@Dao
abstract class NovelDao {
    @Transaction
    @Query("SELECT * FROM novels WHERE bookId = :bookId")
    protected abstract fun observeLink(bookId: String): Flow<LinkedNovel?>

    fun observe(bookId: String): Flow<LinkedNovel?> =
        observeLink(bookId).map { link -> link?.copy(chapters = link.chapters.sortedBy(NovelChapterSummary::ordinal)) }

    @Query("SELECT * FROM novel_chapters WHERE id = :id")
    abstract suspend fun chapter(id: String): NovelChapter?

    @Query("SELECT * FROM novel_chapters WHERE bookId = :bookId AND mappedAudioChapterId = :audioId LIMIT 1")
    abstract suspend fun boundChapter(bookId: String, audioId: String): NovelChapter?

    @Query("SELECT id, ordinal, title, mappedAudioChapterId FROM novel_chapters WHERE bookId = :bookId AND id = :novelId")
    protected abstract suspend fun binding(bookId: String, novelId: String): NovelChapterSummary?

    @Query("SELECT EXISTS(SELECT 1 FROM chapters WHERE bookId = :bookId AND id = :audioId)")
    protected abstract suspend fun containsAudio(bookId: String, audioId: String): Boolean

    @Query("SELECT id FROM chapters WHERE bookId = :bookId ORDER BY ordinal")
    protected abstract suspend fun audioChapterIds(bookId: String): List<String>

    @Query("SELECT id, ordinal, title, mappedAudioChapterId FROM novel_chapters WHERE bookId = :bookId ORDER BY ordinal")
    abstract suspend fun chapterSummaries(bookId: String): List<NovelChapterSummary>

    @Query("SELECT importedAtMs FROM novels WHERE bookId = :bookId")
    abstract suspend fun importedAt(bookId: String): Long?

    @Query("SELECT id FROM novel_chapters WHERE bookId = :bookId AND mappedAudioChapterId = :audioId")
    abstract suspend fun boundChapterId(bookId: String, audioId: String): String?

    @Query("""
        SELECT id, ordinal, title, substr(content, 1, :prefixLength) AS content
        FROM novel_chapters WHERE bookId = :bookId ORDER BY ordinal LIMIT :limit OFFSET :offset
    """)
    abstract suspend fun voiceMatchPage(bookId: String, limit: Int, offset: Int, prefixLength: Int): List<NovelChapterCandidate>

    @Insert
    protected abstract suspend fun insertNovel(novel: Novel)

    @Insert
    protected abstract suspend fun insertChapters(chapters: List<NovelChapter>)

    @Query("DELETE FROM novels WHERE bookId = :bookId")
    protected abstract suspend fun deleteNovel(bookId: String)

    @Query("UPDATE novel_chapters SET mappedAudioChapterId = NULL WHERE bookId = :bookId AND mappedAudioChapterId = :audioId")
    protected abstract suspend fun releaseBinding(bookId: String, audioId: String)

    @Query("UPDATE novel_chapters SET mappedAudioChapterId = NULL WHERE bookId = :bookId AND id = :novelId")
    protected abstract suspend fun clearNovelBinding(bookId: String, novelId: String)

    @Query("UPDATE novel_chapters SET mappedAudioChapterId = NULL WHERE bookId = :bookId")
    protected abstract suspend fun clearAllBindings(bookId: String)

    @Query("UPDATE novel_chapters SET mappedAudioChapterId = :audioId WHERE bookId = :bookId AND id = :novelId")
    protected abstract suspend fun applyBinding(bookId: String, novelId: String, audioId: String)

    @Query("""
        DELETE FROM transcript_segments WHERE chapterId IN (
            SELECT t.chapterId FROM chapter_transcripts t JOIN chapters c ON c.id = t.chapterId
            WHERE t.sourceType = 'NOVEL_ALIGNED' AND c.bookId = :bookId
        )
    """)
    protected abstract suspend fun deleteNovelSegmentsForBook(bookId: String)

    @Query("""
        DELETE FROM chapter_transcripts WHERE sourceType = 'NOVEL_ALIGNED'
            AND chapterId IN (SELECT id FROM chapters WHERE bookId = :bookId)
    """)
    protected abstract suspend fun deleteNovelTranscriptsForBook(bookId: String)

    @Query("""
        DELETE FROM transcript_segments WHERE chapterId = :audioId AND EXISTS (
            SELECT 1 FROM chapter_transcripts WHERE chapterId = :audioId AND sourceType = 'NOVEL_ALIGNED'
        )
    """)
    protected abstract suspend fun deleteNovelSegmentsForChapter(audioId: String)

    @Query("DELETE FROM chapter_transcripts WHERE chapterId = :audioId AND sourceType = 'NOVEL_ALIGNED'")
    protected abstract suspend fun deleteNovelTranscriptForChapter(audioId: String)

    @Transaction
    open suspend fun replace(novel: Novel, chapters: List<NovelChapter>) {
        remove(novel.bookId)
        insertNovel(novel)
        insertChapters(chapters)
    }

    @Transaction
    open suspend fun remove(bookId: String) {
        deleteNovelSegmentsForBook(bookId)
        deleteNovelTranscriptsForBook(bookId)
        deleteNovel(bookId)
    }

    @Transaction
    open suspend fun bind(
        bookId: String,
        audioId: String,
        novelId: String,
        cascadeFollowing: Boolean = false,
    ) {
        val target = requireNotNull(binding(bookId, novelId)) { "该小说章节已不存在" }
        require(containsAudio(bookId, audioId)) { "该音频章节已不存在" }
        if (!cascadeFollowing) {
            if (target.mappedAudioChapterId == audioId) return
            releaseBinding(bookId, audioId)
            applyBinding(bookId, novelId, audioId)
            for (changed in listOfNotNull(audioId, target.mappedAudioChapterId)) {
                deleteNovelSegmentsForChapter(changed)
                deleteNovelTranscriptForChapter(changed)
            }
            return
        }

        val audioIds = audioChapterIds(bookId)
        val summaries = chapterSummaries(bookId)
        val audioStart = audioIds.indexOf(audioId)
        val novelStart = summaries.indexOfFirst { it.id == novelId }
        require(audioStart >= 0 && novelStart >= 0) { "章节信息已变化，请重试" }

        val count = minOf(audioIds.size - audioStart, summaries.size - novelStart)
        val pairs = (0 until count).map { offset ->
            summaries[novelStart + offset].id to audioIds[audioStart + offset]
        }
        val targetAudioIds = pairs.map { it.second }.toSet()
        val targetMappings = pairs.toMap()
        val affectedAudio = mutableSetOf<String>()
        for (summary in summaries) {
            val oldAudio = summary.mappedAudioChapterId
            val newAudio = targetMappings[summary.id]
            if (oldAudio == newAudio) continue
            if (newAudio != null) affectedAudio += newAudio
            if (oldAudio != null && (oldAudio in targetAudioIds || newAudio != null)) affectedAudio += oldAudio
        }

        // Clear all conflicting bindings before writing new ones to preserve the unique index.
        for ((nId, aId) in pairs) {
            releaseBinding(bookId, aId)
            clearNovelBinding(bookId, nId)
        }
        for ((nId, aId) in pairs) {
            applyBinding(bookId, nId, aId)
        }
        for (changed in affectedAudio) {
            deleteNovelSegmentsForChapter(changed)
            deleteNovelTranscriptForChapter(changed)
        }
    }

    @Transaction
    open suspend fun rematch(bookId: String, mappings: Map<String, String>) {
        val existing = chapterSummaries(bookId)
        val changedAudio = existing.flatMap { summary ->
            val oldAudio = summary.mappedAudioChapterId
            val newAudio = mappings[summary.id]
            if (oldAudio != newAudio) listOfNotNull(oldAudio, newAudio) else emptyList()
        }.toSet()
        clearAllBindings(bookId)
        for ((novelId, audioId) in mappings) {
            applyBinding(bookId, novelId, audioId)
        }
        for (audioId in changedAudio) {
            deleteNovelSegmentsForChapter(audioId)
            deleteNovelTranscriptForChapter(audioId)
        }
    }

    @Transaction
    open suspend fun applyPartialMappings(bookId: String, mappings: Map<String, String>) {
        if (mappings.isEmpty()) return
        val existing = chapterSummaries(bookId)
        val targetNovelIds = mappings.keys
        val targetAudioIds = mappings.values.toSet()
        val affectedAudio = mutableSetOf<String>()
        for (summary in existing) {
            val oldAudio = summary.mappedAudioChapterId
            val newAudio = mappings[summary.id]
            if (oldAudio != null && (oldAudio in targetAudioIds || (summary.id in targetNovelIds && oldAudio != newAudio))) {
                affectedAudio += oldAudio
            }
        }
        affectedAudio += targetAudioIds
        for ((novelId, audioId) in mappings) {
            releaseBinding(bookId, audioId)
            clearNovelBinding(bookId, novelId)
        }
        for ((novelId, audioId) in mappings) {
            applyBinding(bookId, novelId, audioId)
        }
        for (audioId in affectedAudio) {
            deleteNovelSegmentsForChapter(audioId)
            deleteNovelTranscriptForChapter(audioId)
        }
    }
}

val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE chapter_transcripts ADD COLUMN alignmentMatchedRatio REAL")
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS novels (
                bookId TEXT NOT NULL PRIMARY KEY,
                title TEXT NOT NULL,
                format TEXT NOT NULL,
                chapterCount INTEGER NOT NULL,
                importedAtMs INTEGER NOT NULL,
                FOREIGN KEY(bookId) REFERENCES books(id) ON UPDATE NO ACTION ON DELETE CASCADE
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS novel_chapters (
                id TEXT NOT NULL PRIMARY KEY,
                bookId TEXT NOT NULL,
                ordinal INTEGER NOT NULL,
                title TEXT NOT NULL,
                content TEXT NOT NULL,
                mappedAudioChapterId TEXT,
                FOREIGN KEY(bookId) REFERENCES novels(bookId) ON UPDATE NO ACTION ON DELETE CASCADE,
                FOREIGN KEY(mappedAudioChapterId) REFERENCES chapters(id) ON UPDATE NO ACTION ON DELETE SET NULL
            )
        """.trimIndent())
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_novel_chapters_bookId_ordinal ON novel_chapters (bookId, ordinal)")
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_novel_chapters_bookId_mappedAudioChapterId ON novel_chapters (bookId, mappedAudioChapterId)")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_novel_chapters_mappedAudioChapterId ON novel_chapters (mappedAudioChapterId)")
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS chapter_asr_cache (
                chapterId TEXT NOT NULL PRIMARY KEY,
                engineLabel TEXT NOT NULL,
                cuesJson TEXT NOT NULL,
                updatedAtMs INTEGER NOT NULL,
                FOREIGN KEY(chapterId) REFERENCES chapters(id) ON UPDATE NO ACTION ON DELETE CASCADE
            )
        """.trimIndent())
    }
}
