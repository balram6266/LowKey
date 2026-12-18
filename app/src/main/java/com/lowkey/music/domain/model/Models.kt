package com.lowkey.music.domain.model

import kotlinx.serialization.Serializable

@Serializable
data class Track(
    val id: String,
    val title: String,
    val artist: String,
    val artistId: String? = null,
    val album: String? = null,
    val albumId: String? = null,
    val durationMs: Long = 0L,
    val artworkUrl: String? = null,
    val isExplicit: Boolean = false,
    val isVideo: Boolean = false,
    val isLiked: Boolean = false,
    val isDownloaded: Boolean = false,
    val localFilePath: String? = null,
    val contentUri: String? = null,
    val genre: String? = null,
    val releaseYear: Int? = null,
    val audioQualityBadge: String = "OPUS 251"
)

data class EditorialSection(
    val id: String,
    val title: String,
    val subtitle: String? = null,
    val items: List<Track> = emptyList(),
    val playlists: List<PlaylistSummary> = emptyList()
)

data class PlaylistSummary(
    val id: String,
    val title: String,
    val subtitle: String,
    val artworkUrl: String? = null,
    val trackCount: Int = 0,
    val isUserOwned: Boolean = false
)

data class AlbumSummary(
    val id: String,
    val title: String,
    val artist: String,
    val year: String? = null,
    val artworkUrl: String? = null
)

data class ArtistSummary(
    val id: String,
    val name: String,
    val subscribers: String? = null,
    val artworkUrl: String? = null
)

data class ArtistTarget(
    val artistId: String? = null,
    val artistName: String,
    val artworkUrl: String? = null
)

data class ArtistProfile(
    val id: String,
    val name: String,
    val artworkUrl: String? = null,
    val motionArtworkUrl: String? = null,
    val subscribers: String? = null,
    val monthlyListeners: String? = null,
    val description: String? = null,
    val originInfo: String? = null,
    val genres: List<String> = emptyList(),
    val songs: List<Track> = emptyList(),
    val albums: List<AlbumSummary> = emptyList(),
    val singles: List<AlbumSummary> = emptyList(),
    val similarArtists: List<ArtistSummary> = emptyList(),
    val isFavorite: Boolean = false
)

enum class AppTheme(val label: String, val subtitle: String) {
    DEFAULT("Dark Mode", "Crisp opaque OLED dark surfaces with zero blur shaders"),
    LIQUID_GLASS("Liquid Glass", "Luminous frosted glass capsules & dynamic ambient mesh"),
    GTA_VI("GTA 6 Vice Neon", "Twilight plum-obsidian, sunset magenta & electric palm cyan")
}

data class FavoriteArtist(
    val id: String,
    val name: String,
    val artistId: String? = null,
    val artworkUrl: String? = null,
    val subscribers: String? = null,
    val addedAt: Long = System.currentTimeMillis()
)

enum class SearchFilter(val label: String) {
    ALL("All"),
    SONGS("Songs"),
    VIDEOS("Videos"),
    ALBUMS("Albums"),
    ARTISTS("Artists"),
    PLAYLISTS("Playlists")
}

data class SearchResults(
    val query: String = "",
    val tracks: List<Track> = emptyList(),
    val albums: List<AlbumSummary> = emptyList(),
    val artists: List<ArtistSummary> = emptyList(),
    val playlists: List<PlaylistSummary> = emptyList()
)

data class LyricLine(
    val timestampMs: Long,
    val text: String,
    val isInstrumental: Boolean = false
)

data class SyncedLyrics(
    val lines: List<LyricLine> = emptyList(),
    val plainLyrics: String? = null,
    val source: String = "LRCLIB"
) {
    val isSynced: Boolean get() = lines.isNotEmpty()
}

