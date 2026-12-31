package backend.yappplus.impromptu.application

import backend.yappplus.gathering.application.GatheringDateKey
import backend.yappplus.gathering.application.GatheringPhotoReadPort
import backend.yappplus.gathering.application.GatheringPhotoUnavailableException
import backend.yappplus.gathering.application.GATHERING_PHOTO_READ_TTL
import backend.yappplus.user.Position
import backend.yappplus.user.UserId
import backend.yappplus.user.application.MemberApprovalAccessService
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime

data class ImpromptuListKey(
    val createdAt: Instant,
    val closed: Boolean,
    val startsDate: LocalDate,
    val startsTime: LocalTime?,
    val id: Long,
)

data class ImpromptuListRow(
    val key: ImpromptuListKey,
    val title: String,
    val body: String,
    val thumbnailReference: String,
    val participantCount: Int,
    val capacity: Int,
)

data class ImpromptuCard(val row: ImpromptuListRow, val thumbnailUrl: String?)

data class ImpromptuPage(val items: List<ImpromptuCard>, val nextKey: ImpromptuListKey?)

data class ImpromptuThumbnail(val url: String, val expiresAt: Instant)

data class ImpromptuDetailRow(
    val id: Long,
    val title: String,
    val body: String,
    val thumbnailReference: String,
    val startsDate: LocalDate,
    val startsTime: LocalTime?,
    val recruitmentDeadlineAt: Instant,
    val manuallyClosedAt: Instant?,
    val closed: Boolean,
    val participantCount: Int,
    val capacity: Int,
    val openChatUrl: String?,
)

data class ImpromptuDetail(val row: ImpromptuDetailRow, val thumbnailUrl: String?)

data class ImpromptuParticipant(
    val userId: Long,
    val name: String,
    val position: Position?,
    val teamName: String?,
    val isHost: Boolean,
)

data class ImpromptuParticipants(val capacity: Int, val participants: List<ImpromptuParticipant>)

data class ImpromptuRecordRow(
    val id: Long,
    val authorUserId: Long?,
    val authorName: String,
    val createdAt: Instant,
    val body: String,
    val photoReferences: List<String>,
)

data class ImpromptuRecord(val row: ImpromptuRecordRow, val photos: List<ImpromptuThumbnail>)

class ImpromptuNotFoundException : RuntimeException("Impromptu not found.")

interface ImpromptuQueryPort {
    fun list(now: Instant, asOf: Instant, after: ImpromptuListKey?, limit: Int): List<ImpromptuListRow>
    fun listByDate(now: Instant, asOf: Instant, after: GatheringDateKey?, limit: Int): List<ImpromptuListRow>
    fun findThumbnail(id: Long): String?
    fun findDetail(id: Long, user: UserId, now: Instant): ImpromptuDetailRow?
    fun findParticipants(id: Long): ImpromptuParticipants?
    fun findRecords(id: Long): List<ImpromptuRecordRow>?
}

class ImpromptuQueries(
    private val persistence: ImpromptuQueryPort,
    private val approval: MemberApprovalAccessService,
    private val photos: GatheringPhotoReadPort,
    private val clock: Clock,
) {
    fun list(user: UserId, now: Instant, asOf: Instant, after: ImpromptuListKey?, size: Int): ImpromptuPage {
        approval.requireApproved(user)
        val rows = persistence.list(now, asOf, after, size + 1)
        val items = rows.take(size).map(::toCard)
        return ImpromptuPage(items, if (rows.size > size) items.last().row.key else null)
    }

    internal fun toCard(row: ImpromptuListRow) =
        ImpromptuCard(row, optionalPhotoUrl(row.thumbnailReference))

    fun detail(user: UserId, id: Long): ImpromptuDetail {
        approval.requireApproved(user)
        val row = persistence.findDetail(id, user, clock.instant()) ?: throw ImpromptuNotFoundException()
        return ImpromptuDetail(row, optionalPhotoUrl(row.thumbnailReference))
    }

    fun participants(user: UserId, id: Long): ImpromptuParticipants {
        approval.requireApproved(user)
        return persistence.findParticipants(id) ?: throw ImpromptuNotFoundException()
    }

    fun records(user: UserId, id: Long): List<ImpromptuRecord> {
        approval.requireApproved(user)
        val rows = persistence.findRecords(id) ?: throw ImpromptuNotFoundException()
        return rows.map { row ->
            ImpromptuRecord(row, row.photoReferences.map(::photoLink))
        }
    }

    private fun optionalPhotoUrl(reference: String): String? = try {
        photos.issueReadUrl(reference)
    } catch (_: GatheringPhotoUnavailableException) {
        null
    }

    fun thumbnail(user: UserId, id: Long): ImpromptuThumbnail {
        approval.requireApproved(user)
        val reference = persistence.findThumbnail(id) ?: throw ImpromptuNotFoundException()
        return photoLink(reference)
    }

    private fun photoLink(reference: String): ImpromptuThumbnail {
        val now = clock.instant()
        val url = try {
            photos.issueReadUrl(reference)
        } catch (failure: GatheringPhotoUnavailableException) {
            throw ImpromptuUnavailableException(failure)
        }
        return ImpromptuThumbnail(url, now.plus(GATHERING_PHOTO_READ_TTL))
    }

}
