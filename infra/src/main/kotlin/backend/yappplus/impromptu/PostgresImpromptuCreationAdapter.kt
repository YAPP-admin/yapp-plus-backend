package backend.yappplus.impromptu

import backend.yappplus.gathering.application.GatheringPhotoReservation
import backend.yappplus.gathering.application.GatheringPhotoUploadSpec
import backend.yappplus.impromptu.application.ImpromptuAlreadyParticipatingException
import backend.yappplus.impromptu.ImpromptuRecordDraft
import backend.yappplus.impromptu.application.ImpromptuParticipantRequiredException
import backend.yappplus.impromptu.application.ImpromptuCancellationConflictException
import backend.yappplus.impromptu.application.ImpromptuHostCannotCancelException
import backend.yappplus.impromptu.application.ImpromptuCreationPort
import backend.yappplus.impromptu.application.ImpromptuEditConflictException
import backend.yappplus.impromptu.application.ImpromptuHostRequiredException
import backend.yappplus.impromptu.application.ImpromptuNotFoundException
import backend.yappplus.impromptu.application.ImpromptuReopenConflictException
import backend.yappplus.impromptu.application.ImpromptuRecruitmentClosedException
import backend.yappplus.impromptu.application.ImpromptuUnavailableException
import backend.yappplus.impromptu.application.InvalidImpromptuPhotoException
import backend.yappplus.impromptu.application.JoinImpromptuPort
import backend.yappplus.notification.persistence.NotificationMutationGate
import backend.yappplus.user.UserId
import backend.yappplus.user.application.MemberApprovalRequiredException
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionException
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