enum class AudioQualityTier(
    val label: String,
    val description: String,
    val targetBitrateKbps: Int
) {
    LOW("Data Saver", "Opus ~64 kbps • Minimal data usage", 64),
    HIGH("High", "Opus 251 (~160 kbps) • Balanced clarity", 160),
    STUDIO_256("Studio", "AAC 256 kbps • Studio master", 256),
    MAXIMUM("Ultra 326 kbps", "Max up to 326 kbps • Opus / AAC / Lossless", 326)
}

enum class DolbyAtmosMode(
    val label: String,
    val description: String
) {
    MUSIC("Music", "Rich stereo width & punchy clarity"),
    STAGE_3D("3D Stage", "Wide binaural concert expansion"),
    NIGHT("Midnight", "Controlled dynamics & warm vocal focus")
}

enum class DownloadStatus {
    IDLE,
    DOWNLOADING,
    COMPLETED,
    FAILED
}

data class DownloadProgress(
    val trackId: String,
    val progress: Float = 0f,
    val status: DownloadStatus = DownloadStatus.IDLE,
    val speedBytesPerSec: Long = 0L,
    val bytesDownloaded: Long = 0L,
    val totalBytes: Long = 0L,
    val errorMessage: String? = null
)

enum class EqualizerPreset(
    val label: String,
    val bandsDb: List<Float>
) {
    FLAT("Flat", listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)),
    BASS_BOOST("Bass Boost", listOf(6.5f, 5.5f, 4.0f, 2.0f, 0.5f, 0f, 0.5f, 1.0f, 1.5f, 1.5f)),
    VOCAL("Vocal", listOf(-2.0f, -1.5f, 0f, 2.5f, 4.0f, 4.5f, 3.5f, 2.0f, 0.5f, -0.5f)),
    ROCK("Rock", listOf(4.5f, 3.0f, 1.5f, -0.5f, -1.5f, 0.5f, 2.5f, 3.5f, 4.5f, 4.0f)),
    ELECTRONIC("Electronic", listOf(5.5f, 4.5f, 2.0f, 0f, -1.5f, 1.0f, 2.5f, 4.0f, 5.0f, 4.5f)),
    CUSTOM("Custom", listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f));

    companion object {
        val BAND_FREQUENCIES_HZ = listOf(31f, 62f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f)
        val BAND_LABELS = listOf("31", "62", "125", "250", "500", "1K", "2K", "4K", "8K", "16K")
    }
}

data class EqState(
    val equalizerEnabled: Boolean = false,
    val preset: EqualizerPreset = EqualizerPreset.FLAT,
    val bandsDb: List<Float> = EqualizerPreset.FLAT.bandsDb,
    val bassBoostEnabled: Boolean = false,
    val bassBoostStrength: Float = 0.35f,
    val dolbyAtmosEnabled: Boolean = false,
    val atmosMode: DolbyAtmosMode = DolbyAtmosMode.MUSIC
)

data class AudioStreamFormatInfo(
    val badgeLabel: String = "OPUS 251",
    val detailReadout: String = "160 kbps • 48kHz",
    val isHiRes: Boolean = false,
    val isEnhanced: Boolean = true,
    val codec: String = "Opus",
    val sampleRateHz: Int = 48_000,
    val bitrateKbps: Int = 160,
    val qualityTier: AudioQualityTier = AudioQualityTier.MAXIMUM,
    val isOffline: Boolean = false
)

