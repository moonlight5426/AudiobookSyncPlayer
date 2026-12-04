package com.listensync.audiobook.data.comments

internal fun commentQuery(
    title: String = "归山",
    chapter: String = "第12章 风过南桥.mp3",
    number: Int? = 12,
    novelTitle: String? = "第十二章 归来",
) = CommentQuery(
    bookId = "book", rawBookTitle = title, cleanedBookTitle = BookTitleCleaner.clean(title), bookArtist = "讲述者",
    chapterId = "chapter", chapterOrdinal = 11, chapterTitle = chapter, chapterNumber = number,
    novelChapterTitle = novelTitle,
)
