package com.listensync.audiobook.data.db

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "books", indices = [Index("sourceTreeUri")])
data class Book(
    @PrimaryKey val id: String,
    val title: String,
    val artist: String?,
    val sourceTreeUri: String?,
    val hasArtwork: Boolean,
    val durationMs: Long,
    val chapterCount: Int,
    val importedAtMs: Long,
    @ColumnInfo(defaultValue = "0") val skipIntroSeconds: Int = 0,
    @ColumnInfo(defaultValue = "0") val skipOutroSeconds: Int = 0,
)

@Entity(
    tableName = "chapters",
    foreignKeys = [ForeignKey(
        entity = Book::class,
        parentColumns = ["id"],
        childColumns = ["bookId"],
        onDelete = ForeignKey.CASCADE,
    )],
    indices = [Index(value = ["bookId", "ordinal"], unique = true), Index("uri")],
)
data class Chapter(
    @PrimaryKey val id: String,
    val bookId: String,
    val ordinal: Int,
    val title: String,
    val uri: String,
    val durationMs: Long,
    @ColumnInfo(defaultValue = "0") val clipStartMs: Long = 0,
    val clipEndMs: Long? = null,
)

@Entity(
    tableName = "playback_progress",
    foreignKeys = [
        ForeignKey(
            entity = Book::class,
            parentColumns = ["id"],
            childColumns = ["bookId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = Chapter::class,
            parentColumns = ["id"],
            childColumns = ["chapterId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("chapterId")],
)
data class PlaybackProgress(
    @PrimaryKey val bookId: String,
    val chapterId: String,
    val positionMs: Long,
    val updatedAtMs: Long,
)

data class ShelfBook(
    @Embedded val book: Book,
    val chapterTitle: String?,
    val chapterOrdinal: Int?,
    val positionMs: Long?,
    val bookPositionMs: Long?,
)

data class BookContents(
    val book: Book,
    val chapters: List<Chapter>,
    val progress: PlaybackProgress?,
)