enum class MoodCategory(
    val id: String,
    val title: String,
    val searchQuery: String,
    val subtitle: String,
    val accentHex: Long
) {
    PODCASTS("podcasts", "Podcasts", "hindi indian podcast show episodes", "Indian shows & talks", 0xFF7B61FF),
    FEEL_GOOD("feel_good", "Feel Good", "feel good hindi bollywood upbeat songs", "Bright Desi vibes", 0xFFFF9F43),
    WORKOUT("workout", "Workout", "punjabi bollywood workout gym energetic songs", "Desi gym adrenaline", 0xFFFF4757),
    ENERGIZE("energize", "Energize", "high energy punjabi bollywood dance hits", "Instant momentum", 0xFF2ED573),
    RELAX("relax", "Relax", "relaxing hindi acoustic lofi bollywood songs", "Unwind & breathe", 0xFF5CE1D3),
    ROMANCE("romance", "Romance", "romantic hindi bollywood love songs arijit", "Warm Hindi soul", 0xFFFF6B81),
    COMMUTE("commute", "Commute", "hindi road trip drive chill bollywood songs", "Smooth drive soundtrack", 0xFF54A0FF),
    PARTY("party", "Party", "bollywood punjabi party dj dance hits", "Desi dancefloor energy", 0xFFFF6348),
    SAD("sad", "Sad", "sad emotional hindi bollywood songs", "Midnight Hindi feels", 0xFF70A1FF),
    FOCUS("focus", "Focus", "indian classical flute instrumental lofi study", "Zero-distraction flow", 0xFFECCC68),
    SLEEP("sleep", "Sleep", "peaceful hindi bansuri flute sleep relaxing music", "Restorative calm", 0xFF5352ED)
}

enum class GenreCategory(
    val id: String,
    val title: String,
    val searchQuery: String
) {
    CLASSICS("classics", "Old Classics", "classic retro oldies timeless hits"),
    POP("pop", "Pop", "pop chart hits"),
    HIPHOP("hiphop", "Hip-Hop & Rap", "hip hop rap essentials"),
    INDIE("indie", "Indie & Alt", "indie alternative rock"),
    RNB("rnb", "R&B & Soul", "r&b soul smooth"),
    ROCK("rock", "Rock", "classic modern rock anthems"),
    ELECTRONIC("electronic", "Electronic", "electronic synthwave house"),
    LOFI("lofi", "Lo-Fi Beats", "lofi chill beats"),
    JAZZ("jazz", "Jazz", "modern smooth jazz"),
    CLASSICAL("classical", "Classical", "classical piano orchestra"),
    DESI("desi", "Desi & Bollywood", "bollywood retro classic hindi songs")
}

