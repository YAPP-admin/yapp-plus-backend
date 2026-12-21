package backend.yappplus.attendance.application

import backend.yappplus.user.UserId
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

data class GenerationTeamPhotoRecord(
    val photoId: Long,
    val teamId: Long,
    val teamName: String,
    val approvedAt: Instant?,
    val uploadedAt: Instant,
    val imageKey: String,
    val objectVersionId: String,
    val imageDeleted: Boolean,
)

data class GenerationTeamPhotoSession(
    val sessionId: Long,
    val title: String,
    val startsAt: Instant,
    val photos: List<GenerationTeamPhotoRecord>,
)

fun interface GenerationTeamPhotoQueryPort {
    /** Rejects an ineligible viewer before returning any sessions or photos. */
    fun find(generationId: Long, userId: UserId, today: LocalDate, now: Instant): List<GenerationTeamPhotoSession>
}

data class GenerationTeamPhotoView(val record: GenerationTeamPhotoRecord, val image: TeamPhotoReadLink?)

data class GenerationTeamPhotoSessionView(
    val sessionId: Long,
    val title: String,
    val startsAt: Instant,
    val photos: List<GenerationTeamPhotoView>,
)

class GenerationTeamPhotoQueryService(
    private val port: GenerationTeamPhotoQueryPort,
    private val storage: TeamPhotoStoragePort,
    private val clock: Clock,
) {
    fun find(generationId: Long, userId: UserId): List<GenerationTeamPhotoSessionView> {
        val now = clock.instant()
        val today = now.atZone(ZoneId.of("Asia/Seoul")).toLocalDate()
        return port.find(generationId, userId, today, now).map { session ->
            val photos = session.photos.map { photo ->
                GenerationTeamPhotoView(
                    photo,
                    storage.readLink(photo.imageKey, photo.objectVersionId, photo.uploadedAt, photo.imageDeleted, now),
                )
            }
            GenerationTeamPhotoSessionView(session.sessionId, session.title, session.startsAt, photos)
        }
    }
}
