package app.tune.music.di

import android.content.Context
import androidx.room.Room
import app.tune.music.data.CacheableResponseInterceptor
import app.tune.music.data.OfflineFallbackInterceptor
import app.tune.music.data.ServerStatus
import app.tune.music.data.api.SubsonicApi
import app.tune.music.data.local.TuneDatabase
import dagger.hilt.android.qualifiers.ApplicationContext
import okhttp3.Cache
import java.io.File
import app.tune.music.data.session.SessionManager
import app.tune.music.data.session.SubsonicInterceptor
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.util.concurrent.TimeUnit
import javax.inject.Qualifier
import javax.inject.Singleton

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ApplicationScope

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun json(): Json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        explicitNulls = false
    }

    @Provides
    @Singleton
    fun okHttp(@ApplicationContext context: Context, sessions: SessionManager, tuneAuth: app.tune.music.data.session.TuneAuth,
               status: ServerStatus): OkHttpClient =
        OkHttpClient.Builder()
        .cache(Cache(File(context.cacheDir, "api"), 50L * 1024 * 1024))
        .addInterceptor(SubsonicInterceptor(sessions, tuneAuth))
        .addInterceptor(OfflineFallbackInterceptor(status))
        .addNetworkInterceptor(CacheableResponseInterceptor())
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    @Provides
    @Singleton
    fun api(client: OkHttpClient, json: Json): SubsonicApi = Retrofit.Builder()
        .baseUrl("http://server.invalid/")   // replaced per request by SubsonicInterceptor
        .client(client)
        .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
        .build()
        .create(SubsonicApi::class.java)

    @Provides
    @Singleton
    fun tuneServerApi(client: OkHttpClient, json: Json): app.tune.music.data.tune.TuneServerApi = Retrofit.Builder()
        .baseUrl("http://server.invalid/")   // replaced per request by SubsonicInterceptor
        .client(client)
        .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
        .build()
        .create(app.tune.music.data.tune.TuneServerApi::class.java)

    @Provides
    @Singleton
    fun database(@ApplicationContext context: Context): TuneDatabase =
        Room.databaseBuilder(context, TuneDatabase::class.java, "tune.db").fallbackToDestructiveMigration().build()

    @Provides fun historyDao(db: TuneDatabase) = db.history()
    @Provides fun downloadDao(db: TuneDatabase) = db.downloads()
    @Provides fun searchDao(db: TuneDatabase) = db.search()

    @Provides
    @Singleton
    @ApplicationScope
    fun appScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
}
