package com.music.bitchord.data.settings

import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.ui.graphics.Color

/**
 * OpenBeats listening preferences, external player compatibility metadata, and
 * curated accent palettes integrated cleanly into BitChord's existing settings.
 */
enum class PlayerIntegrationTier(val label: String) {
    AccountImport("Import & sync supported"),
    LinkOnly("Link import supported"),
    PreferenceOnly("Preference only"),
}

data class KnownAudioPlayer(
    val id: String,
    val label: String,
    val androidPackage: String,
    val tier: PlayerIntegrationTier,
    val note: String,
)

object OpenBeatsPrefs {

    val DiscoveryStyles: List<String> = listOf(
        "Pop", "Hip-hop", "Indie", "Electronic", "Rock",
        "R&B", "K-pop", "Jazz", "Lo-fi", "Classical", "Bollywood", "Punjabi",
    )

    val MusicLanguages: List<String> = listOf(
        "English", "Telugu", "Hindi", "Tamil", "Malayalam", "Kannada",
        "Punjabi", "Bengali", "Marathi", "Gujarati", "Urdu", "Bhojpuri",
        "Odia", "Assamese", "Spanish", "French", "German", "Portuguese",
        "Italian", "Korean", "Japanese", "Mandarin", "Arabic", "Turkish",
        "Russian", "Indonesian", "Thai", "Vietnamese",
    )

    val KnownAudioPlayers: List<KnownAudioPlayer> = listOf(
        KnownAudioPlayer(
            "spotify", "Spotify", "com.spotify.music",
            PlayerIntegrationTier.AccountImport,
            "Playlist & Liked Songs import via sign-in; playback resolves via OpenBeats sources.",
        ),
        KnownAudioPlayer(
            "youtube_music", "YouTube Music", "com.google.android.apps.youtube.music",
            PlayerIntegrationTier.AccountImport,
            "Account library, playlists & streaming via InnerTube.",
        ),
        KnownAudioPlayer(
            "apple_music", "Apple Music", "com.apple.android.music",
            PlayerIntegrationTier.PreferenceOnly,
            "No open third-party playback API on Android.",
        ),
        KnownAudioPlayer(
            "vlc", "VLC", "org.videolan.vlc",
            PlayerIntegrationTier.PreferenceOnly,
            "Standalone local media player; tracked as a user preference.",
        ),
        KnownAudioPlayer(
            "poweramp", "Poweramp", "com.maxmpz.audioplayer",
            PlayerIntegrationTier.PreferenceOnly,
            "Standalone local audio player; tracked as a user preference.",
        ),
        KnownAudioPlayer(
            "musicolet", "Musicolet", "in.krosbits.musicolet",
            PlayerIntegrationTier.PreferenceOnly,
            "Standalone offline player; tracked as a user preference.",
        ),
        KnownAudioPlayer(
            "tidal", "TIDAL", "com.aspiro.tidal",
            PlayerIntegrationTier.PreferenceOnly,
            "Not integrated for direct playback in OpenBeats.",
        ),
        KnownAudioPlayer(
            "deezer", "Deezer", "deezer.android.app",
            PlayerIntegrationTier.PreferenceOnly,
            "Not integrated for direct playback in OpenBeats.",
        ),
        KnownAudioPlayer(
            "soundcloud", "SoundCloud", "com.soundcloud.android",
            PlayerIntegrationTier.PreferenceOnly,
            "Not integrated for direct playback in OpenBeats.",
        ),
    )

    /** Returns IDs of known players detected on this Android device (requires manifest <queries>). */
    fun installedPlayerIds(context: Context): Set<String> {
        val pm = context.packageManager
        return KnownAudioPlayers.filter { player ->
            runCatching {
                pm.getPackageInfo(player.androidPackage, PackageManager.GET_META_DATA)
            }.isSuccess
        }.map { it.id }.toSet()
    }

    /** Combines selected languages (primary filter) and genres into Home recommendation queries. */
    fun discoveryQueries(languages: Set<String>, genres: Set<String>): List<String> {
        val langs = MusicLanguages.filter { it in languages }
        val styles = DiscoveryStyles.filter { it in genres }
        if (langs.isEmpty() && styles.isEmpty()) return emptyList()
        return buildList {
            when {
                langs.isNotEmpty() && styles.isNotEmpty() -> {
                    for (lang in langs) {
                        add("$lang hits")
                        styles.take(2).forEach { style -> add("$lang $style songs") }
                    }
                }
                langs.isNotEmpty() -> langs.forEach { add("$it trending songs") }
                else -> styles.forEach { add("$it hits") }
            }
        }.distinct().take(6)
    }

    fun formatSummary(items: Set<String>, ordered: List<String>): String? {
        val selected = ordered.filter { it in items }
        if (selected.isEmpty()) return null
        return selected.take(2).joinToString(", ") + if (selected.size > 2) " +${selected.size - 2}" else ""
    }

