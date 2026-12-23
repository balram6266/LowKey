package com.lowkey.music.data.remote.youtube

import com.lowkey.music.domain.model.AlbumSummary
import com.lowkey.music.domain.model.ArtistProfile
import com.lowkey.music.domain.model.ArtistSummary
import com.lowkey.music.domain.model.EditorialSection
import com.lowkey.music.domain.model.PlaylistSummary
import com.lowkey.music.domain.model.SearchFilter
import com.lowkey.music.domain.model.SearchResults
import com.lowkey.music.domain.model.Track
import com.lowkey.music.domain.model.YtMusicAccount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class InnerTubeClient @Inject constructor(
    private val okHttpClient: OkHttpClient,
    private val json: Json
) {
    @Volatile
    private var cachedVisitorData: String? = null

    private data class ClientHealth(
        val consecutiveFailures: Int = 0,
        val cooldownUntilMs: Long = 0L,
        val lastLatencyMs: Long = 500L
    )

    private val clientHealthMap = ConcurrentHashMap<String, ClientHealth>()

    // Tight-timeout client sharing the main connection pool so a stalled /player endpoint never blocks playback for 25s
    private val playerOkHttpClient: OkHttpClient by lazy {
        okHttpClient.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(7, TimeUnit.SECONDS)
            .writeTimeout(5, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    fun reportClientSuccess(clientName: String?, latencyMs: Long = 0L) {
        if (clientName.isNullOrBlank() || PLAYER_CLIENTS.none { it.name == clientName }) return
        clientHealthMap[clientName] = ClientHealth(
            consecutiveFailures = 0,
            cooldownUntilMs = 0L,
            lastLatencyMs = if (latencyMs > 0L) latencyMs else 350L
        )
    }

    fun reportClientFailure(clientName: String?, isHardError: Boolean = false) {
        if (clientName.isNullOrBlank() || PLAYER_CLIENTS.none { it.name == clientName }) return
        val now = System.currentTimeMillis()
        clientHealthMap.compute(clientName) { _, prev ->
            val current = prev ?: ClientHealth()
            val failures = current.consecutiveFailures + 1
            val shouldCooldown = isHardError || failures >= 2
            val cooldownMs = when {
                isHardError -> 3 * 60_000L
                failures >= 4 -> 5 * 60_000L
                shouldCooldown -> 90_000L
                else -> current.cooldownUntilMs
            }
            current.copy(
                consecutiveFailures = failures,
                cooldownUntilMs = if (shouldCooldown) now + cooldownMs else current.cooldownUntilMs
            )
        }
    }

    fun resetClientHealth() {
        clientHealthMap.clear()
    }

    data class InnerTubeAudioFormat(
        val url: String,
        val mimeType: String,
        val bitrateKbps: Int,
        val sampleRateHz: Int,
        val isOpus: Boolean,
        val isM4a: Boolean
    )

    data class InnerTubeStreamBundle(
        val clientName: String,
        val userAgent: String,
        val formats: List<InnerTubeAudioFormat>
    )

    private data class PlayerClientSpec(
        val name: String,
        val version: String,
        val clientIdHeader: String,
        val userAgent: String,
        val deviceMake: String? = null,
        val deviceModel: String? = null,
        val osName: String = "Android",
        val osVersion: String = "14",
        val androidSdkVersion: Int? = 34,
        val host: String = "https://music.youtube.com",
        val sendCookie: Boolean = false
    )

    /**
     * Ultra-fast hedged InnerTube /player audio stream extraction:
     * - Prioritizes empirically fastest & highest-compatibility clients (IOS -> ANDROID -> ANDROID_VR 1.62 -> ANDROID_MUSIC -> VISIONOS)
     * - Automatically demotes clients experiencing timeouts/403s via cooldown
     * - Launches primary client immediately; if it fails fast or takes >500ms, hedges the next client in parallel
     */
    suspend fun fetchDirectAudioFormats(
        videoId: String,
        cookie: String?,
        excludedClients: Set<String> = emptySet()
    ): InnerTubeStreamBundle? = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val eligible = PLAYER_CLIENTS.filter { spec ->
            spec.name !in excludedClients && (!spec.sendCookie || !cookie.isNullOrBlank())
        }
        if (eligible.isEmpty()) return@withContext null

        val healthy = eligible.filter { spec ->
            (clientHealthMap[spec.name]?.cooldownUntilMs ?: 0L) <= now
        }.sortedWith(
            compareBy<PlayerClientSpec> {
                val basePriority = PLAYER_CLIENTS.indexOf(it)
                val lastLatency = clientHealthMap[it.name]?.lastLatencyMs ?: 350L
                if (lastLatency > 1_200L) basePriority + 10 else basePriority
            }
        )
        val cooling = eligible.filterNot { it in healthy }
        val ordered = healthy + cooling

        // Fast hedged attempt across top candidates
        val firstWave = ordered.take(2)
        val secondWave = ordered.drop(2)

        raceHedgedSpecs(videoId, cookie, firstWave, hedgeDelayMs = 500L)?.let {
            return@withContext it
        }

        if (secondWave.isNotEmpty()) {
            raceHedgedSpecs(videoId, cookie, secondWave, hedgeDelayMs = 400L)?.let {
                return@withContext it
            }
        }
        null
    }

    private data class CandidateOutcome(val bundle: InnerTubeStreamBundle?)

    private suspend fun raceHedgedSpecs(
        videoId: String,
        cookie: String?,
        specs: List<PlayerClientSpec>,
        hedgeDelayMs: Long
    ): InnerTubeStreamBundle? = coroutineScope {
        if (specs.isEmpty()) return@coroutineScope null
        if (specs.size == 1) {
            return@coroutineScope executeTimedPlayerRequest(videoId, specs.first(), cookie)
        }

        val results = Channel<CandidateOutcome>(capacity = specs.size)
        val jobs = mutableListOf<kotlinx.coroutines.Job>()

        fun launchSpec(spec: PlayerClientSpec) {
            jobs += launch(Dispatchers.IO) {
                val bundle = runCatching { executeTimedPlayerRequest(videoId, spec, cookie) }.getOrNull()
                results.trySend(CandidateOutcome(bundle))
            }
        }

        launchSpec(specs[0])
        var launchedCount = 1
        var completedCount = 0

        try {
            while (completedCount < specs.size) {
                val received = if (launchedCount < specs.size) {
                    val got = withTimeoutOrNull(hedgeDelayMs) { results.receive() }
                    if (got == null) {
                        // Timed out waiting for current candidate — hedge the next one in parallel
                        launchSpec(specs[launchedCount])
                        launchedCount++
                        continue
                    }
                    got
                } else {
                    results.receive()
                }
                completedCount++
                val outcome = received.bundle
                if (outcome != null && outcome.formats.isNotEmpty()) {
                    return@coroutineScope outcome
                }
                if (launchedCount < specs.size) {
                    launchSpec(specs[launchedCount])
                    launchedCount++
                }
            }
            null
        } finally {
            jobs.forEach { it.cancel() }
            results.close()
        }
    }

    private fun executeTimedPlayerRequest(
        videoId: String,
        spec: PlayerClientSpec,
        cookie: String?
    ): InnerTubeStreamBundle? {
        val startMs = System.currentTimeMillis()
        val result = requestPlayerFormats(videoId, spec, cookie)
        val elapsedMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
        if (result != null && result.formats.isNotEmpty()) {
            reportClientSuccess(spec.name, elapsedMs)
        }
        return result
    }

    private fun requestPlayerFormats(
        videoId: String,
        spec: PlayerClientSpec,
        cookie: String?
    ): InnerTubeStreamBundle? {
        val payload = buildJsonObject {
            putJsonObject("context") {
                putJsonObject("client") {
                    put("clientName", spec.name)
                    put("clientVersion", spec.version)
                    put("hl", "en")
                    put("gl", "IN")
                    put("osName", spec.osName)
                    put("osVersion", spec.osVersion)
                    spec.deviceMake?.let { put("deviceMake", it) }
                    spec.deviceModel?.let { put("deviceModel", it) }
                    spec.androidSdkVersion?.let { put("androidSdkVersion", it) }
                    cachedVisitorData?.let { put("visitorData", it) }
                }
            }
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
        }

        val mediaType = "application/json; charset=utf-8".toMediaType()
        val reqBuilder = Request.Builder()
            .url("${spec.host}/youtubei/v1/player?prettyPrint=false")
            .post(payload.toString().toRequestBody(mediaType))
            .addHeader("Content-Type", "application/json")
            .addHeader("User-Agent", spec.userAgent)
            .addHeader("X-YouTube-Client-Name", spec.clientIdHeader)
            .addHeader("X-YouTube-Client-Version", spec.version)
            .addHeader("Origin", spec.host)

        cachedVisitorData?.let { reqBuilder.addHeader("X-Goog-Visitor-Id", it) }
        if (spec.sendCookie && !cookie.isNullOrBlank()) {
            reqBuilder.addHeader("Cookie", cookie)
            computeSapisidAuthHeader(cookie)?.let { auth ->
                reqBuilder.addHeader("Authorization", auth)
                reqBuilder.addHeader("X-Goog-AuthUser", "0")
            }
        }

        val root = try {
            playerOkHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    if (resp.code == 403 || resp.code == 429 || resp.code >= 500) {
                        reportClientFailure(spec.name, isHardError = resp.code == 429)
                    }
                    return null
                }
                val raw = resp.body?.string() ?: return null
                json.parseToJsonElement(raw).jsonObject
            }
        } catch (t: Throwable) {
            reportClientFailure(spec.name, isHardError = false)
            return null
        }

        root["responseContext"]?.jsonObject
            ?.get("visitorData")?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.isNotBlank() }
            ?.let { cachedVisitorData = it }

        val playStatus = root["playabilityStatus"]?.jsonObject
            ?.get("status")?.jsonPrimitive?.contentOrNull.orEmpty()
        if (playStatus.equals("ERROR", ignoreCase = true) ||
            playStatus.equals("UNPLAYABLE", ignoreCase = true) ||
            playStatus.equals("LOGIN_REQUIRED", ignoreCase = true)
        ) {
            return null
        }

        val streamingData = root["streamingData"]?.jsonObject ?: return null
        val adaptive = streamingData["adaptiveFormats"]?.jsonArray.orEmpty()
        val formats = adaptive.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val url = obj["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val rawMime = obj["mimeType"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (!rawMime.startsWith("audio/", ignoreCase = true)) return@mapNotNull null

            val cleanMime = rawMime.substringBefore(";").trim().ifBlank { "audio/mp4" }
            val isOpus = rawMime.contains("opus", ignoreCase = true) || cleanMime.contains("webm", ignoreCase = true)
            val isM4a = cleanMime.contains("mp4", ignoreCase = true) || rawMime.contains("mp4a", ignoreCase = true)

            val avgBps = obj["averageBitrate"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0
            val bps = obj["bitrate"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0
            val chosenBps = if (avgBps > 0) avgBps else bps
            val kbps = if (chosenBps > 1000) (chosenBps / 1000).coerceAtLeast(32) else 160

            val sampleRate = obj["audioSampleRate"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
                ?: if (isOpus) 48_000 else 44_100

            InnerTubeAudioFormat(
                url = url,
                mimeType = cleanMime,
                bitrateKbps = kbps,
                sampleRateHz = sampleRate,
                isOpus = isOpus,
                isM4a = isM4a
            )
        }

        if (formats.isEmpty()) return null
        return InnerTubeStreamBundle(
            clientName = spec.name,
            userAgent = spec.userAgent,
            formats = formats
        )
    }

    suspend fun fetchHomeFeed(cookie: String?, maxContinuations: Int = 1): List<EditorialSection> = withContext(Dispatchers.IO) {
        val allSections = mutableListOf<EditorialSection>()
        val firstRoot = postInnerTube("browse", buildContextBody { put("browseId", "FEmusic_home") }, cookie)
            ?: return@withContext emptyList()
        allSections += parseBrowseSections(firstRoot)

        var continuation = extractContinuationToken(firstRoot)
        var page = 0
        while (!continuation.isNullOrBlank() && page < maxContinuations) {
            val contBody = buildContextBody {
                put("continuation", continuation)
            }
            val nextRoot = postInnerTube("browse", contBody, cookie) ?: break
            allSections += parseBrowseSections(nextRoot)
            continuation = extractContinuationToken(nextRoot)
            page++
        }
        allSections.distinctBy { it.title }
    }

    suspend fun fetchLibraryArtists(cookie: String): List<ArtistSummary> = withContext(Dispatchers.IO) {
        val artists = mutableListOf<ArtistSummary>()
        val browseIds = listOf("FEmusic_library_corpus_artists", "FEmusic_liked_artists")
        for (targetId in browseIds) {
            val root = postInnerTube("browse", buildContextBody { put("browseId", targetId) }, cookie) ?: continue
            walkJsonObjects(root) { obj ->
                obj["musicResponsiveListItemRenderer"]?.jsonObject?.let { row ->
                    val browseId = extractBrowseId(row)
                    if (!browseId.isNullOrBlank() && browseId.startsWith("UC")) {
                        val flexColumns = row["flexColumns"]?.jsonArray
                        val name = flexColumns?.getOrNull(0)?.jsonObject
                            ?.get("musicResponsiveListItemFlexColumnRenderer")?.jsonObject
                            ?.get("text")?.let(::extractRunsText).orEmpty()
                        val subs = flexColumns?.getOrNull(1)?.jsonObject
                            ?.get("musicResponsiveListItemFlexColumnRenderer")?.jsonObject
                            ?.get("text")?.let(::extractRunsText)
                        val thumb = upscaleYtThumb(extractBestThumbnail(row["thumbnail"]))
                        if (name.isNotBlank()) {
                            artists += ArtistSummary(
                                id = browseId,
                                name = name,
                                subscribers = subs?.takeIf { it.isNotBlank() },
                                artworkUrl = thumb
                            )
                        }
                    }
                }
                obj["musicTwoRowItemRenderer"]?.jsonObject?.let { twoRow ->
                    val browseId = extractBrowseId(twoRow)
                    if (!browseId.isNullOrBlank() && browseId.startsWith("UC")) {
                        val name = extractRunsText(twoRow["title"])
                        val subs = extractRunsText(twoRow["subtitle"])
                        val thumb = upscaleYtThumb(extractBestThumbnail(twoRow["thumbnailRenderer"]))
                        if (name.isNotBlank()) {
                            artists += ArtistSummary(
                                id = browseId,
                                name = name,
                                subscribers = subs.takeIf { it.isNotBlank() },
                                artworkUrl = thumb
                            )
                        }
                    }
                }
            }
        }
        artists.distinctBy { it.id }
    }

    suspend fun fetchTrendingCharts(cookie: String?): List<Track> = withContext(Dispatchers.IO) {
        val root = postInnerTube("browse", buildContextBody { put("browseId", "FEmusic_charts") }, cookie)
            ?: return@withContext emptyList()
        val sections = parseBrowseSections(root)
        val chartTracks = sections.flatMap { it.items }.distinctBy { it.id }
        if (chartTracks.isNotEmpty()) return@withContext chartTracks
        extractPlaylistTracksFromBrowse(root)
    }

    suspend fun fetchLikedSongs(cookie: String): List<Track> = withContext(Dispatchers.IO) {
        val primary = postInnerTube("browse", buildContextBody { put("browseId", "FEmusic_liked_videos") }, cookie)
        val tracks = primary?.let(::extractPlaylistTracksFromBrowse).orEmpty()
        if (tracks.isNotEmpty()) return@withContext tracks

        val fallback = postInnerTube("browse", buildContextBody { put("browseId", "VLLM") }, cookie)
        fallback?.let(::extractPlaylistTracksFromBrowse).orEmpty()
    }

    suspend fun fetchHistoryTracks(cookie: String): List<Track> = withContext(Dispatchers.IO) {
        val root = postInnerTube("browse", buildContextBody { put("browseId", "FEmusic_history") }, cookie)
            ?: return@withContext emptyList()
        extractPlaylistTracksFromBrowse(root)
    }

    suspend fun fetchLibraryPlaylists(cookie: String): List<PlaylistSummary> = withContext(Dispatchers.IO) {
        val items = mutableListOf<PlaylistSummary>()
        val browseIdsToQuery = listOf("FEmusic_liked_playlists", "FEmusic_library_landing")

        for (targetId in browseIdsToQuery) {
            val root = postInnerTube("browse", buildContextBody { put("browseId", targetId) }, cookie) ?: continue
            walkJsonObjects(root) { obj ->
                obj["musicTwoRowItemRenderer"]?.jsonObject?.let { twoRow ->
                    val browseId = extractBrowseId(twoRow)
                        ?: extractPlayPlaylistId(twoRow)?.let { if (it.startsWith("VL") || it.startsWith("PL")) it else "VL$it" }
                    if (isValidPlaylistBrowseId(browseId)) {
                        val title = extractRunsText(twoRow["title"])
                        val subtitle = extractRunsText(twoRow["subtitle"])
                        val thumb = upscaleYtThumb(extractBestThumbnail(twoRow["thumbnailRenderer"]))
                        if (title.isNotBlank()) {
                            items += PlaylistSummary(
                                id = browseId!!,
                                title = title,
                                subtitle = subtitle.ifBlank { "YouTube Music Playlist" },
                                artworkUrl = thumb,
                                isUserOwned = true
                            )
                        }
                    }
                }
                obj["musicResponsiveListItemRenderer"]?.jsonObject?.let { row ->
                    val browseId = extractBrowseId(row)
                    if (isValidPlaylistBrowseId(browseId)) {
                        val flexColumns = row["flexColumns"]?.jsonArray
                        val title = flexColumns?.getOrNull(0)?.jsonObject
                            ?.get("musicResponsiveListItemFlexColumnRenderer")?.jsonObject
                            ?.get("text")?.let(::extractRunsText).orEmpty()
                        val subtitle = flexColumns?.getOrNull(1)?.jsonObject
                            ?.get("musicResponsiveListItemFlexColumnRenderer")?.jsonObject
                            ?.get("text")?.let(::extractRunsText).orEmpty()
                        val thumb = upscaleYtThumb(extractBestThumbnail(row["thumbnail"]))
                        if (title.isNotBlank()) {
                            items += PlaylistSummary(
                                id = browseId!!,
                                title = title,
                                subtitle = subtitle.ifBlank { "YouTube Music Playlist" },
                                artworkUrl = thumb,
                                isUserOwned = true
                            )
                        }
                    }
                }
            }
        }
        items.distinctBy { it.id.removePrefix("VL") }
    }

    private fun isValidPlaylistBrowseId(browseId: String?): Boolean {
        if (browseId.isNullOrBlank()) return false
        if (browseId.startsWith("FEmusic_")) return false
        return browseId.startsWith("VL") ||
            browseId.startsWith("PL") ||
            browseId.startsWith("OLAK") ||
            browseId.startsWith("RDCLAK") ||
            browseId == "LM"
    }

    private fun extractBrowseId(obj: JsonObject): String? {
        obj["navigationEndpoint"]?.jsonObject
            ?.get("browseEndpoint")?.jsonObject
            ?.get("browseId")?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.isNotBlank() }?.let { return it }

        val titleRuns = obj["title"]?.jsonObject?.get("runs") as? JsonArray
        titleRuns?.firstOrNull()?.jsonObject
            ?.get("navigationEndpoint")?.jsonObject
            ?.get("browseEndpoint")?.jsonObject
            ?.get("browseId")?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.isNotBlank() }?.let { return it }

        val flexRuns = obj["flexColumns"]?.jsonArray
            ?.getOrNull(0)?.jsonObject
            ?.get("musicResponsiveListItemFlexColumnRenderer")?.jsonObject
            ?.get("text")?.jsonObject
            ?.get("runs") as? JsonArray
        flexRuns?.firstOrNull()?.jsonObject
            ?.get("navigationEndpoint")?.jsonObject
            ?.get("browseEndpoint")?.jsonObject
            ?.get("browseId")?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.isNotBlank() }?.let { return it }

        return null
    }

    private fun extractPlayPlaylistId(obj: JsonObject): String? {
        val overlayEp = obj["thumbnailOverlay"]?.jsonObject
            ?.get("musicItemThumbnailOverlayRenderer")?.jsonObject
            ?.get("content")?.jsonObject
            ?.get("musicPlayButtonRenderer")?.jsonObject
            ?.get("playNavigationEndpoint")?.jsonObject
        return overlayEp?.get("watchPlaylistEndpoint")?.jsonObject?.get("playlistId")?.jsonPrimitive?.contentOrNull
            ?: overlayEp?.get("watchEndpoint")?.jsonObject?.get("playlistId")?.jsonPrimitive?.contentOrNull
    }

    suspend fun fetchPlaylistTracks(browseId: String, cookie: String?): List<Track> = withContext(Dispatchers.IO) {
        val normalizedId = when {
            browseId == "LM" -> "FEmusic_liked_videos"
            browseId.startsWith("PL") || browseId.startsWith("OLAK") || browseId.startsWith("RDCLAK") -> "VL$browseId"
            else -> browseId
        }
        val body = buildContextBody {
            put("browseId", normalizedId)
        }
        val root = postInnerTube("browse", body, cookie) ?: return@withContext emptyList()
        extractPlaylistTracksFromBrowse(root)
    }

    suspend fun fetchAccountMenuInfo(cookie: String): YtMusicAccount? = withContext(Dispatchers.IO) {
        val body = buildContextBody { }
        val root = postInnerTube("account/account_menu", body, cookie) ?: return@withContext null
        var displayName: String? = null
        var email: String? = null
        var handle: String? = null
        var avatar: String? = null

        walkJsonObjects(root) { obj ->
            obj["activeAccountHeaderRenderer"]?.jsonObject?.let { header ->
                displayName = extractRunsText(header["accountName"]).takeIf { it.isNotBlank() } ?: displayName
                email = extractRunsText(header["email"]).takeIf { it.isNotBlank() } ?: email
                handle = extractRunsText(header["channelHandle"]).takeIf { it.isNotBlank() } ?: handle
                avatar = extractBestThumbnail(header["accountPhoto"]) ?: avatar
            }
            obj["accountItemRenderer"]?.jsonObject?.let { item ->
                if (item["isSelected"]?.jsonPrimitive?.contentOrNull == "true") {
                    displayName = extractRunsText(item["accountName"]).takeIf { it.isNotBlank() } ?: displayName
                    email = extractRunsText(item["accountByline"]).takeIf { it.contains("@") } ?: email
                    avatar = extractBestThumbnail(item["accountPhoto"]) ?: avatar
                }
            }
        }
        if (displayName == null && handle == null && email == null) return@withContext null
        YtMusicAccount(
            isConnected = true,
            displayName = displayName ?: email?.substringBefore("@") ?: "YouTube Music",
            email = email,
            handle = handle,
            avatarUrl = avatar,
            cookieHeader = cookie
        )
    }

    suspend fun fetchYtMusicLyrics(videoId: String, cookie: String?): String? = withContext(Dispatchers.IO) {
        val nextBody = buildContextBody {
            put("videoId", videoId)
        }
        val nextRoot = postInnerTube("next", nextBody, cookie) ?: return@withContext null
        var lyricsBrowseId: String? = null
        walkJsonObjects(nextRoot) { obj ->
            val title = extractRunsText(obj["title"])
            if (title.equals("Lyrics", ignoreCase = true)) {
                val browseId = obj["endpoint"]?.jsonObject
                    ?.get("browseEndpoint")?.jsonObject
                    ?.get("browseId")?.jsonPrimitive?.contentOrNull
                if (!browseId.isNullOrBlank()) {
                    lyricsBrowseId = browseId
                }
            }
        }
        val browseId = lyricsBrowseId ?: return@withContext null
        val lyricsBody = buildContextBody {
            put("browseId", browseId)
        }
        val lyricsRoot = postInnerTube("browse", lyricsBody, cookie) ?: return@withContext null
        var lyricsText: String? = null
        walkJsonObjects(lyricsRoot) { obj ->
            obj["musicDescriptionShelfRenderer"]?.jsonObject?.let { shelf ->
                val text = extractRunsText(shelf["description"])
                if (text.isNotBlank()) lyricsText = text
            }
        }
        lyricsText
    }

    /**
     * Calls InnerTube `next` with YouTube Music's Radio Mix playlist (`RDAMVM<videoId>` or `RD<videoId>`)
     * to fetch exact ML taste-matched Up Next tracks (same era, mood, genre, artist affinity).
     */
    suspend fun fetchUpNextRadio(
        videoId: String,
        cookie: String?,
        playlistPrefix: String = "RDAMVM"
    ): List<Track> = withContext(Dispatchers.IO) {
        val body = buildContextBody {
            put("videoId", videoId)
            put("playlistId", "$playlistPrefix$videoId")
            put("isAudioOnly", true)
        }
        val root = postInnerTube("next", body, cookie) ?: return@withContext emptyList()
        val tracks = mutableListOf<Track>()

        walkJsonObjects(root) { obj ->
            obj["playlistPanelVideoRenderer"]?.jsonObject?.let { renderer ->
                val itemVideoId = renderer["videoId"]?.jsonPrimitive?.contentOrNull
                val title = extractRunsText(renderer["title"])
                val byline = extractRunsText(renderer["longBylineText"]).ifBlank {
                    extractRunsText(renderer["shortBylineText"])
                }
                val durationStr = extractRunsText(renderer["lengthText"])
                val durationMs = if (durationStr.isNotBlank()) parseDurationMs(durationStr) else 0L
                val thumb = upscaleYtThumb(extractBestThumbnail(renderer["thumbnail"]))

                if (!itemVideoId.isNullOrBlank() && title.isNotBlank()) {
                    val artist = byline.split("•").firstOrNull()?.trim().orEmpty().ifBlank { "YouTube Music" }
                    val album = byline.split("•").getOrNull(1)?.trim()
                    val bylineRuns = renderer["longBylineText"]?.jsonObject?.get("runs")?.jsonArray
                        ?: renderer["shortBylineText"]?.jsonObject?.get("runs")?.jsonArray
                    tracks += Track(
                        id = itemVideoId,
                        title = title,
                        artist = artist,
                        artistId = extractArtistBrowseId(bylineRuns),
                        album = album,
                        durationMs = durationMs,
                        artworkUrl = thumb
                    )
                }
            }
        }
        tracks.distinctBy { it.id }.filterNot { it.id == videoId }
    }

    suspend fun fetchSearchSuggestions(query: String, cookie: String?): List<String> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        val body = buildContextBody {
            put("input", query)
        }
        val root = postInnerTube("music/get_search_suggestions", body, cookie) ?: return@withContext emptyList()
        val suggestions = mutableListOf<String>()
        walkJsonObjects(root) { obj ->
            obj["searchSuggestionRenderer"]?.jsonObject?.let { renderer ->
                val text = extractRunsText(renderer["suggestion"])
                if (text.isNotBlank()) suggestions += text
            }
        }
        suggestions.distinct().take(8)
    }

    suspend fun search(query: String, filter: SearchFilter, cookie: String?): SearchResults = withContext(Dispatchers.IO) {
        val params = when (filter) {
            SearchFilter.ALL -> null
            SearchFilter.SONGS -> "EgWKAQIIAWoMEAMQBBAJEAoQBRAV"
            SearchFilter.VIDEOS -> "EgWKAQIQAWoMEAMQBBAJEAoQBRAV"
            SearchFilter.ALBUMS -> "EgWKAQIYAWoMEAMQBBAJEAoQBRAV"
            SearchFilter.ARTISTS -> "EgWKAQIgAWoMEAMQBBAJEAoQBRAV"
            SearchFilter.PLAYLISTS -> "EgWKAQIoAWoMEAMQBBAJEAoQBRAV"
        }
        val body = buildContextBody {
            put("query", query)
            if (params != null) put("params", params)
        }
        val root = postInnerTube("search", body, cookie) ?: return@withContext SearchResults(query = query)

        val tracks = mutableListOf<Track>()
        val albums = mutableListOf<AlbumSummary>()
        val artists = mutableListOf<ArtistSummary>()
        val playlists = mutableListOf<PlaylistSummary>()

        walkJsonObjects(root) { obj ->
            obj["musicResponsiveListItemRenderer"]?.jsonObject?.let { renderer ->
                val nav = renderer["navigationEndpoint"]?.jsonObject
                val watchVideoId = nav?.get("watchEndpoint")?.jsonObject?.get("videoId")?.jsonPrimitive?.contentOrNull
                val browseEndpoint = nav?.get("browseEndpoint")?.jsonObject
                val browseId = browseEndpoint?.get("browseId")?.jsonPrimitive?.contentOrNull
                val pageType = browseEndpoint
                    ?.get("browseEndpointContextSupportedConfigs")?.jsonObject
                    ?.get("browseEndpointContextMusicConfig")?.jsonObject
                    ?.get("pageType")?.jsonPrimitive?.contentOrNull

                val flexColumns = renderer["flexColumns"]?.jsonArray
                val col0 = flexColumns?.getOrNull(0)?.jsonObject
                    ?.get("musicResponsiveListItemFlexColumnRenderer")?.jsonObject
                    ?.get("text")?.let(::extractRunsText).orEmpty()
                val col1 = flexColumns?.getOrNull(1)?.jsonObject
                    ?.get("musicResponsiveListItemFlexColumnRenderer")?.jsonObject
                    ?.get("text")?.let(::extractRunsText).orEmpty()
                val thumb = extractBestThumbnail(renderer["thumbnail"])

                val videoId = watchVideoId ?: extractOverlayVideoId(renderer)

                when {
                    !videoId.isNullOrBlank() -> {
                        val parsed = parseArtistAlbumDuration(col1)
                        val col1Runs = flexColumns?.getOrNull(1)?.jsonObject
                            ?.get("musicResponsiveListItemFlexColumnRenderer")?.jsonObject
                            ?.get("text")?.jsonObject?.get("runs")?.jsonArray
                        val artistId = extractArtistBrowseId(col1Runs)
                        tracks += Track(
                            id = videoId,
                            title = col0.ifBlank { "Unknown" },
                            artist = parsed.first,
                            artistId = artistId,
                            album = parsed.second,
                            durationMs = parsed.third,
                            artworkUrl = upscaleYtThumb(thumb),
                            isVideo = filter == SearchFilter.VIDEOS
                        )
                    }
                    pageType == "MUSIC_PAGE_TYPE_ALBUM" && !browseId.isNullOrBlank() -> {
                        albums += AlbumSummary(
                            id = browseId,
                            title = col0,
                            artist = col1.substringAfter("•").trim().ifBlank { col1 },
                            artworkUrl = upscaleYtThumb(thumb)
                        )
                    }
                    pageType == "MUSIC_PAGE_TYPE_ARTIST" && !browseId.isNullOrBlank() -> {
                        artists += ArtistSummary(
                            id = browseId,
                            name = col0,
                            subscribers = col1,
                            artworkUrl = upscaleYtThumb(thumb)
                        )
                    }
                    (pageType == "MUSIC_PAGE_TYPE_PLAYLIST" || browseId?.startsWith("VL") == true || browseId?.startsWith("PL") == true) && !browseId.isNullOrBlank() -> {
                        playlists += PlaylistSummary(
                            id = browseId,
                            title = col0,
                            subtitle = col1,
                            artworkUrl = upscaleYtThumb(thumb),
                            isUserOwned = false
                        )
                    }
                }
            }
        }

        SearchResults(
            query = query,
            tracks = tracks.distinctBy { it.id },
            albums = albums.distinctBy { it.id },
            artists = artists.distinctBy { it.id },
            playlists = playlists.distinctBy { it.id }
        )
    }

    data class MoodGenreEndpoint(
        val title: String,
        val browseId: String,
        val params: String?
    )

    suspend fun fetchMoodsAndGenresDirectory(cookie: String?): List<MoodGenreEndpoint> = withContext(Dispatchers.IO) {
        val root = postInnerTube("browse", buildContextBody { put("browseId", "FEmusic_moods_and_genres") }, cookie)
            ?: return@withContext emptyList()
        val endpoints = mutableListOf<MoodGenreEndpoint>()
        walkJsonObjects(root) { obj ->
            obj["musicNavigationButtonRenderer"]?.jsonObject?.let { btn ->
                val title = extractRunsText(btn["buttonText"])
                val browse = btn["clickCommand"]?.jsonObject?.get("browseEndpoint")?.jsonObject
                val browseId = browse?.get("browseId")?.jsonPrimitive?.contentOrNull
                val params = browse?.get("params")?.jsonPrimitive?.contentOrNull
                if (title.isNotBlank() && !browseId.isNullOrBlank()) {
                    endpoints += MoodGenreEndpoint(title = title, browseId = browseId, params = params)
                }
            }
        }
        endpoints.distinctBy { "${it.browseId}|${it.params}" }
    }

    suspend fun fetchMoodOrGenreCategory(
        browseId: String,
        params: String?,
        cookie: String?
    ): SearchResults = withContext(Dispatchers.IO) {
        val body = buildContextBody {
            put("browseId", browseId)
            if (!params.isNullOrBlank()) put("params", params)
        }
        val root = postInnerTube("browse", body, cookie) ?: return@withContext SearchResults()
        val sections = parseBrowseSections(root)
        val sectionTracks = sections.flatMap { it.items }
        val sectionPlaylists = sections.flatMap { it.playlists }
        val browseTracks = extractPlaylistTracksFromBrowse(root)
        val allTracks = (sectionTracks + browseTracks).distinctBy { it.id }
        SearchResults(
            query = browseId,
            tracks = allTracks,
            playlists = sectionPlaylists.distinctBy { it.id }
        )
    }

    private fun parseBrowseSections(root: JsonObject): List<EditorialSection> {
        val sections = mutableListOf<EditorialSection>()
        walkJsonObjects(root) { obj ->
            val carousel = obj["musicCarouselShelfRenderer"]?.jsonObject
                ?: obj["musicImmersiveCarouselShelfRenderer"]?.jsonObject
            if (carousel != null) {
                val title = extractRunsText(
                    carousel["header"]?.jsonObject
                        ?.get("musicCarouselShelfBasicHeaderRenderer")?.jsonObject
                        ?.get("title")
                ).ifBlank { "Quick Picks" }

                val subtitle = extractRunsText(
                    carousel["header"]?.jsonObject
                        ?.get("musicCarouselShelfBasicHeaderRenderer")?.jsonObject
                        ?.get("strapline")
                ).takeIf { it.isNotBlank() }

                val tracks = mutableListOf<Track>()
                val playlists = mutableListOf<PlaylistSummary>()

                carousel["contents"]?.jsonArray?.forEach { entry ->
                    val entryObj = entry.jsonObject
                    entryObj["musicResponsiveListItemRenderer"]?.jsonObject?.let { item ->
                        parseTrackFromResponsiveItem(item)?.let { tracks += it }
                    }
                    entryObj["musicTwoRowItemRenderer"]?.jsonObject?.let { twoRow ->
                        val videoId = twoRow["navigationEndpoint"]?.jsonObject
                            ?.get("watchEndpoint")?.jsonObject
                            ?.get("videoId")?.jsonPrimitive?.contentOrNull
                        val browseId = twoRow["navigationEndpoint"]?.jsonObject
                            ?.get("browseEndpoint")?.jsonObject
                            ?.get("browseId")?.jsonPrimitive?.contentOrNull
                        val itemTitle = extractRunsText(twoRow["title"])
                        val itemSub = extractRunsText(twoRow["subtitle"])
                        val thumb = upscaleYtThumb(extractBestThumbnail(twoRow["thumbnailRenderer"]))

                        if (!videoId.isNullOrBlank()) {
                            val subRuns = twoRow["subtitle"]?.jsonObject?.get("runs")?.jsonArray
                            tracks += Track(
                                id = videoId,
                                title = itemTitle,
                                artist = itemSub.substringBefore("•").trim().ifBlank { "YouTube Music" },
                                artistId = extractArtistBrowseId(subRuns),
                                artworkUrl = thumb
                            )
                        } else if (!browseId.isNullOrBlank()) {
                            playlists += PlaylistSummary(
                                id = browseId,
                                title = itemTitle,
                                subtitle = itemSub,
                                artworkUrl = thumb
                            )
                        }
                    }
                }

                if (tracks.isNotEmpty() || playlists.isNotEmpty()) {
                    sections += EditorialSection(
                        id = "${title}_${sections.size}",
                        title = title,
                        subtitle = subtitle,
                        items = tracks.distinctBy { it.id },
                        playlists = playlists.distinctBy { it.id }
                    )
                }
            }
        }
        return sections
    }

    private fun extractContinuationToken(root: JsonObject): String? {
        var token: String? = null
        walkJsonObjects(root) { obj ->
            if (token != null) return@walkJsonObjects
            obj["nextContinuationData"]?.jsonObject
                ?.get("continuation")?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.isNotBlank() }
                ?.let { token = it }
            if (token == null) {
                obj["continuationEndpoint"]?.jsonObject
                    ?.get("continuationCommand")?.jsonObject
                    ?.get("token")?.jsonPrimitive?.contentOrNull
                    ?.takeIf { it.isNotBlank() }
                    ?.let { token = it }
            }
        }
        return token
    }

    private fun extractPlaylistTracksFromBrowse(root: JsonObject): List<Track> {
        val tracks = mutableListOf<Track>()
        walkJsonObjects(root) { obj ->
            obj["musicResponsiveListItemRenderer"]?.jsonObject?.let { renderer ->
                parseTrackFromResponsiveItem(renderer)?.let { tracks += it }
            }
        }
        return tracks.distinctBy { it.id }
    }

    private fun parseTrackFromResponsiveItem(renderer: JsonObject): Track? {
        val flexColumns = renderer["flexColumns"]?.jsonArray ?: return null
        val col0NavVideoId = flexColumns.getOrNull(0)?.jsonObject
            ?.get("musicResponsiveListItemFlexColumnRenderer")?.jsonObject
            ?.get("text")?.jsonObject
            ?.get("runs")?.jsonArray
            ?.firstOrNull()?.jsonObject
            ?.get("navigationEndpoint")?.jsonObject
            ?.get("watchEndpoint")?.jsonObject
            ?.get("videoId")?.jsonPrimitive?.contentOrNull

        val videoId = renderer["playlistItemData"]?.jsonObject?.get("videoId")?.jsonPrimitive?.contentOrNull
            ?: renderer["navigationEndpoint"]?.jsonObject?.get("watchEndpoint")?.jsonObject?.get("videoId")?.jsonPrimitive?.contentOrNull
            ?: col0NavVideoId
            ?: extractOverlayVideoId(renderer)
            ?: return null

        val title = flexColumns.getOrNull(0)?.jsonObject
            ?.get("musicResponsiveListItemFlexColumnRenderer")?.jsonObject
            ?.get("text")?.let(::extractRunsText).orEmpty()
        if (title.isBlank()) return null

        val meta = flexColumns.getOrNull(1)?.jsonObject
            ?.get("musicResponsiveListItemFlexColumnRenderer")?.jsonObject
            ?.get("text")?.let(::extractRunsText).orEmpty()
        val metaRuns = flexColumns.getOrNull(1)?.jsonObject
            ?.get("musicResponsiveListItemFlexColumnRenderer")?.jsonObject
            ?.get("text")?.jsonObject?.get("runs")?.jsonArray

        val parsed = parseArtistAlbumDuration(meta)
        val thumb = upscaleYtThumb(extractBestThumbnail(renderer["thumbnail"]))

        return Track(
            id = videoId,
            title = title,
            artist = parsed.first,
            artistId = extractArtistBrowseId(metaRuns),
            album = parsed.second,
            durationMs = parsed.third,
            artworkUrl = thumb
        )
    }

    private fun extractArtistBrowseId(runs: JsonArray?): String? {
        runs ?: return null
        for (run in runs) {
            val browse = (run as? JsonObject)?.get("navigationEndpoint")?.jsonObject
                ?.get("browseEndpoint")?.jsonObject ?: continue
            val id = browse["browseId"]?.jsonPrimitive?.contentOrNull ?: continue
            val pageType = browse["browseEndpointContextSupportedConfigs"]?.jsonObject
                ?.get("browseEndpointContextMusicConfig")?.jsonObject
                ?.get("pageType")?.jsonPrimitive?.contentOrNull
            if (pageType == "MUSIC_PAGE_TYPE_ARTIST" || id.startsWith("UC")) {
                return id
            }
        }
        return null
    }

    suspend fun fetchArtistProfile(
        artistId: String?,
        artistName: String,
        cookie: String?
    ): ArtistProfile = withContext(Dispatchers.IO) {
        val primaryName = artistName
            .split(",", "&", "•", "feat.", "ft.")
            .firstOrNull()?.trim()
            .orEmpty()
            .ifBlank { artistName.trim() }

        var resolvedId = artistId?.takeIf { it.isNotBlank() }
        var resolvedName = primaryName
        var resolvedArtwork: String? = null
        var motionArtworkUrl: String? = null
        var subscribers: String? = null
        var monthlyListeners: String? = null
        var description: String? = null

        if (resolvedId == null) {
            val artistSearch = runCatching { search(primaryName, SearchFilter.ARTISTS, cookie) }.getOrNull()
            val match = artistSearch?.artists?.firstOrNull {
                it.name.equals(primaryName, ignoreCase = true)
            } ?: artistSearch?.artists?.firstOrNull()
            if (match != null) {
                resolvedId = match.id
                resolvedName = match.name.ifBlank { primaryName }
                resolvedArtwork = match.artworkUrl
                subscribers = match.subscribers
            }
        }

        val songs = mutableListOf<Track>()
        val albums = mutableListOf<AlbumSummary>()
        val singles = mutableListOf<AlbumSummary>()
        val similarArtists = mutableListOf<ArtistSummary>()
        var allSongsBrowseId: String? = null

        if (!resolvedId.isNullOrBlank()) {
            val root = postInnerTube("browse", buildContextBody { put("browseId", resolvedId) }, cookie)
            if (root != null) {
                walkJsonObjects(root) { obj ->
                    val header = obj["musicImmersiveHeaderRenderer"]?.jsonObject
                        ?: obj["musicVisualHeaderRenderer"]?.jsonObject
                        ?: obj["musicDetailHeaderRenderer"]?.jsonObject
                    if (header != null) {
                        val headerTitle = extractRunsText(header["title"])
                        if (headerTitle.isNotBlank()) resolvedName = headerTitle
                        val thumb = upscaleYtThumb(extractBestThumbnail(header["thumbnail"]))
                            ?: upscaleYtThumb(extractBestThumbnail(header["foregroundThumbnail"]))
                        if (!thumb.isNullOrBlank()) resolvedArtwork = thumb

                        val motionThumb = upscaleYtThumb(
                            extractBestThumbnail(
                                header["animatedThumbnail"]?.jsonObject
                                    ?: header["movingThumbnail"]?.jsonObject
                                    ?: header["backgroundThumbnail"]?.jsonObject
                            )
                        )
                        if (!motionThumb.isNullOrBlank() && motionThumb != resolvedArtwork) {
                            motionArtworkUrl = motionThumb
                        }

                        val subText = extractRunsText(
                            header["subscriptionButton"]?.jsonObject
                                ?.get("subscribeButtonRenderer")?.jsonObject
                                ?.get("subscriberCountText")
                        )
                        if (subText.isNotBlank()) subscribers = subText
                        val monthlyText = extractRunsText(header["monthlyListenerCount"])
                        if (monthlyText.isNotBlank()) monthlyListeners = monthlyText
                        val descText = extractRunsText(header["description"])
                        if (descText.isNotBlank()) description = descText
                    }

                    obj["musicShelfRenderer"]?.jsonObject?.let { shelf ->
                        val shelfTitle = extractRunsText(shelf["title"])
                        if (shelfTitle.contains("Song", ignoreCase = true) || songs.isEmpty()) {
                            shelf["contents"]?.jsonArray?.forEach { entry ->
                                val item = entry.jsonObject["musicResponsiveListItemRenderer"]?.jsonObject
                                if (item != null) {
                                    parseTrackFromResponsiveItem(item)?.let { t ->
                                        songs += if (t.artistId == null) t.copy(artistId = resolvedId) else t
                                    }
                                }
                            }
                            val moreBrowse = shelf["bottomEndpoint"]?.jsonObject
                                ?.get("browseEndpoint")?.jsonObject
                                ?.get("browseId")?.jsonPrimitive?.contentOrNull
                            if (!moreBrowse.isNullOrBlank()) {
                                allSongsBrowseId = moreBrowse
                            }
                        }
                    }

                    obj["musicCarouselShelfRenderer"]?.jsonObject?.let { carousel ->
                        val shelfTitle = extractRunsText(
                            carousel["header"]?.jsonObject
                                ?.get("musicCarouselShelfBasicHeaderRenderer")?.jsonObject
                                ?.get("title")
                        )
                        val isSimilarShelf = shelfTitle.contains("Fans might", ignoreCase = true) ||
                            shelfTitle.contains("Similar", ignoreCase = true) ||
                            shelfTitle.contains("Related", ignoreCase = true)
                        if (isSimilarShelf) {
                            carousel["contents"]?.jsonArray?.forEach { entry ->
                                entry.jsonObject["musicTwoRowItemRenderer"]?.jsonObject?.let { twoRow ->
                                    val bId = twoRow["navigationEndpoint"]?.jsonObject
                                        ?.get("browseEndpoint")?.jsonObject
                                        ?.get("browseId")?.jsonPrimitive?.contentOrNull
                                    val name = extractRunsText(twoRow["title"])
                                    val sub = extractRunsText(twoRow["subtitle"])
                                    val thumb = upscaleYtThumb(extractBestThumbnail(twoRow["thumbnailRenderer"]))
                                    if (!bId.isNullOrBlank() && name.isNotBlank()) {
                                        similarArtists += ArtistSummary(
                                            id = bId,
                                            name = name,
                                            subscribers = sub.takeIf { it.isNotBlank() },
                                            artworkUrl = thumb
                                        )
                                    }
                                }
                            }
                        } else {
                            val targetList = when {
                                shelfTitle.contains("Single", ignoreCase = true) -> singles
                                shelfTitle.contains("Album", ignoreCase = true) -> albums
                                else -> null
                            }
                            if (targetList != null) {
                                carousel["contents"]?.jsonArray?.forEach { entry ->
                                    entry.jsonObject["musicTwoRowItemRenderer"]?.jsonObject?.let { twoRow ->
                                        val bId = twoRow["navigationEndpoint"]?.jsonObject
                                            ?.get("browseEndpoint")?.jsonObject
                                            ?.get("browseId")?.jsonPrimitive?.contentOrNull
                                        val title = extractRunsText(twoRow["title"])
                                        val sub = extractRunsText(twoRow["subtitle"])
                                        val thumb = upscaleYtThumb(extractBestThumbnail(twoRow["thumbnailRenderer"]))
                                        if (!bId.isNullOrBlank() && title.isNotBlank()) {
                                            targetList += AlbumSummary(
                                                id = bId,
                                                title = title,
                                                artist = resolvedName,
                                                year = sub.takeIf { it.isNotBlank() },
                                                artworkUrl = thumb
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (!allSongsBrowseId.isNullOrBlank()) {
            val allSongs = runCatching { fetchPlaylistTracks(allSongsBrowseId!!, cookie) }.getOrDefault(emptyList())
            allSongs.forEach { t ->
                songs += if (t.artistId == null && resolvedId != null) t.copy(artistId = resolvedId) else t
            }
        }

        // Supplement with song search so the user sees a complete catalog for the artist
        if (songs.size < 20) {
            val searchMatches = runCatching { search("$resolvedName songs", SearchFilter.SONGS, cookie).tracks }
                .getOrDefault(emptyList())
                .filter { track ->
                    track.artist.contains(resolvedName, ignoreCase = true) ||
                        resolvedName.contains(track.artist.substringBefore(",").trim(), ignoreCase = true)
                }
            searchMatches.forEach { t ->
                songs += if (t.artistId == null && resolvedId != null) t.copy(artistId = resolvedId) else t
            }
        }

        val albumYearLookup = (albums + singles).associate { rel ->
            rel.title.lowercase() to Regex("""(19|20)\d{2}""").find(rel.year.orEmpty())?.value?.toIntOrNull()
        }
        val inferredArtistGenres = inferGenres(
            text = listOfNotNull(resolvedName, description, songs.joinToString(" ") { "${it.title} ${it.album.orEmpty()}" }).joinToString(" ")
        )
        val primaryGenre = inferredArtistGenres.firstOrNull() ?: "Pop"
        val dedupedSongs = songs.distinctBy { it.id }.map { track ->
            val trackGenres = inferGenres("${track.title} ${track.album.orEmpty()} ${track.artist}")
            val resolvedGenre = track.genre ?: trackGenres.firstOrNull() ?: primaryGenre
            val resolvedYear = track.releaseYear ?: track.album?.let { albumYearLookup[it.lowercase()] }
            track.copy(genre = resolvedGenre, releaseYear = resolvedYear)
        }
        val finalArtwork = resolvedArtwork ?: dedupedSongs.firstOrNull()?.artworkUrl
        val originSnippet = extractOriginSnippet(description, albums + singles)

        ArtistProfile(
            id = resolvedId ?: "name:${resolvedName.lowercase()}",
            name = resolvedName,
            artworkUrl = finalArtwork,
            motionArtworkUrl = motionArtworkUrl,
            subscribers = subscribers,
            monthlyListeners = monthlyListeners ?: subscribers,
            description = description,
            originInfo = originSnippet,
            genres = inferredArtistGenres,
            songs = dedupedSongs,
            albums = albums.distinctBy { it.id },
            singles = singles.distinctBy { it.id },
            similarArtists = similarArtists.distinctBy { it.id }
        )
    }

    private fun extractOriginSnippet(description: String?, releases: List<AlbumSummary>): String? {
        val years = releases.mapNotNull { Regex("""(19|20)\d{2}""").find(it.year.orEmpty())?.value?.toIntOrNull() }
        val activeRange = if (years.isNotEmpty()) {
            val minY = years.min()
            val maxY = years.max()
            if (minY == maxY) "Active $minY" else "Active $minY – $maxY"
        } else null

        val originMatch = description?.let {
            Regex("""(?:born in|from|formed in|based in)\s+([A-Z][A-Za-z\s,]{2,36})""")
                .find(it)?.groupValues?.getOrNull(1)?.trim()?.trimEnd('.', ',')
        }
        return listOfNotNull(originMatch, activeRange).takeIf { it.isNotEmpty() }?.joinToString(" • ")
    }

    private fun extractOverlayVideoId(renderer: JsonObject): String? {
        return renderer["overlay"]?.jsonObject
            ?.get("musicItemThumbnailOverlayRenderer")?.jsonObject
            ?.get("content")?.jsonObject
            ?.get("musicPlayButtonRenderer")?.jsonObject
            ?.get("playNavigationEndpoint")?.jsonObject
            ?.get("watchEndpoint")?.jsonObject
            ?.get("videoId")?.jsonPrimitive?.contentOrNull
    }

    private fun parseArtistAlbumDuration(meta: String): Triple<String, String?, Long> {
        val parts = meta.split("•").map { it.trim() }.filter { it.isNotBlank() }
        val filtered = parts.filterNot {
            it.equals("Song", ignoreCase = true) ||
                it.equals("Video", ignoreCase = true) ||
                it.contains("plays", ignoreCase = true) ||
                it.contains("views", ignoreCase = true)
        }
        val durationPart = filtered.lastOrNull { it.matches(Regex("""\d{1,2}:\d{2}(:\d{2})?""")) }
        val durationMs = durationPart?.let(::parseDurationMs) ?: 0L
        val nonDuration = filtered.filterNot { it == durationPart }
        val artist = nonDuration.firstOrNull().orEmpty().ifBlank { "YouTube Music" }
        val album = nonDuration.getOrNull(1)
        return Triple(artist, album, durationMs)
    }

    private fun parseDurationMs(text: String): Long {
        val segments = text.split(":").mapNotNull { it.toLongOrNull() }
        return when (segments.size) {
            2 -> (segments[0] * 60L + segments[1]) * 1_000L
            3 -> (segments[0] * 3600L + segments[1] * 60L + segments[2]) * 1_000L
            else -> 0L
        }
    }

    private fun extractRunsText(element: JsonElement?): String {
        val obj = element as? JsonObject ?: return ""
        obj["simpleText"]?.jsonPrimitive?.contentOrNull?.let { return it }
        val runs = obj["runs"] as? JsonArray ?: return ""
        return runs.mapNotNull { (it as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull }
            .joinToString("")
            .trim()
    }

    private fun extractBestThumbnail(element: JsonElement?): String? {
        var bestUrl: String? = null
        var bestWidth = -1
        if (element == null) return null
        walkJsonObjects(element) { obj ->
            val thumbs = obj["thumbnails"] as? JsonArray
            thumbs?.forEach { item ->
                val thumbObj = item as? JsonObject ?: return@forEach
                val url = thumbObj["url"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                val width = thumbObj["width"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0
                if (width >= bestWidth) {
                    bestWidth = width
                    bestUrl = url
                }
            }
        }
        return bestUrl
    }

    private fun upscaleYtThumb(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return url
            .replace(Regex("""=w\d+-h\d+[^&\s]*"""), "=w1440-h1440-l95-rj")
            .replace(Regex("""=s\d+[^&\s]*"""), "=s1440")
            .replace("/mqdefault.jpg", "/sddefault.jpg")
            .replace("/hqdefault.jpg", "/sddefault.jpg")
    }

    private fun walkJsonObjects(element: JsonElement, visitor: (JsonObject) -> Unit) {
        when (element) {
            is JsonObject -> {
                visitor(element)
                element.values.forEach { child -> walkJsonObjects(child, visitor) }
            }
            is JsonArray -> element.forEach { child -> walkJsonObjects(child, visitor) }
            is JsonPrimitive -> Unit
        }
    }

    private fun buildContextBody(
        block: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit
    ): JsonObject = buildJsonObject {
        putJsonObject("context") {
            putJsonObject("client") {
                put("clientName", "WEB_REMIX")
                put("clientVersion", "1.20250514.01.00")
                put("hl", "en")
                put("gl", "IN")
            }
        }
        block()
    }

    private fun postInnerTube(endpoint: String, payload: JsonObject, cookie: String?): JsonObject? {
        val mediaType = "application/json; charset=utf-8".toMediaType()
        val requestBuilder = Request.Builder()
            .url("https://music.youtube.com/youtubei/v1/$endpoint?prettyPrint=false")
            .post(payload.toString().toRequestBody(mediaType))
            .addHeader("Content-Type", "application/json")
            .addHeader("User-Agent", DESKTOP_UA)
            .addHeader("Origin", ORIGIN)
            .addHeader("Referer", "$ORIGIN/")
            .addHeader("X-Origin", ORIGIN)
            .addHeader("X-YouTube-Client-Name", "67")
            .addHeader("X-YouTube-Client-Version", "1.20250514.01.00")

        cachedVisitorData?.let { visitor ->
            requestBuilder.addHeader("X-Goog-Visitor-Id", visitor)
        }

        if (!cookie.isNullOrBlank()) {
            requestBuilder.addHeader("Cookie", cookie)
            computeSapisidAuthHeader(cookie)?.let { auth ->
                requestBuilder.addHeader("Authorization", auth)
                requestBuilder.addHeader("X-Goog-AuthUser", "0")
            }
        }

        return runCatching {
            okHttpClient.newCall(requestBuilder.build()).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val body = response.body?.string() ?: return@use null
                val parsed = json.parseToJsonElement(body).jsonObject
                parsed["responseContext"]?.jsonObject
                    ?.get("visitorData")?.jsonPrimitive?.contentOrNull
                    ?.takeIf { it.isNotBlank() }
                    ?.let { cachedVisitorData = it }
                parsed
            }
        }.getOrNull()
    }

    private fun computeSapisidAuthHeader(cookieHeader: String): String? {
        val cookieMap = cookieHeader.split(";")
            .mapNotNull { part ->
                val idx = part.indexOf('=')
                if (idx <= 0) null
                else part.substring(0, idx).trim() to part.substring(idx + 1).trim()
            }
            .toMap()

        val sapisid = cookieMap["SAPISID"] ?: cookieMap["__Secure-3PAPISID"]
        val p1 = cookieMap["__Secure-1PAPISID"]
        val p3 = cookieMap["__Secure-3PAPISID"] ?: sapisid
        val timestampSec = System.currentTimeMillis() / 1000L

        val tokens = mutableListOf<String>()
        if (!sapisid.isNullOrBlank()) {
            tokens += "SAPISIDHASH ${timestampSec}_${sha1Hex("$timestampSec $sapisid $ORIGIN")}"
        }
        if (!p1.isNullOrBlank()) {
            tokens += "SAPISID1PHASH ${timestampSec}_${sha1Hex("$timestampSec $p1 $ORIGIN")}"
        }
        if (!p3.isNullOrBlank()) {
            tokens += "SAPISID3PHASH ${timestampSec}_${sha1Hex("$timestampSec $p3 $ORIGIN")}"
        }
        return tokens.takeIf { it.isNotEmpty() }?.joinToString(" ")
    }

    private fun sha1Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val ORIGIN = "https://music.youtube.com"
        private const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/133.0.0.0 Safari/537.36"

        private val PLAYER_CLIENTS = listOf(
            PlayerClientSpec(
                name = "IOS",
                version = "20.10.4",
                clientIdHeader = "5",
                userAgent = "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
                deviceMake = "Apple",
                deviceModel = "iPhone16,2",
                osName = "iPhone",
                osVersion = "18.3.2.22D82",
                androidSdkVersion = null,
                host = "https://www.youtube.com",
                sendCookie = false
            ),
            PlayerClientSpec(
                name = "ANDROID",
                version = "20.10.38",
                clientIdHeader = "3",
                userAgent = "com.google.android.youtube/20.10.38 (Linux; U; Android 14) gzip",
                osName = "Android",
                osVersion = "14",
                androidSdkVersion = 34,
                host = "https://www.youtube.com",
                sendCookie = false
            ),
            PlayerClientSpec(
                name = "ANDROID_VR",
                version = "1.62.27",
                clientIdHeader = "28",
                userAgent = "com.google.android.apps.youtube.vr.oculus/1.62.27 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
                deviceMake = "Oculus",
                deviceModel = "Quest 3",
                osName = "Android",
                osVersion = "12L",
                androidSdkVersion = 32,
                host = "https://www.youtube.com",
                sendCookie = false
            ),
            PlayerClientSpec(
                name = "ANDROID_MUSIC",
                version = "7.29.52",
                clientIdHeader = "21",
                userAgent = "com.google.android.apps.youtube.music/7.29.52 (Linux; U; Android 14) gzip",
                osName = "Android",
                osVersion = "14",
                androidSdkVersion = 34,
                host = "https://music.youtube.com",
                sendCookie = true
            ),
            PlayerClientSpec(
                name = "VISIONOS",
                version = "0.1",
                clientIdHeader = "101",
                userAgent = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Safari/605.1.15",
                deviceMake = "Apple",
                deviceModel = "RealityDevice14,1",
                osName = "visionOS",
                osVersion = "2.0",
                androidSdkVersion = null,
                host = "https://www.youtube.com",
                sendCookie = false
            )
        )

        private val GENRE_RULES: List<Pair<String, List<String>>> = listOf(
            "Hip-Hop" to listOf("hip hop", "hip-hop", "rap", "rapper", "trap", "drill", "freestyle", "mc ", "cypher", "808"),
            "Punjabi" to listOf("punjabi", "bhangra", "jatt", "chandigarh", "sidhu", "diljit", "karan aujla", "ap dhillon"),
            "Indian Pop" to listOf("indian pop", "hindi", "bollywood", "desi", "indipop", "arijit", "shreya", "atif", "pritam", "lofi hindi"),
            "R&B" to listOf("r&b", "soul", "neo soul", "neo-soul", "smooth", "the weeknd", "sza", "frank ocean"),
            "K-Pop" to listOf("k-pop", "kpop", "korean", "bts", "blackpink", "seoul", "stray kids", "newjeans"),
            "Lo-Fi" to listOf("lofi", "lo-fi", "chillhop", "chill beats", "slowed", "reverb", "unplugged", "acoustic"),
            "Jazz" to listOf("jazz", "saxophone", "blues", "bebop", "swing", "bossa"),
            "Electronic" to listOf("edm", "electronic", "synth", "house", "techno", "dubstep", "remix", "dj "),
            "Rock" to listOf("rock", "metal", "punk", "guitar", "indie rock", "grunge", "band"),
            "Pop" to listOf("pop", "singer", "songwriter", "chart", "ballad", "vocal")
        )

        fun inferGenres(text: String): List<String> {
            val lower = text.lowercase()
            val matched = GENRE_RULES.mapNotNull { (genre, keywords) ->
                if (keywords.any { lower.contains(it) }) genre else null
            }
            return matched.ifEmpty { listOf("Pop", "Indie") }.distinct().take(4)
        }
    }
}