@Repository
internal class PostgresImpromptuCreationAdapter(
    private val jdbc: JdbcTemplate,
    manager: PlatformTransactionManager,
    private val clock: Clock,
    private val scheduleNotifications: ImpromptuScheduleNotifications,
) : ImpromptuCreationPort, JoinImpromptuPort {
    private val writes = TransactionTemplate(manager)

    override fun reserve(host: UserId, reservation: GatheringPhotoReservation, recordImpromptuId: Long?) {
        write {
            requireApprovedMember(host)
            val table = uploadTable(recordImpromptuId)
            val scopeColumn = if (recordImpromptuId == null) "" else ", record_impromptu_id"
            val scopeValue = if (recordImpromptuId == null) "" else ", ?"
            recordImpromptuId?.let { requireRecordAccess(host, it, lock = true) }
            jdbc.update(
                """
                INSERT INTO $table
                    (reference, owner_user_id, content_type, size_bytes, checksum_sha256, expires_at$scopeColumn)
                VALUES (?, ?, ?, ?, ?, ?$scopeValue)
                """.trimIndent(),
                reservation.reference, host.value, reservation.spec.contentType, reservation.spec.sizeBytes,
                reservation.spec.checksumSha256, reservation.expiresAt.atOffset(ZoneOffset.UTC),
                *listOfNotNull(recordImpromptuId).toTypedArray(),
            )
        }
    }

    override fun findReservation(
        host: UserId, reference: String, now: Instant, recordImpromptuId: Long?,
    ): GatheringPhotoReservation? = database {
        jdbc.query(
            """
            SELECT content_type, size_bytes, checksum_sha256, expires_at
            FROM ${uploadTable(recordImpromptuId)}
            WHERE reference = ? AND owner_user_id = ? AND expires_at > ? ${uploadScope(recordImpromptuId)}
            """.trimIndent(),
            { row, _ ->
                GatheringPhotoReservation(
                    reference, GatheringPhotoUploadSpec(row.getString(1), row.getLong(2), row.getString(3)),
                    row.getObject(4, OffsetDateTime::class.java).toInstant(),
                )
            },
            reference, host.value, now.atOffset(ZoneOffset.UTC), *listOfNotNull(recordImpromptuId).toTypedArray(),
        ).singleOrNull()
    }

    override fun create(host: UserId, draft: ImpromptuDraft, verified: GatheringPhotoReservation): Long = write {
        requireApprovedMember(host)
        val now = clock.instant().atOffset(ZoneOffset.UTC)
        draft.requireOpenAt(now.toInstant())
        consumeReservation(host, verified, now)
        val id = requireNotNull(jdbc.queryForObject(
            """
            INSERT INTO impromptu
                (host_user_id, title, body, thumbnail_reference, capacity, starts_date, starts_time,
                 recruitment_deadline_at, open_chat_url, created_at, updated_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING id
            """.trimIndent(),
            Long::class.java,
            host.value, draft.title, draft.body, verified.reference, draft.capacity, draft.startsDate,
            draft.startsTime, draft.recruitmentDeadline.atOffset(ZoneOffset.UTC),
            draft.openChatUrl?.takeUnless(String::isBlank), now, now,
        ))
        jdbc.update(
            "INSERT INTO impromptu_participants (impromptu_id, user_id, joined_at) VALUES (?, ?, ?)",
            id, host.value, now,
        )
        id
    }

    override fun edit(host: UserId, id: Long, draft: ImpromptuDraft, verify: (String, Instant) -> GatheringPhotoReservation) {
        val before = database { findHostedImpromptu(id, host, lock = false) }
        val now = clock.instant()
        before.checkEdit(draft, before.scheduleDiffers(draft), now)
        val verified = draft.thumbnailReference?.takeUnless { it == before.thumbnail }?.let { verify(it, now) }
        write { saveEdit(host, id, draft, verified) }
    }

    override fun closeRecruitment(host: UserId, id: Long) {
        write {
            requireApprovedMember(host)
            val current = findHostedImpromptu(id, host, lock = true)
            val now = clock.instant().truncatedTo(ChronoUnit.MICROS)
            if (now >= current.deadline) throw ImpromptuRecruitmentClosedException()
            if (current.manuallyClosedAt == null) {
                val closedAt = now.atOffset(ZoneOffset.UTC)
                jdbc.update(
                    "UPDATE impromptu SET manually_closed_at = ?, updated_at = ? WHERE id = ?",
                    closedAt, closedAt, id,
                )
            }
        }
    }

    override fun join(userId: UserId, impromptuId: Long) {
        write {
            NotificationMutationGate.actor(jdbc)
            requireApprovedMember(userId)
            val recruitment = jdbc.query(
                """
                SELECT host_user_id, starts_date, starts_time,
                       COALESCE(manually_closed_at, recruitment_deadline_at) AS closes_at
                FROM impromptu
                WHERE id = ? AND deleted_at IS NULL AND host_ineligible_at IS NULL AND admin_hidden_at IS NULL
                FOR UPDATE
                """.trimIndent(),
                { row, _ ->
                    Recruitment(
                        row.getLong("host_user_id"),
                        impromptuStartBoundary(
                            row.getObject("starts_date", LocalDate::class.java),
                            row.getObject("starts_time", LocalTime::class.java),
                        ),
                        row.getObject("closes_at", OffsetDateTime::class.java).toInstant(),
                    )
                }, impromptuId,
            ).singleOrNull() ?: throw ImpromptuNotFoundException()
            val hostAndParticipation = requireNotNull(jdbc.queryForObject(
                """
                SELECT deleted_at IS NULL AS host_active, EXISTS (
                    SELECT 1 FROM impromptu_participants
                    WHERE impromptu_id = ? AND user_id = ? AND cancelled_at IS NULL
                ) AS already_joined
                FROM users WHERE id = ?
                """.trimIndent(),
                { row, _ -> row.getBoolean("host_active") to row.getBoolean("already_joined") },
                impromptuId, userId.value, recruitment.hostId,
            ))
            val (hostActive, alreadyJoined) = hostAndParticipation
            if (!hostActive) throw ImpromptuNotFoundException()
            if (alreadyJoined) throw ImpromptuAlreadyParticipatingException()
            val now = clock.instant()
            if (now >= recruitment.closesAt || now >= recruitment.startsAt) throw ImpromptuRecruitmentClosedException()
            val changed = jdbc.update(
                """
                INSERT INTO impromptu_participants (impromptu_id, user_id, joined_at)
                VALUES (?, ?, ?)
                ON CONFLICT (impromptu_id, user_id) DO UPDATE
                    SET joined_at = EXCLUDED.joined_at, cancelled_at = NULL
                    WHERE impromptu_participants.cancelled_at IS NOT NULL
                """.trimIndent(),
                impromptuId, userId.value, now.atOffset(ZoneOffset.UTC),
            )
            if (changed == 0) throw ImpromptuAlreadyParticipatingException()
        }
    }

    private data class Recruitment(val hostId: Long, val startsAt: Instant, val closesAt: Instant)

    override fun delete(host: UserId, id: Long) {
        write {
            requireApprovedMember(host)
            val (hostId, deleted) = jdbc.query(
                """
                SELECT i.host_user_id, i.deleted_at IS NOT NULL AS deleted
                FROM impromptu i JOIN users u ON u.id = i.host_user_id
                WHERE i.id = ? AND i.admin_hidden_at IS NULL AND i.host_ineligible_at IS NULL
                    AND u.deleted_at IS NULL
                FOR UPDATE OF i
                """.trimIndent(),
                { row, _ -> row.getLong("host_user_id") to row.getBoolean("deleted") }, id,
            ).singleOrNull() ?: throw ImpromptuNotFoundException()
            if (hostId != host.value) {
                if (deleted) throw ImpromptuNotFoundException()
                throw ImpromptuHostRequiredException()
            }
            if (!deleted) {
                jdbc.update("UPDATE impromptu SET deleted_at = ? WHERE id = ?", clock.instant().atOffset(ZoneOffset.UTC), id)
            }
        }
    }

    override fun reopenRecruitment(host: UserId, id: Long, recruitment: ImpromptuRecruitment) {
        write {
            requireApprovedMember(host)
            val current = findHostedImpromptu(id, host, lock = true)
            val now = clock.instant().truncatedTo(ChronoUnit.MICROS)
            if (now >= impromptuStartBoundary(current.date, current.time) || !current.isClosedAt(now)) {
                throw ImpromptuReopenConflictException()
            }
            recruitment.requireOpenAt(now)
            recruitment.requireWithinSchedule(current.date, current.time)
            jdbc.update(
                """
                UPDATE impromptu SET recruitment_deadline_at = ?, capacity = ?, updated_at = ?,
                    manually_closed_at = NULL, closed_by_staff_id = NULL
                WHERE id = ?
                """.trimIndent(),
                recruitment.deadline.atOffset(ZoneOffset.UTC), recruitment.capacity, now.atOffset(ZoneOffset.UTC), id,
            )
        }
    }

    private fun saveEdit(host: UserId, id: Long, draft: ImpromptuDraft, verified: GatheringPhotoReservation?) {
        NotificationMutationGate.actor(jdbc)
        requireApprovedMember(host)
        // Participation and recruitment mutations must lock this same root before writing.
        val current = findHostedImpromptu(id, host, lock = true)
        val scheduleChanged = current.scheduleDiffers(draft)
        val savedAt = clock.instant()
        current.checkEdit(draft, scheduleChanged, savedAt)
        val thumbnail = draft.thumbnailReference ?: current.thumbnail
        if (current.thumbnail != thumbnail) {
            consumeReservation(host, verified ?: throw ImpromptuEditConflictException(), savedAt.atOffset(ZoneOffset.UTC))
        }
        jdbc.update(
            """
            UPDATE impromptu SET title = ?, body = ?, thumbnail_reference = ?, starts_date = ?, starts_time = ?,
                recruitment_deadline_at = ?, capacity = ?, open_chat_url = ?, updated_at = ?
            WHERE id = ?
            """.trimIndent(),
            draft.title, draft.body, thumbnail, draft.startsDate, draft.startsTime,
            draft.recruitmentDeadline.atOffset(ZoneOffset.UTC), draft.capacity,
            draft.openChatUrl?.takeUnless(String::isBlank), savedAt.atOffset(ZoneOffset.UTC), id,
        )
        if (scheduleChanged) scheduleNotifications.enqueue(id, draft, savedAt)
    }

    private fun findHostedImpromptu(id: Long, host: UserId, lock: Boolean): HostedImpromptu {
        val lockClause = if (lock) "FOR UPDATE" else ""
        val current = jdbc.query(
            """
            SELECT host_user_id, thumbnail_reference, starts_date, starts_time, recruitment_deadline_at,
                   capacity, manually_closed_at
            FROM impromptu WHERE id = ? AND deleted_at IS NULL AND admin_hidden_at IS NULL
                AND host_ineligible_at IS NULL $lockClause
            """.trimIndent(),
            { row, _ ->
                HostedImpromptu(
                    row.getLong("host_user_id"), row.getString("thumbnail_reference"),
                    row.getObject("starts_date", LocalDate::class.java), row.getObject("starts_time", LocalTime::class.java),
                    row.getObject("recruitment_deadline_at", OffsetDateTime::class.java).toInstant(),
                    row.getInt("capacity"), row.getObject("manually_closed_at", OffsetDateTime::class.java)?.toInstant(),
                )
            }, id,
        ).singleOrNull() ?: throw ImpromptuNotFoundException()
        if (current.hostId != host.value) throw ImpromptuHostRequiredException()
        return current
    }

    private data class HostedImpromptu(
        val hostId: Long,
        val thumbnail: String,
        val date: LocalDate,
        val time: LocalTime?,
        val deadline: Instant,
        val capacity: Int,
        val manuallyClosedAt: Instant?,
    ) {
        fun scheduleDiffers(draft: ImpromptuDraft): Boolean = date != draft.startsDate || time != draft.startsTime

        fun isClosedAt(now: Instant): Boolean = now >= (manuallyClosedAt ?: deadline)

        fun checkEdit(draft: ImpromptuDraft, scheduleChanged: Boolean, now: Instant) {
            if (now >= impromptuStartBoundary(date, time)) throw ImpromptuEditConflictException()
            if (manuallyClosedAt != null || now >= deadline) {
                if (scheduleChanged || deadline != draft.recruitmentDeadline || capacity != draft.capacity) {
                    throw ImpromptuEditConflictException()
                }
            } else {
                draft.requireOpenAt(now)
            }
        }
    }

    override fun cancelParticipation(userId: UserId, id: Long) {
        write {
            NotificationMutationGate.actor(jdbc)
            requireApprovedMember(userId)
            val recruitment = jdbc.query(
                """
                SELECT i.host_user_id, i.starts_date, i.starts_time,
                       COALESCE(i.manually_closed_at, i.recruitment_deadline_at) AS closes_at
                FROM impromptu i JOIN users u ON u.id = i.host_user_id
                WHERE i.id = ? AND i.deleted_at IS NULL AND i.host_ineligible_at IS NULL
                    AND i.admin_hidden_at IS NULL AND u.deleted_at IS NULL
                FOR UPDATE OF i
                """.trimIndent(),
                { row, _ ->
                    CancellationState(
                        row.getLong("host_user_id"),
                        impromptuStartBoundary(
                            row.getObject("starts_date", LocalDate::class.java),
                            row.getObject("starts_time", LocalTime::class.java),
                        ),
                        row.getObject("closes_at", OffsetDateTime::class.java).toInstant(),
                    )
                }, id,
            ).singleOrNull() ?: throw ImpromptuNotFoundException()

            if (recruitment.hostId == userId.value) throw ImpromptuHostCannotCancelException()
            val now = clock.instant()
            if (now >= recruitment.closesAt || now >= recruitment.startsAt) {
                throw ImpromptuCancellationConflictException("Impromptu recruitment is closed.")
            }
            val updated = jdbc.update(
                """
                UPDATE impromptu_participants SET cancelled_at = ?
                WHERE impromptu_id = ? AND user_id = ? AND cancelled_at IS NULL
                """.trimIndent(),
                now.atOffset(ZoneOffset.UTC), id, userId.value,
            )
            if (updated == 0) throw ImpromptuCancellationConflictException("No active participation to cancel.")
            jdbc.update(
                "DELETE FROM impromptu_records WHERE impromptu_id = ? AND author_user_id = ?",
                id, userId.value,
            )
        }
    }

    private data class CancellationState(val hostId: Long, val startsAt: Instant, val closesAt: Instant)

    override fun requireRecordAccess(author: UserId, id: Long) = database {
        requireRecordAccess(author, id, lock = false)
    }

    private fun requireRecordAccess(author: UserId, id: Long, lock: Boolean) {
        val locking = if (lock) "FOR UPDATE OF i" else ""
        jdbc.query(
            """
            SELECT i.id FROM impromptu i JOIN users u ON u.id = i.host_user_id
            WHERE i.id = ? AND i.deleted_at IS NULL AND i.host_ineligible_at IS NULL
                AND i.admin_hidden_at IS NULL AND u.deleted_at IS NULL
            $locking
            """.trimIndent(),
            { row, _ -> row.getLong(1) }, id,
        ).singleOrNull() ?: throw ImpromptuNotFoundException()

        // Run after acquiring the root lock so a concurrent cancellation is visible.
        val active = jdbc.queryForObject(
            """
            SELECT EXISTS (SELECT 1 FROM impromptu_participants
            WHERE impromptu_id = ? AND user_id = ? AND cancelled_at IS NULL)
            """.trimIndent(),
            Boolean::class.java, id, author.value,
        ) == true
        if (!active) throw ImpromptuParticipantRequiredException()
    }

    override fun createRecord(
        author: UserId, id: Long, draft: ImpromptuRecordDraft, verified: List<GatheringPhotoReservation>,
    ): Long = write {
        requireApprovedMember(author)
        requireRecordAccess(author, id, lock = true)
        val now = clock.instant().atOffset(ZoneOffset.UTC)
        verified.forEach { consumeReservation(author, it, now, id) }
        requireNotNull(jdbc.query(
            { connection ->
                connection.prepareStatement(
                    """
                    INSERT INTO impromptu_records (impromptu_id, author_user_id, body, photo_references, created_at)
                    VALUES (?, ?, ?, ?, ?) RETURNING id
                    """.trimIndent(),
                ).apply {
                    setLong(1, id)
                    setLong(2, author.value)
                    setString(3, draft.body)
                    setArray(4, connection.createArrayOf("text", draft.photoReferences.toTypedArray()))
                    setObject(5, now)
                }
            },
            { row, _ -> row.getLong(1) },
        ).singleOrNull())
    }

    private fun uploadTable(recordImpromptuId: Long?) =
        if (recordImpromptuId == null) "impromptu_thumbnail_uploads" else "impromptu_record_photo_uploads"

    private fun uploadScope(recordImpromptuId: Long?) =
        if (recordImpromptuId == null) "" else "AND record_impromptu_id = ?"

    private fun consumeReservation(
        host: UserId, verified: GatheringPhotoReservation, now: OffsetDateTime, recordImpromptuId: Long? = null,
    ) {
        val consumed = jdbc.update(
            """
            DELETE FROM ${uploadTable(recordImpromptuId)}
            WHERE reference = ? AND owner_user_id = ? AND expires_at > ?
              AND content_type = ? AND size_bytes = ? AND checksum_sha256 = ? ${uploadScope(recordImpromptuId)}
            """.trimIndent(),
            verified.reference, host.value, now, verified.spec.contentType, verified.spec.sizeBytes,
            verified.spec.checksumSha256, *listOfNotNull(recordImpromptuId).toTypedArray(),
        )
        if (consumed != 1) throw InvalidImpromptuPhotoException()
    }

    private fun requireApprovedMember(userId: UserId) {
        val eligible = jdbc.query(
            """
            SELECT u.id FROM users u JOIN members m ON m.user_id = u.id
            WHERE u.id = ? AND u.deleted_at IS NULL AND m.review_status = 'APPROVED'
            FOR SHARE OF u, m
            """.trimIndent(),
            { row, _ -> row.getLong(1) }, userId.value,
        ).isNotEmpty()
        if (!eligible) throw MemberApprovalRequiredException()
    }

    private fun <T : Any> write(block: () -> T): T = database { requireNotNull(writes.execute { block() }) }

    private inline fun <T> database(block: () -> T): T = try {
        block()
    } catch (failure: DataAccessException) {
        throw ImpromptuUnavailableException(failure)
    } catch (failure: TransactionException) {
        throw ImpromptuUnavailableException(failure)
    }
}
