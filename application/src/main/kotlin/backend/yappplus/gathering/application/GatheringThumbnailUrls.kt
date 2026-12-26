package backend.yappplus.gathering.application

import java.net.URI
import java.net.URISyntaxException

class GatheringThumbnailUrls(private val photos: GatheringPhotoReadPort) {
    fun resolve(reference: String): String {
        val value = reference.trim()
        if (isHttpsUrl(value)) return value
        if (!value.startsWith("gathering/") || value.split('/').any { it.isBlank() || it == "." || it == ".." }) {
            return ""
        }
        return try {
            photos.issueReadUrl(value)
        } catch (_: GatheringPhotoUnavailableException) {
            ""
        }
    }

    private fun isHttpsUrl(value: String): Boolean {
        val uri = try {
            URI(value)
        } catch (_: URISyntaxException) {
            return false
        }
        return uri.scheme.equals("https", ignoreCase = true) && uri.host != null && uri.rawUserInfo == null
    }
}
