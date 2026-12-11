package pe.boniface.medu.data

import kotlinx.serialization.Serializable

/** The collection that started the queue; independent of the current song's album. */
@Serializable
data class PlaybackSource(val kind: String, val name: String, val id: String? = null) {
    val label: String get() = "$kind · $name"
}
