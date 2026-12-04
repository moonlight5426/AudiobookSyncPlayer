package com.listensync.audiobook.data.db

import androidx.room.Dao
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
import kotlinx.coroutines.flow.Flow

@Entity(
    tableName = "chapter_comment_fetches",
    primaryKeys = ["chapterId", "sourceId"],
    foreignKeys = [ForeignKey(
        entity = Chapter::class, parentColumns = ["id"], childColumns = ["chapterId"], onDelete = ForeignKey.CASCADE,
    )],
    indices = [Index(value = ["sourceId", "requestKey", "fetchedAtMs"])],
)
data class ChapterCommentFetch(
    val chapterId: String,
    val sourceId: String,
    val sourceName: String,
    val querySummary: String,
    val queryKey: String,
    val requestKey: String,
    val matchedBookTitle: String?,
    val matchedChapterLabel: String?,
    val fetchedAtMs: Long,
    val commentCount: Int,
)

@Entity(
    tableName = "chapter_comments",
    foreignKeys = [ForeignKey(
        entity = Chapter::class, parentColumns = ["id"], childColumns = ["chapterId"], onDelete = ForeignKey.CASCADE,
    )],
    indices = [
        Index(value = ["chapterId", "sourceId", "ordinal"]),
        Index(value = ["chapterId", "sourceId", "externalId"], unique = true),
        Index("sourceId"),
    ],
)
data class ChapterComment(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val chapterId: String,
    val sourceId: String,
    val externalId: String,
    val ordinal: Int,
    val author: String,
    val content: String,
    val publishedAtText: String?,
    val likes: Int,
    val chapterMatched: Boolean,
    val sourceName: String,
    val sourceUrl: String?,
)

@Entity(tableName = "custom_comment_sources")
data class CustomCommentSource(
    @PrimaryKey val id: String,
    val name: String,
    val enabled: Boolean,
    val ruleJson: String,
    val updatedAtMs: Long,
)

data class ChapterCommentCache(
    val id: String,
    @Relation(parentColumn = "id", entityColumn = "chapterId")
    val fetches: List<ChapterCommentFetch>,
    @Relation(parentColumn = "id", entityColumn = "chapterId")
    val comments: List<ChapterComment>,
)

data class ReusableCommentFetch(val fetch: ChapterCommentFetch, val comments: List<ChapterComment>)

@Dao
abstract class CommentDao {
    @Transaction
    @Query("SELECT id FROM chapters WHERE id = :chapterId")
    abstract fun observeChapter(chapterId: String): Flow<ChapterCommentCache?>

    @Query("SELECT * FROM chapter_comment_fetches WHERE chapterId = :chapterId AND sourceId = :sourceId")
    abstract suspend fun fetch(chapterId: String, sourceId: String): ChapterCommentFetch?

    @Query("SELECT * FROM chapter_comments WHERE chapterId = :chapterId AND sourceId = :sourceId ORDER BY ordinal")
    protected abstract suspend fun comments(chapterId: String, sourceId: String): List<ChapterComment>

    @Query("""
        SELECT f.* FROM chapter_comment_fetches f JOIN chapters c ON c.id = f.chapterId
        WHERE c.bookId = :bookId AND f.sourceId = :sourceId AND f.requestKey = :requestKey
          AND f.fetchedAtMs > :cutoff AND f.fetchedAtMs <= :now
        ORDER BY f.fetchedAtMs DESC LIMIT 1
    """)
    protected abstract suspend fun reusableFetch(
        bookId: String, sourceId: String, requestKey: String, cutoff: Long, now: Long,
    ): ChapterCommentFetch?

    @Transaction
    open suspend fun reusableBookComments(
        bookId: String, sourceId: String, requestKey: String, cutoff: Long, now: Long,
    ): ReusableCommentFetch? {
        val fetch = reusableFetch(bookId, sourceId, requestKey, cutoff, now) ?: return null
        return ReusableCommentFetch(fetch, comments(fetch.chapterId, sourceId))
    }

    @Query("SELECT EXISTS(SELECT 1 FROM chapters WHERE id = :chapterId)")
    protected abstract suspend fun chapterExists(chapterId: String): Boolean

    @Query("DELETE FROM chapter_comments WHERE chapterId = :chapterId AND sourceId = :sourceId")
    protected abstract suspend fun deleteSourceComments(chapterId: String, sourceId: String)

    @Insert
    protected abstract suspend fun insertComments(comments: List<ChapterComment>)

    @Upsert
    protected abstract suspend fun upsertFetch(fetch: ChapterCommentFetch)

