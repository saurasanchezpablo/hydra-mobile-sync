package gg.hydralauncher.mobile.core.network.debrid

import gg.hydralauncher.mobile.core.network.hydraRetrofit
import gg.hydralauncher.mobile.core.network.model.AllDebridReplyDto
import gg.hydralauncher.mobile.core.network.model.PremiumizeReplyDto
import gg.hydralauncher.mobile.core.network.model.RealDebridAddedDto
import gg.hydralauncher.mobile.core.network.model.RealDebridLinkDto
import gg.hydralauncher.mobile.core.network.model.RealDebridTorrentDto
import gg.hydralauncher.mobile.core.network.model.RealDebridUserDto
import gg.hydralauncher.mobile.core.network.model.TorBoxReplyDto
import java.net.Inet4Address
import okhttp3.Dns
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import retrofit2.Response
import retrofit2.http.Field
import retrofit2.http.FormUrlEncoded
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Multipart
import retrofit2.http.POST
import retrofit2.http.Part
import retrofit2.http.Path
import retrofit2.http.Query

/** Call these through [realDebrid], [allDebrid], [premiumize] and [torBox], which turn a refusal into a [DebridException]. */
class DebridApis(val realDebrid: RealDebridApi, val allDebrid: AllDebridApi, val premiumize: PremiumizeApi, val torBox: TorBoxApi)

interface RealDebridApi {
    @GET("user")
    suspend fun user(@Header("Authorization") bearer: String): RealDebridUserDto

    /** Without a body when there are none. */
    @GET("torrents")
    suspend fun torrents(@Header("Authorization") bearer: String, @Query("limit") limit: Int = 5000): Response<List<RealDebridTorrentDto>>

    @GET("torrents/info/{id}")
    suspend fun torrent(@Header("Authorization") bearer: String, @Path("id") id: String): RealDebridTorrentDto

    @FormUrlEncoded
    @POST("torrents/addMagnet")
    suspend fun addMagnet(@Header("Authorization") bearer: String, @Field("magnet") magnet: String): RealDebridAddedDto

    @FormUrlEncoded
    @POST("torrents/selectFiles/{id}")
    suspend fun selectFiles(@Header("Authorization") bearer: String, @Path("id") id: String, @Field("files") files: String = "all")

    @FormUrlEncoded
    @POST("unrestrict/link")
    suspend fun unrestrict(@Header("Authorization") bearer: String, @Field("link") link: String): RealDebridLinkDto
}

interface AllDebridApi {
    @GET("v4/user")
    suspend fun user(@Header("Authorization") bearer: String, @Query("agent") agent: String = AGENT): AllDebridReplyDto

    /** Adding one that's there already gives the same id. */
    @FormUrlEncoded
    @POST("v4/magnet/upload")
    suspend fun addMagnet(@Header("Authorization") bearer: String, @Field("magnets[]") magnet: String, @Field("agent") agent: String = AGENT): AllDebridReplyDto

    @FormUrlEncoded
    @POST("v4.1/magnet/status")
    suspend fun magnet(@Header("Authorization") bearer: String, @Field("id") id: Long, @Field("agent") agent: String = AGENT): AllDebridReplyDto

    @FormUrlEncoded
    @POST("v4/magnet/files")
    suspend fun files(@Header("Authorization") bearer: String, @Field("id[]") id: Long, @Field("agent") agent: String = AGENT): AllDebridReplyDto

    @FormUrlEncoded
    @POST("v4/link/unlock")
    suspend fun unlock(@Header("Authorization") bearer: String, @Field("link") link: String, @Field("agent") agent: String = AGENT): AllDebridReplyDto

    @FormUrlEncoded
    @POST("v4/link/delayed")
    suspend fun delayed(@Header("Authorization") bearer: String, @Field("id") id: Long, @Field("agent") agent: String = AGENT): AllDebridReplyDto

    private companion object {
        const val AGENT = "HydraMobile"
    }
}

interface PremiumizeApi {
    @GET("account/info")
    suspend fun account(@Query("apikey") token: String): PremiumizeReplyDto

    /** The files of a torrent Premiumize has, with links to them. */
    @FormUrlEncoded
    @POST("transfer/directdl")
    suspend fun files(@Field("apikey") token: String, @Field("src") magnet: String): PremiumizeReplyDto

    @GET("transfer/list")
    suspend fun transfers(@Query("apikey") token: String): PremiumizeReplyDto

    /** Has Premiumize get a torrent. */
    @FormUrlEncoded
    @POST("transfer/create")
    suspend fun addMagnet(@Field("apikey") token: String, @Field("src") magnet: String): PremiumizeReplyDto
}

interface TorBoxApi {
    @GET("user/me")
    suspend fun user(@Header("Authorization") bearer: String): TorBoxReplyDto

    @GET("torrents/mylist?bypass_cache=true")
    suspend fun torrents(@Header("Authorization") bearer: String, @Query("limit") limit: Int = 1000): TorBoxReplyDto

    /** [magnet] is a form field of that name. */
    @Multipart
    @POST("torrents/createtorrent")
    suspend fun addMagnet(@Header("Authorization") bearer: String, @Part magnet: MultipartBody.Part): TorBoxReplyDto

    @GET("torrents/requestdl")
    suspend fun link(
        @Header("Authorization") bearer: String,
        @Query("token") token: String,
        @Query("torrent_id") torrentId: Long,
        @Query("file_id") fileId: Long,
    ): TorBoxReplyDto
}

/** The base addresses are parameters for the tests. */
fun createDebridApis(
    client: OkHttpClient,
    realDebridUrl: String = "https://api.real-debrid.com/rest/1.0/",
    allDebridUrl: String = "https://api.alldebrid.com/",
    premiumizeUrl: String = "https://www.premiumize.me/api/",
    torBoxUrl: String = "https://api.torbox.app/v1/api/",
): DebridApis {
    // without the app's interceptors: a debug build's logs whole addresses, and some of these hold the token
    val silent = client.newBuilder().apply { interceptors().clear() }.build()
    // Real-Debrid ties links to the address that asked for them, and downloads over IPv4
    val overIpv4 = silent.newBuilder().dns { host -> Dns.SYSTEM.lookup(host).let { all -> all.filter { it is Inet4Address }.ifEmpty { all } } }.build()
    return DebridApis(
        hydraRetrofit(overIpv4, realDebridUrl).create(RealDebridApi::class.java),
        hydraRetrofit(silent, allDebridUrl).create(AllDebridApi::class.java),
        hydraRetrofit(silent, premiumizeUrl).create(PremiumizeApi::class.java),
        hydraRetrofit(silent, torBoxUrl).create(TorBoxApi::class.java),
    )
}
