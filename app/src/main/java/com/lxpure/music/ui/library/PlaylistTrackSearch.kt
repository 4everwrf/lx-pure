package com.lxpure.music.ui.library

import com.lxpure.music.domain.model.Track

data class IndexedPlaylistTrack(
    val originalIndex: Int,
    val track: Track
)

object PlaylistTrackSearchHelper {
    fun normalizeQuery(query: String): String = query.trim()

    fun filterTracks(tracks: List<Track>, query: String): List<IndexedPlaylistTrack> {
        val normalized = normalizeQuery(query)
        if (normalized.isEmpty()) {
            return tracks.mapIndexed { index, track ->
                IndexedPlaylistTrack(originalIndex = index, track = track)
            }
        }
        val result = ArrayList<IndexedPlaylistTrack>()
        for (index in tracks.indices) {
            val track = tracks[index]
            if (matches(track, normalized)) {
                result.add(IndexedPlaylistTrack(originalIndex = index, track = track))
            }
        }
        return result
    }

    private fun matches(track: Track, normalizedQuery: String): Boolean {
        if (track.title.contains(normalizedQuery, ignoreCase = true)) return true
        if (track.artist.contains(normalizedQuery, ignoreCase = true)) return true
        if (track.album.contains(normalizedQuery, ignoreCase = true)) return true
        return track.artistNames.any { it.contains(normalizedQuery, ignoreCase = true) }
    }
}
