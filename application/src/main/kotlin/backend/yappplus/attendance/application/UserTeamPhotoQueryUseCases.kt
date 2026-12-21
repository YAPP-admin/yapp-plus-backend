package backend.yappplus.attendance.application

import backend.yappplus.user.UserId
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

enum class UserTeamPhotoStatus { PENDING, APPROVED, REJECTED }

data class UserTeamPhotoRecord(
    val photoId: Long,
    val teamId: Long,
    val teamName: String,
    val status: UserTeamPhotoStatus,
    val uploadedAt: Instant,
    val submittedAt: Instant,
    val uploaderUserId: Long,
    val uploaderName: String?,
    val selectedMemberCount: Int,
    val imageKey: String,
    val objectVersionId: String,
    val imageDeleted: Boolean,
    val rejectionReason: String?,
    val selectedMe: Boolean = false,
)

data class UserTeamPhotoView(
    val record: UserTeamPhotoRecord,
    val imageUrl: String?,
    val imageUrlExpiresAt: Instant?,
)

/** Enforces active PLAYER and submission roster access before returning private photo metadata. */
fun interface UserTeamPhotoQueryPort {
    fun find(sessionId: Long, userId: UserId): UserTeamPhotoRecord?
}

class UserTeamPhotoQueryService(
    private val port: UserTeamPhotoQueryPort,
    private val storage: TeamPhotoStoragePort,
    private val clock: Clock,
) {
    fun find(sessionId: Long, userId: UserId): UserTeamPhotoView? {
        val photo = port.find(sessionId, userId) ?: return null
        val image = storage.readLink(photo.imageKey, photo.objectVersionId, photo.uploadedAt, photo.imageDeleted, clock.instant())
        return UserTeamPhotoView(photo, image?.url, image?.expiresAt)
    }
}

data class TeamPhotoReadLink(val url: String, val expiresAt: Instant)

internal fun TeamPhotoStoragePort.readLink(
    imageKey: String,
    objectVersionId: String,
    uploadedAt: Instant,
    imageDeleted: Boolean,
    now: Instant,
): TeamPhotoReadLink? {
    val retentionEnd = uploadedAt.atZone(ZoneOffset.UTC).plusMonths(6).toInstant()
    val ttlSeconds = minOf(Duration.between(now, retentionEnd).seconds, 300L)
    if (imageDeleted || ttlSeconds <= 0) return null
    val ttl = Duration.ofSeconds(ttlSeconds)
    return TeamPhotoReadLink(presignGet(imageKey, objectVersionId, ttl), now.plus(ttl))
}
