package backend.yappplus.impromptu.application

import backend.yappplus.gathering.application.GatheringPhotoReadPort
import backend.yappplus.gathering.application.GatheringDateKey
import backend.yappplus.gathering.application.GatheringPhotoUnavailableException
import backend.yappplus.gathering.application.GATHERING_PHOTO_READ_TTL
import backend.yappplus.user.UserId
import backend.yappplus.user.application.MemberApprovalAccessService
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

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

class ImpromptuNotFoundException : RuntimeException("Impromptu not found.")

interface ImpromptuQueryPort {
    fun list(today: LocalDate, asOf: Instant, after: ImpromptuListKey?, limit: Int): List<ImpromptuListRow>
    fun listByDate(today: LocalDate, asOf: Instant, after: GatheringDateKey?, limit: Int): List<ImpromptuListRow>
    fun findThumbnail(id: Long, today: LocalDate): String?
}

class ImpromptuQueries(
    private val persistence: ImpromptuQueryPort,
    private val approval: MemberApprovalAccessService,
    private val photos: GatheringPhotoReadPort,
    private val clock: Clock,
) {
    fun list(user: UserId, now: Instant, asOf: Instant, after: ImpromptuListKey?, size: Int): ImpromptuPage {
        approval.requireApproved(user)
        val rows = persistence.list(now.atZone(SEOUL).toLocalDate(), asOf, after, size + 1)
        val items = rows.take(size).map(::toCard)
        return ImpromptuPage(items, if (rows.size > size) items.last().row.key else null)
    }

    internal fun toCard(row: ImpromptuListRow): ImpromptuCard {
        val url = try {
            photos.issueReadUrl(row.thumbnailReference)
        } catch (_: GatheringPhotoUnavailableException) {
            null
        }
        return ImpromptuCard(row, url)
    }

    fun thumbnail(user: UserId, id: Long): ImpromptuThumbnail {
        approval.requireApproved(user)
        val now = clock.instant()
        val reference = persistence.findThumbnail(id, now.atZone(SEOUL).toLocalDate())
            ?: throw ImpromptuNotFoundException()
        val url = try {
            photos.issueReadUrl(reference)
        } catch (failure: GatheringPhotoUnavailableException) {
            throw ImpromptuUnavailableException(failure)
        }
        return ImpromptuThumbnail(url, now.plus(GATHERING_PHOTO_READ_TTL))
    }

    private companion object {
        val SEOUL: ZoneId = ZoneId.of("Asia/Seoul")
    }
}
