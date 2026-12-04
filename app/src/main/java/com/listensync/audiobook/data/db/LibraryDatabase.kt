package com.listensync.audiobook.data.db

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Database(
    entities = [
        Book::class, Chapter::class, PlaybackProgress::class, ChapterTranscript::class, TranscriptSegment::class,
        Novel::class, NovelChapter::class, ChapterAsrCache::class,
        ChapterCommentFetch::class, ChapterComment::class, CustomCommentSource::class,
    ],
    version = 5,
)
abstract class LibraryDatabase : RoomDatabase() {
    abstract fun libraryDao(): LibraryDao
    abstract fun transcriptDao(): TranscriptDao
    abstract fun novelDao(): NovelDao
    abstract fun commentDao(): CommentDao
}

@Dao
abstract class LibraryDao {
    @Query(
        """
        SELECT b.*, c.title AS chapterTitle, c.ordinal AS chapterOrdinal, p.positionMs,
            p.positionMs + COALESCE((
                SELECT SUM(earlier.durationMs) FROM chapters earlier
                WHERE earlier.bookId = b.id AND earlier.ordinal < c.ordinal
            ), 0) AS bookPositionMs
        FROM books b
        LEFT JOIN playback_progress p ON p.bookId = b.id
        LEFT JOIN chapters c ON c.id = p.chapterId
        ORDER BY COALESCE(p.updatedAtMs, b.importedAtMs) DESC, b.id
        """
    )
    abstract fun observeShelf(): Flow<List<ShelfBook>>

    @Query("SELECT * FROM books WHERE id = :id")
    abstract suspend fun book(id: String): Book?

    @Query("UPDATE books SET skipIntroSeconds = :intro, skipOutroSeconds = :outro WHERE id = :bookId")
    abstract suspend fun updateChapterSkips(bookId: String, intro: Int, outro: Int): Int

    @Query("SELECT * FROM chapters WHERE bookId = :bookId ORDER BY ordinal")
    abstract suspend fun chapters(bookId: String): List<Chapter>

    @Query("SELECT * FROM playback_progress WHERE bookId = :bookId")
    protected abstract suspend fun progress(bookId: String): PlaybackProgress?

    @Query("SELECT bookId FROM playback_progress ORDER BY updatedAtMs DESC LIMIT 1")
    protected abstract suspend fun lastPlayedBookId(): String?

    @Query("SELECT EXISTS(SELECT 1 FROM chapters WHERE bookId = :bookId AND id = :chapterId)")
    protected abstract suspend fun containsChapter(bookId: String, chapterId: String): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM books WHERE sourceTreeUri = :uri) OR EXISTS(SELECT 1 FROM chapters WHERE uri = :uri)")
    abstract suspend fun usesGrant(uri: String): Boolean

    @Insert
    protected abstract suspend fun insertBook(book: Book)

    @Insert
    protected abstract suspend fun insertChapters(chapters: List<Chapter>)

    @Upsert
    protected abstract suspend fun upsertProgress(progress: PlaybackProgress)

    @Query("DELETE FROM books WHERE id = :bookId")
    abstract suspend fun deleteBook(bookId: String)

    @Transaction
    open suspend fun insert(book: Book, chapters: List<Chapter>) {
        insertBook(book)
        insertChapters(chapters)
    }

    @Transaction
    open suspend fun contents(bookId: String?): BookContents? {
        val id = bookId ?: lastPlayedBookId() ?: return null
        return BookContents(book(id) ?: return null, chapters(id), progress(id))
    }

    @Transaction
    open suspend fun storeProgress(value: PlaybackProgress) {
        if (containsChapter(value.bookId, value.chapterId)) upsertProgress(value)
    }
}

val MIGRATION_4_5 = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE chapters ADD COLUMN clipStartMs INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE chapters ADD COLUMN clipEndMs INTEGER")
        db.execSQL("ALTER TABLE books ADD COLUMN skipIntroSeconds INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE books ADD COLUMN skipOutroSeconds INTEGER NOT NULL DEFAULT 0")
    }
}
