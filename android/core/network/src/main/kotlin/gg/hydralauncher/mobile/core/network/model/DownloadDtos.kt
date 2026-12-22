package gg.hydralauncher.mobile.core.network.model

import kotlinx.serialization.Serializable

/** A source as the account keeps it. On the self-hosted server the id is a UUID of its own. */
@Serializable
data class ProfileDownloadSourceDto(
    val id: String = "",
    val url: String = "",
    val name: String? = null,
    val createdAt: String? = null,
)

/** A source as Hydra knows it, with the id the game endpoints take. */
@Serializable
data class DownloadSourceDto(
    val id: String = "",
    val url: String = "",
    val name: String? = null,
    val status: String? = null,
    val downloadCount: Int = 0,
)

@Serializable
data class DownloadSourceUrlDto(val url: String)

@Serializable
data class DownloadSourceUrlsDto(val urls: List<String>)

@Serializable
data class DownloadSourceIdsDto(val ids: List<String>)

@Serializable
data class DownloadOptionDto(
    val id: String = "",
    val title: String = "",
    val uris: List<String> = emptyList(),
    val fileSize: String? = null,
    val uploadDate: String? = null,
    val downloadSourceId: String? = null,
    val downloadSourceName: String? = null,
)
