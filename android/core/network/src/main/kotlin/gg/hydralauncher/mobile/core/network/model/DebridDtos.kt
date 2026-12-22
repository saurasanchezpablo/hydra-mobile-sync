package gg.hydralauncher.mobile.core.network.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

@Serializable
data class RealDebridUserDto(
    /** "premium" or "free". */
    val type: String = "",
    val expiration: String? = null,
)

@Serializable
data class RealDebridAddedDto(val id: String = "")

@Serializable
data class RealDebridTorrentDto(
    val id: String = "",
    val hash: String = "",
    val status: String = "",
    /** From 0 to 100. */
    val progress: Float = 0f,
    /** Not in the list of torrents. */
    val files: List<RealDebridFileDto> = emptyList(),
    /** One for each selected file, or a single one to an archive of them all. */
    val links: List<String> = emptyList(),
)

@Serializable
data class RealDebridFileDto(val path: String = "", val bytes: Long = 0, val selected: Int = 0)

@Serializable
data class RealDebridLinkDto(val filename: String? = null, val filesize: Long = 0, val download: String = "")

@Serializable
data class RealDebridErrorDto(val error: String? = null, @SerialName("error_code") val code: Int? = null)

/** AllDebrid answers 200 to everything and says in here how it went. */
@Serializable
data class AllDebridReplyDto(val status: String = "", val data: JsonElement? = null, val error: AllDebridErrorDto? = null)

@Serializable
data class AllDebridErrorDto(val code: String = "")

@Serializable
data class AllDebridAccountDto(val user: AllDebridUserDto = AllDebridUserDto())

@Serializable
data class AllDebridUserDto(val isPremium: Boolean = false, val isTrial: Boolean = false, val premiumUntil: Long = 0)

@Serializable
data class AllDebridMagnetDto(
    val id: Long = 0,
    val hash: String? = null,
    val ready: Boolean = false,
    /** Below 4 it's on its way, 4 is ready, above that it failed. */
    val statusCode: Int = 0,
    val size: Long = 0,
    val downloaded: Long = 0,
    val files: List<AllDebridNodeDto> = emptyList(),
    val error: AllDebridErrorDto? = null,
)

/** A file, with [link] and [size], or a folder, with [children]. */
@Serializable
data class AllDebridNodeDto(
    @SerialName("n") val name: String = "",
    @SerialName("s") val size: Long? = null,
    @SerialName("l") val link: String? = null,
    @SerialName("e") val children: List<AllDebridNodeDto> = emptyList(),
)

@Serializable
data class AllDebridLinkDto(
    val link: String? = null,
    /** Set when the link takes a while to make; it's asked for again with this. */
    val delayed: Long? = null,
    /** Of a delayed link: 1 is on its way, 2 is ready, 3 failed. */
    val status: Int = 0,
)

/** Every answer of Premiumize's: [status] is "success" or "error", and each call fills in its own part. */
@Serializable
data class PremiumizeReplyDto(
    val status: String = "",
    val code: String? = null,
    val message: String? = null,
    /** Seconds since 1970. */
    @SerialName("premium_until") val premiumUntil: Double? = null,
    val content: List<PremiumizeFileDto> = emptyList(),
    val transfers: List<PremiumizeTransferDto> = emptyList(),
)

@Serializable
data class PremiumizeFileDto(val path: String = "", val size: Long = 0, val link: String? = null)

@Serializable
data class PremiumizeTransferDto(val src: String? = null, val status: String = "", val progress: Float? = null)

@Serializable
data class TorBoxReplyDto(val success: Boolean = false, val error: String? = null, val data: JsonElement? = null)

@Serializable
data class TorBoxUserDto(@SerialName("premium_expires_at") val premiumExpiresAt: String? = null)

@Serializable
data class TorBoxAddedDto(@SerialName("torrent_id") val id: Long? = null)

@Serializable
data class TorBoxTorrentDto(
    val id: Long = 0,
    val hash: String = "",
    @SerialName("download_state") val state: String? = null,
    @SerialName("download_finished") val finished: Boolean = false,
    @SerialName("download_present") val present: Boolean = false,
    /** From 0 to 1. */
    val progress: Float = 0f,
    val files: List<TorBoxFileDto> = emptyList(),
)

@Serializable
data class TorBoxFileDto(val id: Long = 0, val name: String = "", val size: Long = 0)
