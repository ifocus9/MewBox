package com.mewbox.tv.di

import android.content.Context
import androidx.room.Room
import com.mewbox.tv.api.douban.DoubanApi
import com.mewbox.tv.api.net.HostInterceptor
import com.mewbox.tv.api.net.HostMapping
import com.mewbox.tv.api.net.SSLCompat
import com.mewbox.tv.api.sync.RemoteSyncStorage
import com.mewbox.tv.api.sync.WebDavSyncStorage
import com.mewbox.tv.catvod.SpiderLoader
import com.mewbox.tv.db.AppDatabase
import com.mewbox.tv.db.BookDao
import com.mewbox.tv.db.ConfigDao
import com.mewbox.tv.db.HistoryDao
import com.mewbox.tv.db.ReadingRecordDao
import com.mewbox.tv.db.SiteDao
import com.mewbox.tv.db.SyncTombstoneDao
import com.mewbox.tv.db.TrackDao
import com.mewbox.tv.db.WatchRecordDao
import com.mewbox.tv.domain.dlna.AndroidDlnaCastKeepAlive
import com.mewbox.tv.domain.dlna.DlnaCastKeepAlive
import com.mewbox.tv.engine.nodejs.NodeSpiderLoader
import com.mewbox.tv.engine.t4.T4SpiderLoader
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Named
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {
    /** 源 API 专用：宽松超时 + 忽略自签名证书，仅此 Client 使用 SSLCompat。
     * 配置高并发 Dispatcher（提高单 Host 并发至 64）与大连接池，解决多源同时请求同一本地/聚合服务器时的排队瓶颈。
     */
    @Provides @Singleton @Named("api")
    fun apiClient(hostMapping: HostMapping): OkHttpClient {
        val dispatcher = okhttp3.Dispatcher().apply {
            maxRequests = 128
            maxRequestsPerHost = 64
        }
        val pool = okhttp3.ConnectionPool(64, 5, TimeUnit.MINUTES)
        return SSLCompat.apply(OkHttpClient.Builder())
            .dispatcher(dispatcher)
            .connectionPool(pool)
            .addInterceptor(HostInterceptor(hostMapping))
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    /** 播放器/图片专用：做 127.0.0.1 映射、自动跟随重定向并具备 SSL 容错（兼容网盘多级 302 节点与 CDN）。
     * 配置专属连接池与连接重试，复用与网盘 CDN 节点的 TCP/TLS 链路，大幅减少 Range 串行分片请求的重连开销。
     */
    @Provides @Singleton @Named("player")
    fun playerClient(hostMapping: HostMapping): OkHttpClient =
        SSLCompat.apply(OkHttpClient.Builder())
            .addInterceptor(HostInterceptor(hostMapping))
            .connectionPool(okhttp3.ConnectionPool(32, 5, TimeUnit.MINUTES))
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()

    /** 豆瓣 Frodo 专用：固定公网 HTTPS 走标准 TLS（禁止套用源 API 的 SSLCompat 信任所有证书），
     * 统一注入 Frodo App UA。图片防盗链 Referer 由卡片 ImageRequest 单独注入，不经此 client。
     */
    @Provides @Singleton @Named("douban")
    fun doubanClient(): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor { chain ->
                chain.proceed(
                    chain.request().newBuilder()
                        .header("User-Agent", DoubanApi.FRODO_UA)
                        .build(),
                )
            }
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()

    /** WebDAV 云同步专用：使用系统标准 TLS（严禁套用源 API 的 SSLCompat），支持重定向。 */
    @Provides @Singleton @Named("webdav")
    fun webdavClient(): OkHttpClient =
        OkHttpClient.Builder()
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()

    /** DLNA 局域网专用：强制直连不走代理/VPN，短超时避免设备离线卡死 UI。 */
    @Provides @Singleton @Named("dlna")
    fun dlnaClient(): OkHttpClient =
        OkHttpClient.Builder()
            .proxy(java.net.Proxy.NO_PROXY)
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .build()

    /** AI 大模型专用：走系统标准 TLS（严禁套用源 API 的 SSLCompat），较长读取超时以兼容推理模型。 */
    @Provides @Singleton @Named("ai")
    fun aiClient(): OkHttpClient =
        OkHttpClient.Builder()
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
}

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {
    @Provides @Singleton
    fun database(@ApplicationContext context: Context): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, "mewbox.db")
            .addMigrations(
                AppDatabase.MIGRATION_1_2,
                AppDatabase.MIGRATION_2_3,
                AppDatabase.MIGRATION_3_4,
                AppDatabase.MIGRATION_4_5,
                AppDatabase.MIGRATION_5_6,
                AppDatabase.MIGRATION_6_7,
                AppDatabase.MIGRATION_7_8,
                AppDatabase.MIGRATION_8_9,
                AppDatabase.MIGRATION_9_10,
            )
            .fallbackToDestructiveMigration()
            .build()

    @Provides fun siteDao(db: AppDatabase): SiteDao = db.siteDao()
    @Provides fun configDao(db: AppDatabase): ConfigDao = db.configDao()
    @Provides fun historyDao(db: AppDatabase): HistoryDao = db.historyDao()
    @Provides fun trackDao(db: AppDatabase): TrackDao = db.trackDao()
    @Provides fun bookDao(db: AppDatabase): BookDao = db.bookDao()
    @Provides fun watchRecordDao(db: AppDatabase): WatchRecordDao = db.watchRecordDao()
    @Provides fun readingRecordDao(db: AppDatabase): ReadingRecordDao = db.readingRecordDao()
    @Provides fun syncTombstoneDao(db: AppDatabase): SyncTombstoneDao = db.syncTombstoneDao()
}

/** 引擎注册：新增 Node.js / QuickJS 引擎时只需在此再加一个 @IntoSet 绑定。 */
@Module
@InstallIn(SingletonComponent::class)
abstract class EngineModule {
    @Binds @IntoSet
    abstract fun bindT4(loader: T4SpiderLoader): SpiderLoader

    @Binds @IntoSet
    abstract fun bindNode(loader: NodeSpiderLoader): SpiderLoader
}

@Module
@InstallIn(SingletonComponent::class)
abstract class SyncModule {
    @Binds @Singleton
    abstract fun bindRemoteSyncStorage(impl: WebDavSyncStorage): RemoteSyncStorage
}

@Module
@InstallIn(SingletonComponent::class)
abstract class DlnaModule {
    @Binds @Singleton
    abstract fun bindDlnaCastKeepAlive(impl: AndroidDlnaCastKeepAlive): DlnaCastKeepAlive
}
