package backend.yappplus.attendance.application

import backend.yappplus.user.Position
import backend.yappplus.user.UserId
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

data class WeeklyTeamPhotoUploader(val userId: Long, val name: String?, val position: Position?)

data class WeeklyTeamPhoto(
    val id: Long,
    val teamId: Long,
    val teamName: String,
    val uploader: WeeklyTeamPhotoUploader?,
    val uploadedAt: Instant,
    val attendedCount: Int,
    val teamMemberCount: Int,
    val imageKey: String,
    val objectVersionId: String,
    val imageDeleted: Boolean,
)

data class WeeklyTeamPhotoFeed(val sessionTitle: String, val photos: List<WeeklyTeamPhoto>)

fun interface WeeklyTeamPhotoFeedPort {
    fun read(sessionId: Long, userId: UserId, now: Instant): WeeklyTeamPhotoFeed
}

data class WeeklyTeamPhotoItem(val photo: WeeklyTeamPhoto, val imageUrl: String?, val imageUrlExpiresAt: Instant?)

data class WeeklyTeamPhotoFeedView(val sessionTitle: String, val items: List<WeeklyTeamPhotoItem>)

class WeeklyTeamPhotoFeedService(
    private val port: WeeklyTeamPhotoFeedPort,
    private val storage: TeamPhotoStoragePort,
    private val clock: Clock,
) {
    fun read(sessionId: Long, userId: UserId): WeeklyTeamPhotoFeedView {
        val feed = port.read(sessionId, userId, clock.instant())
        return WeeklyTeamPhotoFeedView(feed.sessionTitle, feed.photos.map { photo ->
            val now = clock.instant()
            val retentionEnd = photo.uploadedAt.atZone(ZoneOffset.UTC).plusMonths(6).toInstant()
            val ttlSeconds = minOf(Duration.between(now, retentionEnd).seconds, 300L)
            if (photo.imageDeleted || ttlSeconds <= 0) {
                WeeklyTeamPhotoItem(photo, null, null)
            } else {
                val url = storage.presignGet(photo.imageKey, photo.objectVersionId, Duration.ofSeconds(ttlSeconds))
                WeeklyTeamPhotoItem(photo, url, now.plusSeconds(ttlSeconds))
            }
        })
    }
}
