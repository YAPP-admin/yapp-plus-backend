package backend.yappplus.impromptu

import backend.yappplus.gathering.application.GatheringPhotoReservation
import backend.yappplus.gathering.application.GatheringPhotoUploadSpec
import backend.yappplus.impromptu.application.ImpromptuCreationPort
import backend.yappplus.impromptu.application.ImpromptuUnavailableException
import backend.yappplus.impromptu.application.InvalidImpromptuPhotoException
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
import java.time.OffsetDateTime
import java.time.ZoneOffset

@Repository
internal class PostgresImpromptuCreationAdapter(
    private val jdbc: JdbcTemplate,
    manager: PlatformTransactionManager,
    private val clock: Clock,
) : ImpromptuCreationPort {
    private val writes = TransactionTemplate(manager)

    override fun reserve(host: UserId, reservation: GatheringPhotoReservation) {
        write {
            requireApprovedHost(host)
            jdbc.update(
                """
                INSERT INTO impromptu_thumbnail_uploads
                    (reference, owner_user_id, content_type, size_bytes, checksum_sha256, expires_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """.trimIndent(),
                reservation.reference, host.value, reservation.spec.contentType, reservation.spec.sizeBytes,
                reservation.spec.checksumSha256, reservation.expiresAt.atOffset(ZoneOffset.UTC),
            )
        }
    }

    override fun findReservation(host: UserId, reference: String, now: Instant): GatheringPhotoReservation? = database {
        jdbc.query(
            """
            SELECT content_type, size_bytes, checksum_sha256, expires_at
            FROM impromptu_thumbnail_uploads
            WHERE reference = ? AND owner_user_id = ? AND expires_at > ?
            """.trimIndent(),
            { row, _ ->
                GatheringPhotoReservation(
                    reference, GatheringPhotoUploadSpec(row.getString(1), row.getLong(2), row.getString(3)),
                    row.getObject(4, OffsetDateTime::class.java).toInstant(),
                )
            },
            reference, host.value, now.atOffset(ZoneOffset.UTC),
        ).singleOrNull()
    }

    override fun create(host: UserId, draft: ImpromptuDraft, verified: GatheringPhotoReservation): Long = write {
        requireApprovedHost(host)
        val now = clock.instant().atOffset(ZoneOffset.UTC)
        draft.requireOpenAt(now.toInstant())
        val consumed = jdbc.update(
            """
            DELETE FROM impromptu_thumbnail_uploads
            WHERE reference = ? AND owner_user_id = ? AND expires_at > ?
              AND content_type = ? AND size_bytes = ? AND checksum_sha256 = ?
            """.trimIndent(),
            verified.reference, host.value, now, verified.spec.contentType, verified.spec.sizeBytes,
            verified.spec.checksumSha256,
        )
        if (consumed != 1) throw InvalidImpromptuPhotoException()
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

    private fun requireApprovedHost(host: UserId) {
        val eligible = jdbc.query(
            """
            SELECT u.id FROM users u JOIN members m ON m.user_id = u.id
            WHERE u.id = ? AND u.deleted_at IS NULL AND m.review_status = 'APPROVED'
            FOR SHARE OF u, m
            """.trimIndent(),
            { row, _ -> row.getLong(1) }, host.value,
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