enum class BrowseGenreCategory(
    val id: String,
    val title: String,
    val searchQuery: String,
    val subtitle: String,
    val startColorHex: Long,
    val endColorHex: Long
) {
    LIVE("live", "Live", "live concert performances music songs", "Concerts, sessions & live stages", 0xFF2C2C2E, 0xFF1C1C1E),
    HITS("hits", "Hits", "top global hits songs 2026", "Chart-toppers & current anthems", 0xFFE69D00, 0xFFB85D00),
    ALTERNATIVE("alternative", "Alternative", "alternative indie rock top songs", "Indie cuts & alt essentials", 0xFF65B800, 0xFF2E5E00),
    POP("pop", "Pop", "pop top hits songs", "Global pop hooks & vocal icons", 0xFFE04088, 0xFF8E2456),
    HIP_HOP("hip_hop", "Hip-Hop", "Hip-Hop top songs rap", "Bars, beats & heavy 808s", 0xFF1E62D0, 0xFF0E3270),
    COUNTRY("country", "Country", "country music hits songs", "Nashville stories & acoustic grit", 0xFFD97706, 0xFF78350F),
    DANCE("dance", "Dance", "dance club electronic hits songs", "High-BPM floor fillers & drops", 0xFF059669, 0xFF064E3B),
    ROCK("rock", "Rock", "rock anthems classic modern songs", "Guitars, riffs & stadium energy", 0xFFDC2626, 0xFF7F1D1D),
    LATIN("latin", "Latin", "latin reggaeton pop top songs", "Reggaeton, salsa & urbano heat", 0xFFE11D48, 0xFFD97706),
    RNB("rnb", "R&B", "r&b soul smooth top songs", "Silky vocals & late-night grooves", 0xFF4F46E5, 0xFF312E81),
    WORKOUT("workout", "Workout", "workout gym fitness energetic songs", "High-tempo training fuel", 0xFF0891B2, 0xFF164E63),
    CHILL("chill", "Chill", "chill relaxing lofi acoustic songs", "Laid-back warmth & easy flow", 0xFF3730A3, 0xFF1E1B4B),
    PARTY("party", "Party", "party dance club hits songs", "Weekend turn-up & DJ mixes", 0xFF7E22CE, 0xFF4C1D95),
    FOCUS("focus", "Focus", "focus study instrumental ambient music", "Deep concentration & flow state", 0xFF0D9488, 0xFF115E59),
    ELECTRONIC("electronic", "Electronic", "electronic house synthwave edm songs", "Synths, basslines & club culture", 0xFF0284C7, 0xFF0C4A6E),
    CLASSICAL("classical", "Classical", "classical orchestra piano masterpieces", "Timeless symphonies & solo piano", 0xFFCA8A04, 0xFF713F12),
    JAZZ("jazz", "Jazz", "Jazz instrumental & vocal classics", "Blue notes, brass & modern fusion", 0xFF2563EB, 0xFF1E3A8A),
    KPOP("kpop", "K-Pop", "K-Pop top hits korean pop songs", "Seoul chart smashes & dance tracks", 0xFFC026D3, 0xFF701A75),
    METAL("metal", "Metal", "heavy metal rock top songs", "Relentless riffs & thunderous drums", 0xFF991B1B, 0xFF450A0A),
    SOUL("soul", "Soul", "soul neo soul motown classic songs", "Warm grooves & timeless vocalists", 0xFFEA580C, 0xFF7C2D12),
    BOLLYWOOD("bollywood", "Bollywood", "Bollywood hits songs hindi", "Hindi cinema & chartbusters", 0xFFD97706, 0xFF92400E),
    SLEEP("sleep", "Sleep", "sleep calm ambient peaceful music", "Soft textures & deep rest", 0xFF475569, 0xFF1E293B),
    ACOUSTIC("acoustic", "Acoustic", "acoustic unplugged guitar vocal songs", "Stripped-back sessions & raw vocals", 0xFF9A3412, 0xFF431407)
}

enum class StatsFilter(val label: String) {
    MOST_PLAYED("Most Played"),
    LAST_7_DAYS("Last 7 Days"),
    LAST_30_DAYS("Last 30 Days"),
    TOP_ARTISTS("Top Artists"),
    TOP_ALBUMS("Top Albums")
}

enum class ReelsCategory(
    val label: String,
    val queries: List<String>
) {
    ALL(
        "All Viral",
        listOf(
            "trending instagram reels songs 2026",
            "viral reels hindi punjabi songs",
            "instagram reels trending remix slowed reverb",
            "trending reels acoustic cover mix"
        )
    ),
    HITS(
        "Instagram Hits",
        listOf(
            "trending instagram reels songs 2026",
            "viral instagram music hits hindi english"
        )
    ),
    COVERS(
        "Cover Mixes",
        listOf(
            "trending reels unplugged cover mix",
            "viral acoustic cover mashup hindi"
        )
    ),
    REMIXES(
        "Remixes & Slowed",
        listOf(
            "trending reels dj remix mashup",
            "viral reels slowed reverb lofi remix"
        )
    ),
    DESI(
        "Desi & Punjabi",
        listOf(
            "trending reels punjabi hindi viral songs",
            "bollywood instagram reels trending hits"
        )
    )
}

data class StreamSource(
    val url: String,
    val mimeType: String,
    val bitrateKbps: Int,
    val sampleRateHz: Int,
    val codecLabel: String,
    val isHiRes: Boolean = false,
    val qualityTier: AudioQualityTier = AudioQualityTier.MAXIMUM,
    val userAgent: String? = null,
    val sourceClient: String = "DEFAULT"
)

data class YtMusicAccount(
    val isConnected: Boolean = false,
    val displayName: String? = null,
    val email: String? = null,
    val handle: String? = null,
    val avatarUrl: String? = null,
    val cookieHeader: String? = null
)
