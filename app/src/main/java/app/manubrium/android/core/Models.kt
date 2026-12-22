package app.manubrium.android.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

// What the Jellyfin server sends. Names are written in Kotlin style here and turned into the
// server's PascalCase by JellyfinJson. Every field has a default: servers differ in what they send.

const val TICKS_PER_SECOND = 10_000_000L
const val TICKS_PER_MS = 10_000L

@Serializable
data class ItemsPage(
    val items: List<Item> = emptyList(),
    val totalRecordCount: Int = 0,
    val startIndex: Int = 0,
)

@Serializable
data class Item(
    val id: String = "",
    val name: String = "",
    val originalTitle: String? = null,
    val sortName: String? = null,
    val type: String = "",
    val mediaType: String? = null,
    val collectionType: String? = null,
    val locationType: String? = null,
    val isFolder: Boolean = false,
    val parentId: String? = null,
    val playlistItemId: String? = null,
    val overview: String? = null,
    val taglines: List<String> = emptyList(),
    val genres: List<String> = emptyList(),
    val studios: List<NamedId> = emptyList(),
    val tags: List<String> = emptyList(),
    val people: List<Person> = emptyList(),
    val productionYear: Int? = null,
    val premiereDate: String? = null,
    val endDate: String? = null,
    val dateCreated: String? = null,
    val status: String? = null,
    val officialRating: String? = null,
    val communityRating: Double? = null,
    val criticRating: Double? = null,
    val runTimeTicks: Long? = null,
    val childCount: Int? = null,
    val recursiveItemCount: Int? = null,
    val indexNumber: Int? = null,
    val indexNumberEnd: Int? = null,
    val parentIndexNumber: Int? = null,
    val seriesId: String? = null,
    val seriesName: String? = null,
    val seasonId: String? = null,
    val seasonName: String? = null,
    val seriesPrimaryImageTag: String? = null,
    val imageTags: Map<String, String> = emptyMap(),
    val backdropImageTags: List<String> = emptyList(),
    val parentBackdropItemId: String? = null,
    val parentBackdropImageTags: List<String> = emptyList(),
    val parentLogoItemId: String? = null,
    val parentLogoImageTag: String? = null,
    val parentThumbItemId: String? = null,
    val parentThumbImageTag: String? = null,
    val imageBlurHashes: Map<String, Map<String, String>> = emptyMap(),
    val primaryImageAspectRatio: Double? = null,
    val userData: UserData? = null,
    val mediaSources: List<MediaSource> = emptyList(),
    val mediaStreams: List<MediaStream> = emptyList(),
    val mediaSourceCount: Int? = null,
    val chapters: List<Chapter> = emptyList(),
    /** media source id -> width -> sheet layout */
    val trickplay: Map<String, Map<String, TrickplayInfo>>? = null,
    val canDownload: Boolean? = null,
    val remoteTrailers: List<MediaUrl> = emptyList(),
    val localTrailerCount: Int? = null,
    val specialFeatureCount: Int? = null,
    val providerIds: Map<String, String?> = emptyMap(),
    /** Where a person was born. */
    val productionLocations: List<String> = emptyList(),
    val canDelete: Boolean? = null,
)

@Serializable
data class NamedId(val name: String = "", val id: String? = null)

@Serializable
data class MediaUrl(val url: String? = null, val name: String? = null)

@Serializable
data class Person(
    val id: String = "",
    val name: String = "",
    val role: String? = null,
    val type: String? = null,
    val primaryImageTag: String? = null,
    val imageBlurHashes: Map<String, Map<String, String>> = emptyMap(),
)

@Serializable
data class UserData(
    val playbackPositionTicks: Long = 0,
    val playedPercentage: Double? = null,
    val unplayedItemCount: Int? = null,
    val playCount: Int = 0,
    val isFavorite: Boolean = false,
    val played: Boolean = false,
    val lastPlayedDate: String? = null,
    val itemId: String? = null,
)

@Serializable
data class Chapter(val startPositionTicks: Long = 0, val name: String? = null, val imageTag: String? = null)

@Serializable
data class TrickplayInfo(
    val width: Int = 0,
    val height: Int = 0,
    val tileWidth: Int = 0,
    val tileHeight: Int = 0,
    val thumbnailCount: Int = 0,
    val interval: Int = 0,
    val bandwidth: Int = 0,
)

@Serializable
data class MediaSource(
    val id: String = "",
    val name: String? = null,
    val container: String? = null,
    val size: Long? = null,
    val bitrate: Long? = null,
    val runTimeTicks: Long? = null,
    val eTag: String? = null,
    val supportsDirectPlay: Boolean = false,
    val supportsDirectStream: Boolean = false,
    val supportsTranscoding: Boolean = false,
    val transcodingUrl: String? = null,
    val transcodingSubProtocol: String? = null,
    val transcodingContainer: String? = null,
    val liveStreamId: String? = null,
    val defaultAudioStreamIndex: Int? = null,
    val defaultSubtitleStreamIndex: Int? = null,
    val mediaStreams: List<MediaStream> = emptyList(),
    val mediaAttachments: List<MediaAttachment> = emptyList(),
)

