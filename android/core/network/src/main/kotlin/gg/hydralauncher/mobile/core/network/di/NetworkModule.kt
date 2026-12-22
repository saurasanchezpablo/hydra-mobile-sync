package gg.hydralauncher.mobile.core.network.di

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import gg.hydralauncher.mobile.core.network.BuildConfig
import gg.hydralauncher.mobile.core.network.HydraApi
import gg.hydralauncher.mobile.core.network.HydraAuthApi
import gg.hydralauncher.mobile.core.network.Steam250Api
import gg.hydralauncher.mobile.core.network.SteamStoreApi
import gg.hydralauncher.mobile.core.network.SteamWebApi
import gg.hydralauncher.mobile.core.network.auth.AuthTokenSource
import gg.hydralauncher.mobile.core.network.auth.HydraAuthInterceptor
import gg.hydralauncher.mobile.core.network.createHydraApi
import gg.hydralauncher.mobile.core.network.createHydraAuthApi
import gg.hydralauncher.mobile.core.network.createSteam250Api
import gg.hydralauncher.mobile.core.network.createSteamStoreApi
import gg.hydralauncher.mobile.core.network.createSteamWebApi
import gg.hydralauncher.mobile.core.network.debrid.DebridApis
import gg.hydralauncher.mobile.core.network.debrid.createDebridApis
import gg.hydralauncher.mobile.core.network.selfhosted.SelfHostedInterceptor
import gg.hydralauncher.mobile.core.network.selfhosted.SelfHostedServer
import java.util.concurrent.TimeUnit
import javax.inject.Qualifier
import javax.inject.Singleton
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor

/** The client that signs Hydra API requests with the session's token. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
internal annotation class AuthenticatedClient

@Module
@InstallIn(SingletonComponent::class)
internal object NetworkModule {

    private const val UNKNOWN_APP_VERSION = "0.0.0"

    @Provides
    @Singleton
    fun okHttpClient(@ApplicationContext context: Context): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .addInterceptor(userAgentInterceptor(context))
        .apply {
            if (BuildConfig.DEBUG) {
                addInterceptor(
                    HttpLoggingInterceptor().apply {
                        level = HttpLoggingInterceptor.Level.BASIC
                        redactHeader("Authorization")
                    },
                )
            }
        }
        .build()

    private fun userAgentInterceptor(context: Context): Interceptor {
        val packageInfo = runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
        val userAgent = "Hydra Mobile/${packageInfo?.versionName ?: UNKNOWN_APP_VERSION} (Android)"
        return Interceptor { chain ->
            chain.proceed(chain.request().newBuilder().header("User-Agent", userAgent).build())
        }
    }

    /** The URL lives on the device, like the desktop's setting, and outlives sign-outs. */
    @Provides
    @Singleton
    fun selfHostedServer(@ApplicationContext context: Context, client: OkHttpClient): SelfHostedServer {
        val prefs = context.getSharedPreferences("hydra_self_hosted", Context.MODE_PRIVATE)
        return SelfHostedServer(
            initialUrl = prefs.getString(SELF_HOSTED_URL, null),
            saveUrl = { url -> prefs.edit().putString(SELF_HOSTED_URL, url).apply() },
            client = client.newBuilder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).build(),
        )
    }

    private const val SELF_HOSTED_URL = "url"

    /**
     * Shares the base client's pool; the auth interceptor goes first so the logger sees the signed
     * request, and the self-hosted one right after it, so save requests keep the token when moved.
     */
    @Provides
    @Singleton
    @AuthenticatedClient
    fun authenticatedClient(client: OkHttpClient, tokens: AuthTokenSource, selfHosted: SelfHostedServer): OkHttpClient {
        val apiHost = BuildConfig.HYDRA_API_URL.toHttpUrl().host
        val auth = HydraAuthInterceptor(tokens, apiHost)
        return client.newBuilder()
            .apply {
                interceptors().add(0, auth)
                interceptors().add(1, SelfHostedInterceptor(selfHosted, apiHost))
            }
            .authenticator(auth)
            .build()
    }

    @Provides
    @Singleton
    fun hydraApi(@AuthenticatedClient client: OkHttpClient): HydraApi = createHydraApi(client)

    @Provides
    @Singleton
    fun hydraAuthApi(client: OkHttpClient): HydraAuthApi = createHydraAuthApi(client)

    @Provides
    @Singleton
    fun steamStoreApi(client: OkHttpClient): SteamStoreApi = createSteamStoreApi(client)

    @Provides
    @Singleton
    fun steamWebApi(client: OkHttpClient): SteamWebApi = createSteamWebApi(client)

    @Provides
    @Singleton
    fun steam250Api(client: OkHttpClient): Steam250Api = createSteam250Api(client)

    @Provides
    @Singleton
    fun debridApis(client: OkHttpClient): DebridApis = createDebridApis(client)
}
