package dev.velox.downloader

import android.app.Application
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import dev.velox.downloader.data.db.VeloxDatabase
import dev.velox.downloader.data.prefs.VeloxPreferences
import dev.velox.downloader.data.repository.DownloadRepository
import dev.velox.downloader.engine.VeloxDownloadEngine

class VeloxApplication : Application() {

    lateinit var database: VeloxDatabase
        private set

    lateinit var preferences: VeloxPreferences
        private set

    lateinit var downloadEngine: VeloxDownloadEngine
        private set

    lateinit var repository: DownloadRepository
        private set

    override fun onCreate() {
        super.onCreate()
        PDFBoxResourceLoader.init(applicationContext)
        database = VeloxDatabase.getInstance(this)
        preferences = VeloxPreferences(this)
        downloadEngine = VeloxDownloadEngine(
            context = this,
            dao = database.veloxDao(),
            preferences = preferences,
            onCheckpointDatabase = {
                runCatching {
                    database.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
                }
            }
        )
        repository = DownloadRepository(
            dao = database.veloxDao(),
            preferences = preferences,
            engine = downloadEngine
        )
    }
}