    @Transaction
    open suspend fun replace(
        fetch: ChapterCommentFetch, comments: List<ChapterComment>, expectedCustomSource: CustomCommentSource? = null,
    ): Boolean {
        if (!chapterExists(fetch.chapterId)) return false
        if (expectedCustomSource != null && customSource(expectedCustomSource.id) != expectedCustomSource) return false
        deleteSourceComments(fetch.chapterId, fetch.sourceId)
        insertComments(comments)
        upsertFetch(fetch)
        return true
    }

    @Query("DELETE FROM chapter_comments WHERE chapterId = :chapterId")
    protected abstract suspend fun deleteChapterComments(chapterId: String)

    @Query("DELETE FROM chapter_comment_fetches WHERE chapterId = :chapterId")
    protected abstract suspend fun deleteChapterFetches(chapterId: String)

    @Transaction
    open suspend fun clearChapter(chapterId: String) {
        deleteChapterComments(chapterId)
        deleteChapterFetches(chapterId)
    }

    @Query("SELECT * FROM custom_comment_sources ORDER BY updatedAtMs DESC, id")
    abstract fun observeCustomSources(): Flow<List<CustomCommentSource>>

    @Query("SELECT * FROM custom_comment_sources WHERE enabled = 1 ORDER BY updatedAtMs DESC, id")
    abstract suspend fun enabledCustomSources(): List<CustomCommentSource>

    @Query("SELECT * FROM custom_comment_sources WHERE id = :id")
    protected abstract suspend fun customSource(id: String): CustomCommentSource?

    @Upsert
    abstract suspend fun saveCustomSource(source: CustomCommentSource)

    @Query("UPDATE custom_comment_sources SET enabled = :enabled WHERE id = :id")
    abstract suspend fun setCustomEnabled(id: String, enabled: Boolean)

    @Query("DELETE FROM custom_comment_sources WHERE id = :id")
    protected abstract suspend fun deleteCustomSource(id: String)

    @Query("DELETE FROM chapter_comment_fetches WHERE sourceId = :id")
    protected abstract suspend fun deleteCustomFetches(id: String)

    @Query("DELETE FROM chapter_comments WHERE sourceId = :id")
    protected abstract suspend fun deleteCustomComments(id: String)

    @Transaction
    open suspend fun removeCustomSource(id: String) {
        deleteCustomComments(id)
        deleteCustomFetches(id)
        deleteCustomSource(id)
    }
}

val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS chapter_comment_fetches (
                chapterId TEXT NOT NULL,
                sourceId TEXT NOT NULL,
                sourceName TEXT NOT NULL,
                querySummary TEXT NOT NULL,
                queryKey TEXT NOT NULL,
                requestKey TEXT NOT NULL,
                matchedBookTitle TEXT,
                matchedChapterLabel TEXT,
                fetchedAtMs INTEGER NOT NULL,
                commentCount INTEGER NOT NULL,
                PRIMARY KEY(chapterId, sourceId),
                FOREIGN KEY(chapterId) REFERENCES chapters(id) ON UPDATE NO ACTION ON DELETE CASCADE
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX IF NOT EXISTS index_chapter_comment_fetches_sourceId_requestKey_fetchedAtMs ON chapter_comment_fetches (sourceId, requestKey, fetchedAtMs)")
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS chapter_comments (
                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                chapterId TEXT NOT NULL,
                sourceId TEXT NOT NULL,
                externalId TEXT NOT NULL,
                ordinal INTEGER NOT NULL,
                author TEXT NOT NULL,
                content TEXT NOT NULL,
                publishedAtText TEXT,
                likes INTEGER NOT NULL,
                chapterMatched INTEGER NOT NULL,
                sourceName TEXT NOT NULL,
                sourceUrl TEXT,
                FOREIGN KEY(chapterId) REFERENCES chapters(id) ON UPDATE NO ACTION ON DELETE CASCADE
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX IF NOT EXISTS index_chapter_comments_chapterId_sourceId_ordinal ON chapter_comments (chapterId, sourceId, ordinal)")
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_chapter_comments_chapterId_sourceId_externalId ON chapter_comments (chapterId, sourceId, externalId)")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_chapter_comments_sourceId ON chapter_comments (sourceId)")
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS custom_comment_sources (
                id TEXT NOT NULL PRIMARY KEY,
                name TEXT NOT NULL,
                enabled INTEGER NOT NULL,
                ruleJson TEXT NOT NULL,
                updatedAtMs INTEGER NOT NULL
            )
        """.trimIndent())
    }
}
