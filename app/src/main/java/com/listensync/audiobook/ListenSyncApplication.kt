package com.listensync.audiobook

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import android.util.Log
import androidx.room.Room
import com.listensync.audiobook.data.asr.AudioChunkExtractor
import com.listensync.audiobook.data.asr.OfflineModelRepository
import com.listensync.audiobook.data.asr.TranscriptionManager
import com.listensync.audiobook.data.comments.CommentManager
import com.listensync.audiobook.data.db.LibraryDatabase
import com.listensync.audiobook.data.db.MIGRATION_1_2
import com.listensync.audiobook.data.db.MIGRATION_2_3
import com.listensync.audiobook.data.db.MIGRATION_3_4
import com.listensync.audiobook.data.db.MIGRATION_4_5
import com.listensync.audiobook.data.db.PlaybackProgress
import com.listensync.audiobook.data.importer.ArtworkFiles
import com.listensync.audiobook.data.importer.AudioImporter
import com.listensync.audiobook.data.novel.NovelImporter
import com.listensync.audiobook.data.prefs.AsrPreferences
import com.listensync.audiobook.data.prefs.CommentPreferences
import com.listensync.audiobook.data.prefs.PlaybackPreferences
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class ListenSyncApplication : Application() {
    private val appContainer = lazy { AppContainer(this) }
    val container by appContainer

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (appContainer.isInitialized() && level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW &&
            level != ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
        ) {
            container.trimRecognizer()
        }
    }
}

val Context.appContainer: AppContainer
    get() = (applicationContext as ListenSyncApplication).container

class AppContainer(context: Context) {
    private val application = context.applicationContext
    private val database by lazy {
        Room.databaseBuilder(application, LibraryDatabase::class.java, "listensync.db")
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
            .build()
    }
    val library by lazy { database.libraryDao() }
    val transcripts by lazy { database.transcriptDao() }
    val novels by lazy { database.novelDao() }
    val novelImporter by lazy { NovelImporter(application, library, novels) }
    val asrPreferences by lazy { AsrPreferences(application) }
    private val asrHttp by lazy { OkHttpClient.Builder().followSslRedirects(false).readTimeout(120, TimeUnit.SECONDS).build() }
    private val offlineModelRepository = lazy { OfflineModelRepository(application, applicationScope, asrHttp) }
    val offlineModels by offlineModelRepository

    fun trimRecognizer() {
        if (offlineModelRepository.isInitialized()) offlineModels.trimRecognizer()
    }
    val transcription by lazy {
        val cloud = asrHttp.newBuilder().followRedirects(false).followSslRedirects(false).build()
        TranscriptionManager(applicationScope, transcripts, novels, AudioChunkExtractor(application), offlineModels, cloud)
    }
    val commentDao by lazy { database.commentDao() }
    val commentPreferences by lazy { CommentPreferences(application) }
    val comments by lazy {
        val http = OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build()
        CommentManager(applicationScope, commentDao, commentPreferences, http, "ListenSync/${BuildConfig.VERSION_NAME}")
    }
    val preferences by lazy { PlaybackPreferences(application) }
    val artwork by lazy { ArtworkFiles(application) }
    val importer by lazy { AudioImporter(application, library, artwork) }

    private val progressWrites = Mutex()
    private val speedWrites = Mutex()
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    fun saveProgress(progress: PlaybackProgress) {
        // Enter the mutex at the call site to keep snapshots ordered, even across service recreation.
        applicationScope.launch(start = CoroutineStart.UNDISPATCHED) {
            progressWrites.withLock {
                try {
                    library.storeProgress(progress)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Log.e("ListenSync", "Could not save playback progress", error)
                }
            }
        }
    }

    fun saveSpeed(speed: Float) {
        applicationScope.launch(start = CoroutineStart.UNDISPATCHED) {
            speedWrites.withLock {
                try {
                    preferences.setSpeed(speed)
                } catch (error: java.io.IOException) {
                    Log.e("ListenSync", "Could not save playback speed", error)
                }
            }
        }
    }

    suspend fun initialSettings() = speedWrites.withLock { preferences.settings.first() }

    suspend fun playbackContents(bookId: String?) =
        progressWrites.withLock { library.contents(bookId) }
}
