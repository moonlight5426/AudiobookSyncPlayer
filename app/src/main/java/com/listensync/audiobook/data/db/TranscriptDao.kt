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
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.listensync.audiobook.data.asr.AsrCueJson
import com.listensync.audiobook.data.asr.TranscriptCue
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

enum class TranscriptSource(val label: String) {
    ASR_OFFLINE("离线识别"),
    ASR_CLOUD("云端识别"),
    NOVEL_ALIGNED("小说对齐"),
}

@Entity(
    tableName = "chapter_transcripts",
    foreignKeys = [ForeignKey(
        entity = Chapter::class,
        parentColumns = ["id"],
        childColumns = ["chapterId"],
        onDelete = ForeignKey.CASCADE,
    )],
)
data class ChapterTranscript(
    @PrimaryKey val chapterId: String,
    val sourceType: TranscriptSource,
    val engineLabel: String,
    val updatedAtMs: Long,
    val alignmentMatchedRatio: Float? = null,
)

@Entity(
    tableName = "transcript_segments",
    foreignKeys = [ForeignKey(
        entity = Chapter::class,
        parentColumns = ["id"],
        childColumns = ["chapterId"],
        onDelete = ForeignKey.CASCADE,
    )],
    indices = [
        Index(value = ["chapterId", "ordinal"], unique = true),
        Index(value = ["chapterId", "startMs"]),
    ],
)
data class TranscriptSegment(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val chapterId: String,
    val ordinal: Int,
    val startMs: Long,
    val endMs: Long,
    val text: String,
)

data class TranscriptWithSegments(
    @Embedded val transcript: ChapterTranscript,
    @Relation(parentColumn = "chapterId", entityColumn = "chapterId")
    val segments: List<TranscriptSegment>,
)

data class ChapterTranscriptSummary(
    val chapterId: String,
    val sourceType: TranscriptSource,
    val engineLabel: String,
    val alignmentMatchedRatio: Float?,
)

@Dao
abstract class TranscriptDao {
    @Transaction
    @Query("SELECT * FROM chapter_transcripts WHERE chapterId = :chapterId")
    protected abstract fun observeTranscript(chapterId: String): Flow<TranscriptWithSegments?>

    fun observe(chapterId: String): Flow<TranscriptWithSegments?> =
        observeTranscript(chapterId).ordered()

    @Query("SELECT chapterId, sourceType, engineLabel, alignmentMatchedRatio FROM chapter_transcripts WHERE chapterId = :chapterId")
    abstract fun observeSummary(chapterId: String): Flow<ChapterTranscriptSummary?>

    @Query("SELECT chapterId, sourceType, engineLabel, alignmentMatchedRatio FROM chapter_transcripts WHERE chapterId = :chapterId")
    abstract suspend fun summary(chapterId: String): ChapterTranscriptSummary?

    @Query("""
        SELECT t.chapterId, t.sourceType, t.engineLabel, t.alignmentMatchedRatio
        FROM chapter_transcripts t JOIN chapters c ON c.id = t.chapterId
        WHERE c.bookId = :bookId
    """)
    abstract suspend fun bookSummaries(bookId: String): List<ChapterTranscriptSummary>

    @Upsert
    protected abstract suspend fun upsert(transcript: ChapterTranscript)

    @Insert
    protected abstract suspend fun insert(segments: List<TranscriptSegment>)

    @Query("DELETE FROM transcript_segments WHERE chapterId = :chapterId")
    protected abstract suspend fun deleteSegments(chapterId: String)

    @Query("DELETE FROM chapter_transcripts WHERE chapterId = :chapterId")
    protected abstract suspend fun deleteTranscript(chapterId: String)

    @Transaction
    open suspend fun replace(transcript: ChapterTranscript, segments: List<TranscriptSegment>) {
        require(segments.all { it.chapterId == transcript.chapterId })
        deleteSegments(transcript.chapterId)
        upsert(transcript)
        insert(segments)
    }

    @Query("SELECT * FROM chapter_asr_cache WHERE chapterId = :chapterId")
    protected abstract suspend fun readCache(chapterId: String): ChapterAsrCache?

    @Query("SELECT * FROM chapter_transcripts WHERE chapterId = :chapterId AND sourceType IN ('ASR_OFFLINE', 'ASR_CLOUD')")
    protected abstract suspend fun legacyAsr(chapterId: String): ChapterTranscript?

    @Query("SELECT * FROM transcript_segments WHERE chapterId = :chapterId ORDER BY ordinal")
    protected abstract suspend fun segments(chapterId: String): List<TranscriptSegment>

    @Query("SELECT id FROM novel_chapters WHERE bookId = :bookId AND mappedAudioChapterId = :chapterId")
    protected abstract suspend fun boundNovelId(bookId: String, chapterId: String): String?

    @Upsert
    abstract suspend fun saveAsrCache(cache: ChapterAsrCache)

    @Transaction
    open suspend fun rawAsr(chapterId: String): ChapterAsrCache? {
        readCache(chapterId)?.let { return it }
        val legacy = legacyAsr(chapterId) ?: return null
        val cues = segments(chapterId).map { TranscriptCue(it.startMs, it.endMs, it.text) }
        if (cues.isEmpty()) return null
        return ChapterAsrCache(chapterId, legacy.engineLabel, AsrCueJson.encode(cues), legacy.updatedAtMs)
            .also { saveAsrCache(it) }
    }

    @Transaction
    open suspend fun replaceAsr(transcript: ChapterTranscript, segments: List<TranscriptSegment>, cache: ChapterAsrCache) {
        require(transcript.chapterId == cache.chapterId)
        replace(transcript, segments)
        saveAsrCache(cache)
    }

    @Transaction
    open suspend fun replaceNovel(
        bookId: String,
        novelId: String,
        transcript: ChapterTranscript,
        segments: List<TranscriptSegment>,
    ): Boolean {
        if (boundNovelId(bookId, transcript.chapterId) != novelId) return false
        replace(transcript, segments)
        return true
    }

    @Transaction
    open suspend fun clear(chapterId: String) {
        deleteSegments(chapterId)
        deleteTranscript(chapterId)
    }
}

private fun Flow<TranscriptWithSegments?>.ordered() = map { value ->
    value?.copy(segments = value.segments.sortedBy(TranscriptSegment::ordinal))
}

val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS chapter_transcripts (
                chapterId TEXT NOT NULL PRIMARY KEY,
                sourceType TEXT NOT NULL,
                engineLabel TEXT NOT NULL,
                updatedAtMs INTEGER NOT NULL,
                FOREIGN KEY(chapterId) REFERENCES chapters(id) ON UPDATE NO ACTION ON DELETE CASCADE
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS transcript_segments (
                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                chapterId TEXT NOT NULL,
                ordinal INTEGER NOT NULL,
                startMs INTEGER NOT NULL,
                endMs INTEGER NOT NULL,
                text TEXT NOT NULL,
                FOREIGN KEY(chapterId) REFERENCES chapters(id) ON UPDATE NO ACTION ON DELETE CASCADE
            )
        """.trimIndent())
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_transcript_segments_chapterId_ordinal ON transcript_segments (chapterId, ordinal)")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_transcript_segments_chapterId_startMs ON transcript_segments (chapterId, startMs)")
    }
}