@Serializable
data class MediaStream(
    val index: Int = 0,
    /** Video, Audio, Subtitle, Data, EmbeddedImage */
    val type: String = "",
    val codec: String? = null,
    val codecTag: String? = null,
    val language: String? = null,
    val title: String? = null,
    val displayTitle: String? = null,
    val profile: String? = null,
    val level: Double? = null,
    val width: Int? = null,
    val height: Int? = null,
    val bitRate: Long? = null,
    val bitDepth: Int? = null,
    val averageFrameRate: Float? = null,
    val realFrameRate: Float? = null,
    val videoRange: String? = null,
    val videoRangeType: String? = null,
    val channels: Int? = null,
    val channelLayout: String? = null,
    val sampleRate: Int? = null,
    val isDefault: Boolean = false,
    val isForced: Boolean = false,
    val isHearingImpaired: Boolean = false,
    val isExternal: Boolean = false,
    val isTextSubtitleStream: Boolean = false,
    /** Encode, Embed, External, Hls, Drop */
    val deliveryMethod: String? = null,
    val deliveryUrl: String? = null,
    val isExternalUrl: Boolean? = null,
) {
    val isAudio get() = type == "Audio"
    val isVideo get() = type == "Video"
    val isSubtitle get() = type == "Subtitle"
}

@Serializable
data class MediaAttachment(
    val index: Int = 0,
    val codec: String? = null,
    val fileName: String? = null,
    val mimeType: String? = null,
    val deliveryUrl: String? = null,
)

@Serializable
data class PlaybackInfo(
    val mediaSources: List<MediaSource> = emptyList(),
    val playSessionId: String? = null,
    val errorCode: String? = null,
)

@Serializable
data class MediaSegment(
    val id: String = "",
    val itemId: String? = null,
    /** Intro, Outro, Recap, Preview, Commercial, Unknown */
    val type: String = "",
    val startTicks: Long = 0,
    val endTicks: Long = 0,
)

@Serializable
data class PublicInfo(
    val id: String? = null,
    val serverName: String? = null,
    val version: String? = null,
    val startupWizardCompleted: Boolean? = null,
)

@Serializable
data class User(
    val id: String = "",
    val name: String = "",
    val primaryImageTag: String? = null,
    val hasPassword: Boolean = true,
    val policy: UserPolicy? = null,
)

@Serializable
data class UserPolicy(
    val isAdministrator: Boolean = false,
    val enableContentDownloading: Boolean = true,
    val enableMediaPlayback: Boolean = true,
    val enableVideoPlaybackTranscoding: Boolean = true,
    val enableAudioPlaybackTranscoding: Boolean = true,
    val enableSubtitleManagement: Boolean = false,
    val enableRemoteControlOfOtherUsers: Boolean = false,
    val enableSharedDeviceControl: Boolean = false,
    /** CreateAndJoinGroups, JoinGroups, None */
    val syncPlayAccess: String? = null,
) {
    /** Without the sound the server would quietly pass the original track through. */
    val mayConvert get() = enableVideoPlaybackTranscoding && enableAudioPlaybackTranscoding
}

@Serializable
data class AuthResult(val user: User = User(), val accessToken: String = "", val serverId: String? = null)

@Serializable
data class QuickConnectResult(val code: String = "", val secret: String = "", val authenticated: Boolean = false)

@Serializable
data class FilterChoices(
    val genres: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val officialRatings: List<String> = emptyList(),
    val years: List<Int> = emptyList(),
)

/** Another app signed in to the server, which this one may control. */
@Serializable
data class SessionInfo(
    val id: String = "",
    val userId: String? = null,
    val userName: String? = null,
    val client: String? = null,
    val deviceName: String? = null,
    val deviceId: String? = null,
    val applicationVersion: String? = null,
    val isActive: Boolean = false,
    val supportsRemoteControl: Boolean = false,
    val supportsMediaControl: Boolean = false,
    val playableMediaTypes: List<String> = emptyList(),
    val supportedCommands: List<String> = emptyList(),
    val nowPlayingItem: Item? = null,
    val playState: PlayState? = null,
    val transcodingInfo: JsonElement? = null,
)

@Serializable
data class PlayState(
    val positionTicks: Long? = null,
    val canSeek: Boolean = false,
    val isPaused: Boolean = false,
    val isMuted: Boolean = false,
    val volumeLevel: Int? = null,
    val audioStreamIndex: Int? = null,
    val subtitleStreamIndex: Int? = null,
    val playMethod: String? = null,
    val mediaSourceId: String? = null,
)

/** Sent to /Sessions/Playing, /Progress and /Stopped. */
@Serializable
data class PlaybackReport(
    val itemId: String,
    val mediaSourceId: String?,
    val playSessionId: String?,
    val positionTicks: Long,
    val isPaused: Boolean,
    val isMuted: Boolean,
    val volumeLevel: Int,
    val playMethod: String,
    val audioStreamIndex: Int? = null,
    val subtitleStreamIndex: Int? = null,
    val canSeek: Boolean = true,
)

@Serializable
data class RemoteSubtitle(
    val id: String = "",
    val name: String? = null,
    val providerName: String? = null,
    val threeLetterISOLanguageName: String? = null,
    val format: String? = null,
    val author: String? = null,
    val comment: String? = null,
    val communityRating: Double? = null,
    val downloadCount: Int? = null,
    val isHashMatch: Boolean? = null,
    val forced: Boolean? = null,
    val hearingImpaired: Boolean? = null,
)