    private val regionalLanguageKeywords = mapOf(
        "Hindi" to listOf("hindi", "bollywood", "desi", "hindustani", "bhajan", "ghazal", "aashiqui"),
        "Telugu" to listOf("telugu", "tollywood", "hyderabad"),
        "Tamil" to listOf("tamil", "kollywood", "chennai"),
        "Malayalam" to listOf("malayalam", "mollywood", "kerala"),
        "Kannada" to listOf("kannada", "sandalwood"),
        "Punjabi" to listOf("punjabi", "bhangra", "sidhu"),
        "Bengali" to listOf("bengali", "bangla", "rabindra"),
        "Marathi" to listOf("marathi", "lavani"),
        "Gujarati" to listOf("gujarati", "garba"),
        "Bhojpuri" to listOf("bhojpuri"),
        "Urdu" to listOf("urdu", "qawwali"),
        "Korean" to listOf("k-pop", "kpop", "korean"),
        "Japanese" to listOf("j-pop", "jpop", "japanese", "anime"),
        "Spanish" to listOf("latin", "reggaeton", "spanish", "espanol", "español"),
    )

    private val scriptRanges = mapOf(
        "Hindi" to ('\u0900'..'\u097F'),
        "Telugu" to ('\u0C00'..'\u0C7F'),
        "Tamil" to ('\u0B80'..'\u0BFF'),
        "Malayalam" to ('\u0D00'..'\u0D7F'),
        "Kannada" to ('\u0C80'..'\u0CFF'),
        "Punjabi" to ('\u0A00'..'\u0A7F'),
        "Bengali" to ('\u0980'..'\u09FF'),
        "Gujarati" to ('\u0A80'..'\u0AFF'),
        "Korean" to ('\uAC00'..'\uD7AF'),
        "Japanese" to ('\u3040'..'\u30FF'),
        "Arabic" to ('\u0600'..'\u06FF'),
        "Russian" to ('\u0400'..'\u04FF'),
    )

    /**
     * Filters Home feed items/shelves away from unselected regional languages
     * when the user has explicitly selected preferred languages.
     * Never used for Search (Search always remains unrestricted).
     */
    fun matchesHomePreferences(
        text: String,
        selectedLanguages: Set<String>,
        selectedGenres: Set<String> = emptySet(),
    ): Boolean {
        if (selectedLanguages.isEmpty()) return true
        val lower = text.lowercase()
        val effectiveAllowed = buildSet {
            addAll(selectedLanguages)
            if ("Bollywood" in selectedGenres) add("Hindi")
            if ("Punjabi" in selectedGenres) add("Punjabi")
            if ("K-pop" in selectedGenres) add("Korean")
        }
        // Reject items containing scripts of unselected languages.
        for ((lang, range) in scriptRanges) {
            if (lang !in effectiveAllowed && text.any { it in range }) return false
        }
        // Reject items clearly labeled for unselected regional languages.
        for ((lang, words) in regionalLanguageKeywords) {
            if (lang in effectiveAllowed) continue
            if (words.any { word ->
                    Regex("(^|[^a-z])${Regex.escape(word)}([^a-z]|$)").containsMatchIn(lower)
                }
            ) {
                return false
            }
        }
        return true
    }
}

/**
 * Curated accent palettes from OpenBeats. [Default] keeps BitChord's exact
 * monochrome primary colour unchanged.
 */
enum class AccentPreset(val label: String, val darkPrimary: Color, val lightPrimary: Color) {
    Default("Monochrome", Color.White, Color.Black),
    Rose("Apple Rose", Color(0xFFFA2D48), Color(0xFFE01E3A)),
    Lime("Signal Lime", Color(0xFFA8F04A), Color(0xFF4A7D00)),
    Cyan("Ice Cyan", Color(0xFF38D4F5), Color(0xFF007EA0)),
    Coral("Warm Coral", Color(0xFFFF7A59), Color(0xFFD14B28)),
    Violet("Studio Violet", Color(0xFFB388FF), Color(0xFF6B3FD1)),
    Amber("Sunset Amber", Color(0xFFFFB74D), Color(0xFFB86B00)),
    Emerald("Mint Emerald", Color(0xFF34D399), Color(0xFF047857)),
    Cobalt("Electric Cobalt", Color(0xFF60A5FA), Color(0xFF1D4ED8)),
    Magenta("Neon Magenta", Color(0xFFF472B6), Color(0xFFBE185D)),
    Teal("Ocean Teal", Color(0xFF2DD4BF), Color(0xFF0F766E)),
    Gold("Champagne Gold", Color(0xFFF3C669), Color(0xFF9A6B00)),
    Indigo("Midnight Indigo", Color(0xFF818CF8), Color(0xFF4338CA)),
    Crimson("Velvet Crimson", Color(0xFFFB7185), Color(0xFFBE123C)),
}
