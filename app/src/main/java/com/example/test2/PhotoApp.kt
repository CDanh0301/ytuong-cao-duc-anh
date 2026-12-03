package com.example.test2

import com.example.test2.telemetry.TelemetrySanitizer
import android.util.Log
import android.app.Application
import androidx.core.os.UserManagerCompat
import coil.ImageLoader
import coil.ImageLoaderFactory
import com.example.test2.config.FirebaseRemoteConfigAdapter
import com.example.test2.config.RuntimeConfigHolder
import com.example.test2.data.local.prefs.CloudAiPrefsDataSource
import com.example.test2.di.AppContainer
import com.example.test2.di.AppModule
import com.example.test2.di.AppViewModelFactory
import com.example.test2.notifications.ScreenshotNotificationHelper
import com.example.test2.security.AppCheckHolder
import com.example.test2.security.FirebaseAppCheckTokenProvider
import com.example.test2.services.AgingJobScheduler
import com.example.test2.services.ScreenshotDetectionManager
import com.example.test2.services.ScreenshotJobScheduler
import com.example.test2.services.ScreenshotQueueWorker
import com.example.test2.storage.EncryptedPhotoFetcher
import com.example.test2.storage.VaultImageRequest
import com.example.test2.storage.VaultImageRequestKeyer
import com.example.test2.storage.VaultThumbnailStore
import com.example.test2.telemetry.FirebaseCrashlyticsReporter
import com.example.test2.telemetry.FirebasePerformanceTracker
import com.example.test2.telemetry.PerformanceHolder
import com.example.test2.util.AppLogger
import com.google.firebase.FirebaseApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

import java.util.concurrent.atomic.AtomicBoolean

class PhotoApp : Application(), ImageLoaderFactory {

    companion object {
        private val metadataDirty = AtomicBoolean(false)

        fun markMetadataDirty() {
            metadataDirty.set(true)
        }

        fun consumeMetadataDirty(): Boolean {
            return metadataDirty.getAndSet(false)
        }
    }

    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Application-scoped dependency container guaranteeing a single [com.example.test2.shared.repository.IPhotoRepository]
     * and shared state across [MainActivity], [com.example.test2.search.QuickSearchActivity], and tests.
     */
    val container: AppContainer by lazy {
        AppModule.createContainer(this, AppViewModelFactory.hasStoragePermission(this))
    }

    override fun newImageLoader(): ImageLoader {
        val thumbnailStore = VaultThumbnailStore(this)
        return ImageLoader.Builder(this)
            .memoryCache {
                coil.memory.MemoryCache.Builder(this)
                    .maxSizePercent(0.28)
                    .build()
            }
            .fetcherDispatcher(Dispatchers.IO.limitedParallelism(4))
            .components {
                add(coil.intercept.Interceptor { chain ->
                    val request = chain.request
                    val isEncrypted = when (val data = request.data) {
                        is VaultImageRequest -> data.file.name.endsWith(".enc") || data.file.name.endsWith(".thumb")
                        is java.io.File -> data.name.endsWith(".enc") || data.name.endsWith(".thumb")
                        is String -> data.endsWith(".enc") || data.endsWith(".thumb")
                        is android.net.Uri -> data.path?.let { it.endsWith(".enc") || it.endsWith(".thumb") } == true
                        else -> false
                    }
                    val newRequest = if (isEncrypted) {
                        request.newBuilder()
                            .diskCachePolicy(coil.request.CachePolicy.DISABLED)
                            .memoryCachePolicy(coil.request.CachePolicy.ENABLED)
                            .build()
                    } else {
                        request
                    }
                    chain.proceed(newRequest)
                })
                add(VaultImageRequestKeyer())
                add(EncryptedPhotoFetcher.VaultRequestFactory(thumbnailStore))
                add(EncryptedPhotoFetcher.StringFactory())
                add(EncryptedPhotoFetcher.UriFactory())
                add(EncryptedPhotoFetcher.FileFactory())
            }
            .crossfade(true)
            .build()
    }

    override fun onCreate() {
        super.onCreate()
        initFirebaseTelemetryAndConfig()

        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            AppLogger.d("PhotoApp", "FATAL CRASH: ${Log.getStackTraceString(throwable)}")
            // Crashlytics records what it receives here, so message text must not reach it.
            defaultHandler?.uncaughtException(
                thread,
                if (BuildConfig.DEBUG) throwable else TelemetrySanitizer.withoutMessages(throwable)
            )
        }
        ScreenshotNotificationHelper.createNotificationChannel(this)

        // 1. Arm JobScheduler with TriggerContentUri and daily aging monitor worker
        ScreenshotJobScheduler.schedule(this)
        AgingJobScheduler.schedule(this)

        // 2. Ensure pending screenshot queue worker is armed
        ScreenshotQueueWorker.enqueue(this)

        // 3. Check for any recent screenshots captured while app was closed
        checkLatestScreenshot()
    }

    private fun initFirebaseTelemetryAndConfig() {
        try {
            if (UserManagerCompat.isUserUnlocked(this)) {
                FirebaseApp.initializeApp(this)
            }
        } catch (_: Throwable) {
            // Direct Boot or test environment; adapters fail safely below.
        }

        val crashReporter = FirebaseCrashlyticsReporter().apply {
            setCollectionEnabled(!BuildConfig.DEBUG)
            setCustomKey("db_version", com.example.test2.database.AppDatabaseHelper.DATABASE_VERSION.toString())
        }
        AppLogger.installCrashReporter(crashReporter)

        PerformanceHolder.install(FirebasePerformanceTracker())

        val appCheckProvider = FirebaseAppCheckTokenProvider().apply {
            initialize(this@PhotoApp)
        }
        AppCheckHolder.install(appCheckProvider)

        val remoteConfigAdapter = FirebaseRemoteConfigAdapter()
        RuntimeConfigHolder.install(remoteConfigAdapter)
        remoteConfigAdapter.refreshAsync()

        // Populate non-sensitive diagnostic keys asynchronously without blocking cold start.
        applicationScope.launch {
            try {
                val vaultEnabled = AppModule.provideVaultManager(this@PhotoApp).isVaultEnabled()
                val cloudReady = CloudAiPrefsDataSource(this@PhotoApp).getConfig().isCloudReady()
                val isPro = container.repository.accountTier.value.isPro
                crashReporter.setCustomKey("vault_enabled", vaultEnabled.toString())
                crashReporter.setCustomKey("cloud_ai_ready", cloudReady.toString())
                crashReporter.setCustomKey("is_pro", isPro.toString())
            } catch (_: Throwable) {
            }
        }
    }

    fun checkLatestScreenshot() {
        applicationScope.launch {
            ScreenshotDetectionManager.checkAndProcessScreenshots(this@PhotoApp)
        }
    }
}
