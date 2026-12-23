package com.lowkey.music.di

import android.content.Context
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.room.Room
import java.io.File
import com.lowkey.music.data.local.db.LowKeyDao
import com.lowkey.music.data.local.db.LowKeyDatabase
import com.lowkey.music.data.remote.lyrics.LrcLibApi
import com.lowkey.music.data.repository.YouTubeMusicRepository
import com.lowkey.music.player.service.RadioProvider
import com.lowkey.music.player.service.StreamResolver
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideJson(): Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        explicitNulls = false
    }

    @Provides
    @Singleton
    fun provideOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
        .dispatcher(
            okhttp3.Dispatcher().apply {
                maxRequests = 64
                maxRequestsPerHost = 24
            }
        )
        .connectionPool(okhttp3.ConnectionPool(24, 5, TimeUnit.MINUTES))
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .retryOnConnectionFailure(true)
        .build()

    @Provides
    @Singleton
    fun provideLrcLibApi(
        okHttpClient: OkHttpClient,
        json: Json
    ): LrcLibApi = Retrofit.Builder()
        .baseUrl("https://lrclib.net/")
        .client(okHttpClient)
        .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
        .build()
        .create(LrcLibApi::class.java)

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): LowKeyDatabase =
        Room.databaseBuilder(
            context,
            LowKeyDatabase::class.java,
            "lowkey_music.db"
        )
            .addMigrations(
                LowKeyDatabase.MIGRATION_1_2,
                LowKeyDatabase.MIGRATION_2_3,
                LowKeyDatabase.MIGRATION_3_4,
                LowKeyDatabase.MIGRATION_4_5
            )
            .build()

    @Provides
    @Singleton
    fun provideLowKeyDao(db: LowKeyDatabase): LowKeyDao = db.lowKeyDao()

    @Provides
    @Singleton
    fun provideAudioCache(@ApplicationContext context: Context): SimpleCache {
        val cacheDir = File(context.cacheDir, "lowkey_audio_cache")
        return SimpleCache(
            cacheDir,
            LeastRecentlyUsedCacheEvictor(512L * 1024L * 1024L),
            StandaloneDatabaseProvider(context)
        )
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class RepositoryBindingsModule {
    @Binds
    @Singleton
    abstract fun bindStreamResolver(impl: YouTubeMusicRepository): StreamResolver

    @Binds
    @Singleton
    abstract fun bindRadioProvider(impl: YouTubeMusicRepository): RadioProvider
}
