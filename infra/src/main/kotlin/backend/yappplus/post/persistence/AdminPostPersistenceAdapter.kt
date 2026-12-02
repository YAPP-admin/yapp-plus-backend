package backend.yappplus.post.persistence

import backend.yappplus.notification.application.POST_NOTIFICATION_CONTENT
import backend.yappplus.post.AssignmentAudience
import backend.yappplus.post.AssignmentPostDetails
import backend.yappplus.post.AudienceGroup
import backend.yappplus.post.GroupAudience
import backend.yappplus.post.Post
import backend.yappplus.post.PostAudience
import backend.yappplus.post.PostCategoryCode
import backend.yappplus.post.PostId
import backend.yappplus.post.PostImageMetadata
import backend.yappplus.post.application.AdminPostDetail
import backend.yappplus.post.application.AdminPostListItem
import backend.yappplus.post.application.AdminPostNotFoundException
import backend.yappplus.post.application.AdminPostPort
import backend.yappplus.post.application.AdminPostRecipient
import backend.yappplus.post.application.AdminPostRecipientPage
import backend.yappplus.post.application.CleanupPostImage
import backend.yappplus.post.application.EligiblePostRecipient
import backend.yappplus.post.application.PersistAdminPostCommand
import backend.yappplus.post.application.PersistAdminPostUpdateCommand
import backend.yappplus.post.application.PostIdempotencyConflictException
import backend.yappplus.post.application.PostImageUploadStatus
import backend.yappplus.post.application.PostImageDeletionJob
import backend.yappplus.post.application.PostQueryUnavailableException
import backend.yappplus.post.application.PostQueryFailedException
import backend.yappplus.post.application.PostListCursor
import backend.yappplus.post.application.RecipientCursor
import backend.yappplus.post.application.StoredPostImage
import backend.yappplus.staff.StaffId
import backend.yappplus.user.GenerationId
import backend.yappplus.user.Position
import org.springframework.dao.DataAccessException
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.dao.RecoverableDataAccessException
import org.springframework.dao.TransientDataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.jdbc.support.GeneratedKeyHolder
import org.springframework.jdbc.support.KeyHolder
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate

@Repository
internal class AdminPostPersistenceAdapter(private val jdbc: JdbcTemplate) : AdminPostPort {
    override fun generationExists(generationId: Long): Boolean =
        (jdbc.queryForObject("SELECT COUNT(*) FROM generations WHERE id = ?", Long::class.java, generationId) ?: 0) > 0

    override fun findCreatedPostId(
        generationId: Long,
        actorStaffId: Long,
        idempotencyKey: String,
        requestFingerprint: String,
    ): Long? {
        val prior = findCreationRequest(generationId, actorStaffId, idempotencyKey) ?: return null
        if (prior.second != requestFingerprint || prior.third) throw PostIdempotencyConflictException()
        return prior.first
    }

    @Transactional
    override fun findCreatedPostIdAfterValidationFailure(
        generationId: Long,
        actorStaffId: Long,
        idempotencyKey: String,
        requestFingerprint: String,
    ): Long? {
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", { _, _ -> Unit },
            "$generationId:$actorStaffId:$idempotencyKey")
        return findCreatedPostId(generationId, actorStaffId, idempotencyKey, requestFingerprint)
    }

    override fun registerImage(image: StoredPostImage, expiresAt: Instant, cleanupAfter: Instant) {
        try {
            jdbc.update(
                """INSERT INTO post_image_uploads
                    (storage_key, generation_id, owner_staff_id, original_filename, expected_content_type,
                     expected_size_bytes, expected_checksum_sha256, status, upload_expires_at, cleanup_after)
                    VALUES (?, ?, ?, ?, ?, ?, ?, 'PENDING', ?, ?)""".trimIndent(),
                image.imageKey, image.generationId, image.ownerStaffId, image.originalFilename, image.contentType,
                image.expectedSizeBytes, image.expectedChecksumSha256, Timestamp.from(expiresAt), Timestamp.from(cleanupAfter),
            )
        } catch (exception: org.springframework.dao.DuplicateKeyException) {
            throw backend.yappplus.post.application.PostImageConflictException("The image key already exists.")
        }
    }

    override fun findImagesForUpdate(imageKeys: Set<String>): List<StoredPostImage> {
        if (imageKeys.isEmpty()) return emptyList()
        val placeholders = imageKeys.joinToString(",") { "?" }
        return jdbc.query(
            """SELECT storage_key, generation_id, owner_staff_id, original_filename, expected_content_type,
                      expected_size_bytes, expected_checksum_sha256, status
               FROM post_image_uploads WHERE storage_key IN ($placeholders)""".trimIndent(),
            imageRowMapper,
            *imageKeys.toTypedArray(),
        )
    }

    override fun findEligibleRecipients(generationId: Long, audience: PostAudience): List<EligiblePostRecipient> {
        val candidate: Pair<String, List<Any>> = when (audience) {
            is AssignmentAudience -> {
                val positions = audience.positions.map(Position::name)
                val placeholders = positions.joinToString(",") { "?" }
                """SELECT DISTINCT m.user_id FROM memberships m JOIN members member ON member.user_id = m.user_id
                    WHERE member.review_status = 'APPROVED' AND m.generation_id = ?
                      AND (m.status = 'STAFF' OR (m.status = 'PLAYER' AND m.position IN ($placeholders)))""".trimIndent() to
                    listOf(generationId) + positions
            }
            is GroupAudience -> when (audience.target) {
                AudienceGroup.PLAYER -> """SELECT DISTINCT m.user_id FROM memberships m JOIN members member ON member.user_id = m.user_id
                    WHERE member.review_status = 'APPROVED' AND m.generation_id = ? AND m.status IN ('PLAYER', 'STAFF')""".trimIndent() to listOf(generationId)
                AudienceGroup.COMPLETED_MEMBER -> """SELECT DISTINCT m.user_id FROM memberships m JOIN members member ON member.user_id = m.user_id
                    WHERE member.review_status = 'APPROVED' AND (m.status = 'COMPLETED_MEMBER' OR EXISTS (
                      SELECT 1 FROM membership_status_histories h WHERE h.membership_id = m.id AND h.changed_status = 'COMPLETED_MEMBER'))""".trimIndent() to emptyList()
                AudienceGroup.OB -> """SELECT DISTINCT m.user_id FROM memberships m JOIN members member ON member.user_id = m.user_id
                    WHERE member.review_status = 'APPROVED' AND (m.status = 'OB' OR EXISTS (
                      SELECT 1 FROM membership_status_histories h WHERE h.membership_id = m.id AND h.changed_status = 'OB'))""".trimIndent() to emptyList()
                AudienceGroup.ALL_USERS -> """SELECT DISTINCT member.user_id
                    FROM members member
                    WHERE member.review_status = 'APPROVED'
                      AND ${PostAccessSql.notWithdrawn("member.user_id")}""".trimIndent() to emptyList()
            }
        }
        val (candidateSql, arguments) = candidate
        val snapshot: Pair<String, List<Any>> = when (audience) {
            is AssignmentAudience -> "AND m.generation_id = ?" to listOf(generationId)
            is GroupAudience -> when (audience.target) {
                AudienceGroup.PLAYER -> "AND m.generation_id = ?" to listOf(generationId)
                AudienceGroup.COMPLETED_MEMBER -> """AND (m.status = 'COMPLETED_MEMBER' OR EXISTS (
                    SELECT 1 FROM membership_status_histories h WHERE h.membership_id = m.id AND h.changed_status = 'COMPLETED_MEMBER'))""".trimIndent() to emptyList()
                AudienceGroup.OB -> """AND (m.status = 'OB' OR EXISTS (
                    SELECT 1 FROM membership_status_histories h WHERE h.membership_id = m.id AND h.changed_status = 'OB'))""".trimIndent() to emptyList()
                AudienceGroup.ALL_USERS -> "" to emptyList()
            }
        }
        val (snapshotFilter, snapshotArguments) = snapshot
        val sql = """WITH candidates AS ($candidateSql)
            SELECT u.id, u.name, latest.number, latest.position
            FROM candidates c
            JOIN users u ON u.id = c.user_id
            LEFT JOIN LATERAL (
                SELECT g.number, m.position
                FROM memberships m
                JOIN generations g ON g.id = m.generation_id
                WHERE m.user_id = u.id $snapshotFilter
                ORDER BY g.number DESC, m.id DESC
                LIMIT 1
            ) latest ON TRUE
            WHERE u.deleted_at IS NULL AND ${PostAccessSql.notWithdrawn("u.id")}
            ORDER BY u.id""".trimIndent()
        return jdbc.query(sql, recipientSnapshotMapper, *(arguments + snapshotArguments).toTypedArray())
    }

    @Transactional
    override fun create(command: PersistAdminPostCommand): Long {
        val post = command.post
        jdbc.query(
            "SELECT pg_advisory_xact_lock(hashtextextended(?, 0))",
            { _, _ -> Unit },
            "${post.generationId.value}:${post.authorStaffId.value}:${command.idempotencyKey}",
        )
        val prior = findCreationRequest(post.generationId.value, post.authorStaffId.value, command.idempotencyKey)
        if (prior != null) {
            if (prior.second != command.requestFingerprint || prior.third) throw PostIdempotencyConflictException()
            return prior.first
        }

        // The same SELECT result is used for publication and push recipients.
        val recipients = findEligibleRecipients(post.generationId.value, post.audience).distinctBy { it.userId }
        if (recipients.isEmpty()) throw backend.yappplus.post.application.EmptyPostAudienceException()

        val keyHolder: KeyHolder = GeneratedKeyHolder()
        jdbc.update({ connection ->
            connection.prepareStatement(
                """INSERT INTO posts
                    (generation_id, author_staff_id, visibility_audience_set_id, category_code, audience_kind,
                     audience_group, title, content_markdown, published_at, created_at, updated_at)
                    VALUES (?, ?, NULL, ?, ?, ?, ?, ?, ?, ?, ?)""".trimIndent(),
                arrayOf("id"),
            ).apply {
                setLong(1, post.generationId.value)
                setLong(2, post.authorStaffId.value)
                setString(3, post.categoryCode.value)
                setString(4, if (post.audience is AssignmentAudience) "POSITIONS" else "GROUP")
                setString(5, (post.audience as? GroupAudience)?.target?.name)
                setString(6, post.title)
                setString(7, post.contentMarkdown)
                setTimestamp(8, Timestamp.from(post.publishedAt))
                setTimestamp(9, Timestamp.from(post.createdAt))
                setTimestamp(10, Timestamp.from(post.updatedAt))
            }
        }, keyHolder)
        val postId = requireNotNull(keyHolder.key).toLong()
        insertPostChildren(postId, post, recipients)
        val pushPayload = backend.yappplus.notification.application.NotificationPushPolicy.post(post.categoryCode.value, post.title, post.assignmentDetails?.deadlineDate)
        val pushJobId = jdbc.queryForObject(
            """INSERT INTO post_push_jobs(post_id,title_at_publish,status,created_at,recipient_count,push_heading_at_publish,push_body_at_publish)
               VALUES (?,?,'QUEUED',?,?,?,?) RETURNING id""".trimIndent(),
            Long::class.java, postId, post.title, Timestamp.from(post.publishedAt), recipients.size, pushPayload.title, pushPayload.body,
        )!!
        recipients.forEach { recipient ->
            jdbc.update("INSERT INTO post_push_recipients(job_id,user_id) VALUES (?,?)", pushJobId, recipient.userId)
            jdbc.update("""INSERT INTO notification_recipients(post_id,user_id,created_at,content_at_create)
                VALUES (?,?,?,?)""".trimIndent(), postId, recipient.userId, Timestamp.from(post.publishedAt), POST_NOTIFICATION_CONTENT)
        }
        jdbc.update(
            "INSERT INTO post_creation_requests (generation_id, actor_staff_id, idempotency_key, request_fingerprint, post_id) VALUES (?, ?, ?, ?, ?)",
            post.generationId.value, post.authorStaffId.value, command.idempotencyKey, command.requestFingerprint, postId,
        )
        return postId
    }

    override fun findPost(generationId: Long, postId: Long): Post? = readPostQuery { loadPost(generationId, postId) }

    @Transactional
    override fun update(command: PersistAdminPostUpdateCommand) {
        val postId = requireNotNull(command.post.id).value
        val updated = jdbc.update(
            "UPDATE posts SET title = ?, content_markdown = ?, updated_at = ? WHERE id = ? AND generation_id = ? AND deleted_at IS NULL",
            command.post.title, command.post.contentMarkdown, Timestamp.from(command.post.updatedAt), postId, command.post.generationId.value,
        )
        if (updated == 0) throw AdminPostNotFoundException(postId)
        jdbc.update("DELETE FROM post_images WHERE post_id = ?", postId)
        insertImages(postId, command.post.images)
        if (command.newlyAttachedImageKeys.isNotEmpty()) {
            attachImages(command.newlyAttachedImageKeys, postId)
        }
        if (command.detachedImageKeys.isNotEmpty()) {
            updateImageStatuses(command.detachedImageKeys, "DETACHED", null, command.cleanupAfter)
        }
    }

    @Transactional
    override fun deletePost(generationId: Long, postId: Long, actorStaffId: Long, deletedAt: Instant): List<PostImageDeletionJob> {
        backend.yappplus.notification.persistence.NotificationMutationGate.actor(jdbc)
        val active = jdbc.query(
            "SELECT deleted_at FROM posts WHERE generation_id = ? AND id = ? FOR UPDATE",
            { rs, _ -> rs.getTimestamp(1) == null }, generationId, postId,
        ).singleOrNull() ?: throw AdminPostNotFoundException(postId)
        if (active) {
            jdbc.update(
                "UPDATE posts SET deleted_at = ?, deleted_by_staff_id = ? WHERE id = ?",
                Timestamp.from(deletedAt), actorStaffId, postId,
            )
            jdbc.update("""UPDATE post_push_jobs SET status='CANCELED',finalized_at=?
                WHERE post_id=? AND status IN ('QUEUED','SENDING','RETRY_PENDING','NO_DEVICES')""".trimIndent(), Timestamp.from(deletedAt), postId)
            jdbc.update("""UPDATE post_push_deliveries d SET status='CANCELED',next_attempt_at=NULL,
                lease_owner=NULL,lease_until=NULL,cancellation_requested_at=?
                FROM post_push_jobs j WHERE d.job_id=j.id AND j.post_id=? AND d.status IN ('PENDING','RETRY_PENDING')""".trimIndent(),
                Timestamp.from(deletedAt), postId)
            jdbc.update("""UPDATE post_push_deliveries d SET cancellation_requested_at=?
                FROM post_push_jobs j WHERE d.job_id=j.id AND j.post_id=? AND d.status='CLAIMED'""".trimIndent(),
                Timestamp.from(deletedAt), postId)
            jdbc.update(
                """INSERT INTO post_image_deletion_jobs (storage_key, post_id, upload_expires_at, next_check_at)
                   SELECT i.storage_key, i.post_id, COALESCE(u.upload_expires_at, ?), ?
                   FROM post_images i LEFT JOIN post_image_uploads u ON u.storage_key = i.storage_key
                   WHERE i.post_id = ? ON CONFLICT (storage_key) DO NOTHING""".trimIndent(),
                Timestamp.from(deletedAt), Timestamp.from(deletedAt), postId,
            )
        }
        return jdbc.query(
            """WITH due AS (SELECT storage_key FROM post_image_deletion_jobs
                   WHERE post_id = ? AND next_check_at <= ? AND (claimed_at IS NULL OR claimed_at < ?)
                   ORDER BY storage_key FOR UPDATE SKIP LOCKED)
               UPDATE post_image_deletion_jobs j SET claimed_at = ? FROM due
               WHERE j.storage_key = due.storage_key RETURNING j.storage_key, j.upload_expires_at""".trimIndent(),
            { rs, _ -> PostImageDeletionJob(rs.getString(1), rs.getTimestamp(2).toInstant()) },
            postId, Timestamp.from(deletedAt), Timestamp.from(deletedAt.minusSeconds(1800)), Timestamp.from(deletedAt),
        )
    }

    @Transactional
    override fun claimPostImageDeletionJobs(now: Instant, limit: Int): List<PostImageDeletionJob> = jdbc.query(
        """WITH due AS (SELECT storage_key FROM post_image_deletion_jobs
               WHERE next_check_at <= ? AND (claimed_at IS NULL OR claimed_at < ?)
               ORDER BY next_check_at, storage_key FOR UPDATE SKIP LOCKED LIMIT ?)
           UPDATE post_image_deletion_jobs j SET claimed_at = ? FROM due
           WHERE j.storage_key = due.storage_key RETURNING j.storage_key, j.upload_expires_at""".trimIndent(),
        { rs, _ -> PostImageDeletionJob(rs.getString(1), rs.getTimestamp(2).toInstant()) },
        Timestamp.from(now), Timestamp.from(now.minusSeconds(1800)), limit, Timestamp.from(now),
    )

    override fun markPostImageDeletionChecked(imageKey: String, checkedAt: Instant, nextCheckAt: Instant) {
        jdbc.update(
            "UPDATE post_image_deletion_jobs SET claimed_at = NULL, last_checked_at = ?, next_check_at = ?, last_error_at = NULL WHERE storage_key = ?",
            Timestamp.from(checkedAt), Timestamp.from(nextCheckAt), imageKey,
        )
    }

    override fun markPostImageDeletionFailed(imageKey: String, failedAt: Instant) {
        jdbc.update(
            """UPDATE post_image_deletion_jobs SET claimed_at = NULL, last_error_at = ?,
                   next_check_at = ?::timestamptz + (INTERVAL '5 minutes' * (1 << LEAST(attempt_count, 8))),
                   attempt_count = attempt_count + 1 WHERE storage_key = ?""".trimIndent(),
            Timestamp.from(failedAt), Timestamp.from(failedAt), imageKey,
        )
    }

    override fun countOverduePostImageDeletionJobs(now: Instant): Long = jdbc.queryForObject(
        "SELECT COUNT(*) FROM post_image_deletion_jobs WHERE next_check_at < ?",
        Long::class.java, Timestamp.from(now.minusSeconds(3600)),
    ) ?: 0L

    override fun countFailedPostImageDeletionJobs(): Long = jdbc.queryForObject(
        "SELECT COUNT(*) FROM post_image_deletion_jobs WHERE last_error_at IS NOT NULL",
        Long::class.java,
    ) ?: 0L

    override fun findPostList(generationId: Long, categoryCode: PostCategoryCode?, cursor: PostListCursor?, size: Int): List<AdminPostListItem> = readPostQuery {
        val conditions = mutableListOf("p.generation_id = ?", "p.deleted_at IS NULL")
        val args = mutableListOf<Any>(generationId)
        categoryCode?.let { conditions += "p.category_code = ?"; args += it.value }
        cursor?.let {
            conditions += "(p.published_at < ? OR (p.published_at = ? AND p.id < ?))"
            args += Timestamp.from(it.publishedAt); args += Timestamp.from(it.publishedAt); args += it.postId
        }
        args += size
        val sql = """SELECT p.id, p.title, p.category_code, p.created_at, p.audience_kind, p.audience_group,
                a.deadline_date,
                CASE WHEN p.audience_kind = 'GROUP' AND p.audience_group = 'ALL_USERS'
                    THEN (SELECT COUNT(*) FROM users u WHERE ${PostAccessSql.allUsersRecipient("u.id")})
                    ELSE (SELECT COUNT(*) FROM post_recipients r WHERE r.post_id = p.id AND ${PostAccessSql.notWithdrawn("r.user_id")}) END recipient_count,
                CASE WHEN p.audience_kind = 'GROUP' AND p.audience_group = 'ALL_USERS'
                    THEN (SELECT COUNT(*) FROM post_acknowledgements ack JOIN users u ON u.id = ack.user_id
                          WHERE ack.post_id = p.id AND ${PostAccessSql.allUsersRecipient("u.id")})
                    ELSE (SELECT COUNT(*) FROM post_acknowledgements ack JOIN post_recipients r
                          ON r.post_id = ack.post_id AND r.user_id = ack.user_id
                          WHERE ack.post_id = p.id AND ${PostAccessSql.notWithdrawn("r.user_id")}) END read_count
            FROM posts p LEFT JOIN assignment_post_details a ON a.post_id = p.id
            WHERE ${conditions.joinToString(" AND ")}
            ORDER BY p.published_at DESC, p.id DESC LIMIT ?""".trimIndent()
        val rows = jdbc.query(sql, { rs, _ ->
            PostListRow(rs.getLong("id"), rs.getString("title"), rs.getString("category_code"),
                rs.getTimestamp("created_at").toInstant(), rs.getObject("deadline_date", LocalDate::class.java),
                rs.getString("audience_kind"), rs.getString("audience_group"),
                rs.getLong("recipient_count"), rs.getLong("read_count"))
        }, *args.toTypedArray())
        val positions = loadAudiencePositions(rows.filter { it.audienceKind == "POSITIONS" }.map { it.id })
        rows.map { row ->
            AdminPostListItem(row.id, row.title, PostCategoryCode(row.categoryCode), row.createdAt, row.deadlineDate,
                audienceFor(row.audienceKind, row.audienceGroup, positions[row.id].orEmpty()), row.recipientCount, row.readCount)
        }
    }

    override fun countPosts(generationId: Long, categoryCode: PostCategoryCode?): Long = if (categoryCode == null) {
        jdbc.queryForObject("SELECT COUNT(*) FROM posts WHERE generation_id = ? AND deleted_at IS NULL", Long::class.java, generationId) ?: 0
    } else {
        jdbc.queryForObject("SELECT COUNT(*) FROM posts WHERE generation_id = ? AND category_code = ? AND deleted_at IS NULL", Long::class.java, generationId, categoryCode.value) ?: 0
    }

    override fun findPostDetail(generationId: Long, postId: Long): AdminPostDetail? = readPostQuery {
        val post = loadPost(generationId, postId) ?: return@readPostQuery null
        val counts = jdbc.queryForObject(
            """SELECT CASE WHEN p.audience_kind = 'GROUP' AND p.audience_group = 'ALL_USERS'
                    THEN (SELECT COUNT(*) FROM users u WHERE ${PostAccessSql.allUsersRecipient("u.id")})
                    ELSE (SELECT COUNT(*) FROM post_recipients r WHERE r.post_id = p.id AND ${PostAccessSql.notWithdrawn("r.user_id")}) END recipients,
                   CASE WHEN p.audience_kind = 'GROUP' AND p.audience_group = 'ALL_USERS'
                    THEN (SELECT COUNT(*) FROM post_acknowledgements ack JOIN users u ON u.id = ack.user_id
                          WHERE ack.post_id = p.id AND ${PostAccessSql.allUsersRecipient("u.id")})
                    ELSE (SELECT COUNT(*) FROM post_acknowledgements ack JOIN post_recipients r
                          ON r.post_id = ack.post_id AND r.user_id = ack.user_id
                          WHERE ack.post_id = p.id AND ${PostAccessSql.notWithdrawn("r.user_id")}) END reads
               FROM posts p WHERE p.id = ?""".trimIndent(),
            { rs, _ -> rs.getLong("recipients") to rs.getLong("reads") }, postId,
        )
        AdminPostDetail(post, counts.first, counts.second, emptyMap())
    }

    override fun findRecipients(generationId: Long, postId: Long, cursor: RecipientCursor?, asOf: Instant, size: Int): List<AdminPostRecipient> {
        if (jdbc.queryForObject("SELECT COUNT(*) FROM posts WHERE id = ? AND generation_id = ? AND deleted_at IS NULL", Long::class.java, postId, generationId) == 0L) {
            throw AdminPostNotFoundException(postId)
        }
        val allUsers = jdbc.queryForObject(
            "SELECT audience_kind = 'GROUP' AND audience_group = 'ALL_USERS' FROM posts WHERE id = ? AND deleted_at IS NULL", Boolean::class.java, postId,
        ) ?: false
        if (allUsers) return findRecipientPage(generationId, postId, cursor, asOf, size).items
        val asOfTimestamp = Timestamp.from(asOf)
        val conditions = mutableListOf<String>()
        val args = mutableListOf<Any>(asOfTimestamp)
        cursor?.let {
            if (it.readAt != null) {
                conditions += "((ack.acknowledged_at IS NOT NULL AND ack.acknowledged_at <= ? AND (ack.acknowledged_at > ? OR (ack.acknowledged_at = ? AND r.user_id > ?))) OR ack.acknowledged_at IS NULL OR ack.acknowledged_at > ?)"
                args += asOfTimestamp; args += Timestamp.from(it.readAt); args += Timestamp.from(it.readAt); args += it.userId; args += asOfTimestamp
            } else {
                conditions += "((ack.acknowledged_at IS NULL OR ack.acknowledged_at > ?) AND r.user_id > ?)"
                args += asOfTimestamp; args += it.userId
            }
        }
        args += postId
        args += size
        val sql = """SELECT r.user_id, r.name_at_publish, r.generation_number_at_publish, r.position_at_publish,
                CASE WHEN ack.acknowledged_at <= ? THEN ack.acknowledged_at ELSE NULL END read_at
            FROM post_recipients r
            LEFT JOIN post_acknowledgements ack ON ack.post_id = r.post_id AND ack.user_id = r.user_id
            ${if (conditions.isEmpty()) "" else "WHERE ${conditions.joinToString(" AND ")} AND"} ${if (conditions.isEmpty()) "WHERE" else ""} r.post_id = ?
              AND ${PostAccessSql.notWithdrawn("r.user_id")}
            ORDER BY CASE WHEN ack.acknowledged_at IS NOT NULL AND ack.acknowledged_at <= ? THEN 0 ELSE 1 END,
                     CASE WHEN ack.acknowledged_at <= ? THEN ack.acknowledged_at END ASC NULLS LAST, r.user_id ASC
            LIMIT ?""".trimIndent()
        // ORDER BY repeats asOf after postId.
        args.add(args.size - 1, asOfTimestamp)
        args.add(args.size - 1, asOfTimestamp)
        return jdbc.query(sql, { rs, _ ->
            val readAt = rs.getTimestamp("read_at")?.toInstant()
            AdminPostRecipient(
                rs.getLong("user_id"), rs.getString("name_at_publish"), (rs.getObject("generation_number_at_publish") as? Number)?.toInt(),
                rs.getString("position_at_publish")?.let(Position::valueOf), readAt != null, readAt,
            )
        }, *args.toTypedArray())
    }

    override fun countRecipients(generationId: Long, postId: Long, asOf: Instant): Pair<Long, Long> {
        val allUsers = jdbc.queryForObject(
            "SELECT audience_kind = 'GROUP' AND audience_group = 'ALL_USERS' FROM posts WHERE id = ? AND generation_id = ? AND deleted_at IS NULL",
            Boolean::class.java, postId, generationId,
        ) ?: false
        if (allUsers) return jdbc.queryForObject(
            """SELECT COUNT(*) recipient_count, COUNT(*) FILTER (WHERE ack.acknowledged_at <= ?) read_count
               FROM users u LEFT JOIN post_acknowledgements ack ON ack.user_id = u.id AND ack.post_id = ?
               WHERE ${PostAccessSql.allUsersRecipient("u.id")}""".trimIndent(),
            { rs, _ -> rs.getLong("recipient_count") to rs.getLong("read_count") }, Timestamp.from(asOf), postId,
        )
        return jdbc.queryForObject(
        """SELECT COUNT(*) recipient_count,
                  COUNT(*) FILTER (WHERE ack.acknowledged_at <= ?) read_count
           FROM post_recipients r
           JOIN posts p ON p.id = r.post_id
           LEFT JOIN post_acknowledgements ack ON ack.post_id = r.post_id AND ack.user_id = r.user_id
           WHERE p.generation_id = ? AND p.deleted_at IS NULL AND r.post_id = ? AND ${PostAccessSql.notWithdrawn("r.user_id")}""".trimIndent(),
        { rs, _ -> rs.getLong("recipient_count") to rs.getLong("read_count") },
        Timestamp.from(asOf), generationId, postId,
    )
    }

    override fun findRecipientPage(generationId: Long, postId: Long, cursor: RecipientCursor?, asOf: Instant, size: Int): AdminPostRecipientPage {
        val audience = jdbc.query(
            "SELECT audience_group FROM posts WHERE id = ? AND generation_id = ? AND deleted_at IS NULL", { rs, _ -> rs.getString(1) ?: "" }, postId, generationId,
        ).firstOrNull() ?: throw AdminPostNotFoundException(postId)
        if (audience != "ALL_USERS") return super<AdminPostPort>.findRecipientPage(generationId, postId, cursor, asOf, size)

        val cursorSql = when {
            cursor == null -> ""
            cursor.readAt != null -> "WHERE (e.read_at > ? OR (e.read_at = ? AND e.user_id > ?) OR e.read_at IS NULL)"
            else -> "WHERE e.read_at IS NULL AND e.user_id > ?"
        }
        val args = mutableListOf<Any>(Timestamp.from(asOf), postId)
        cursor?.let {
            if (it.readAt != null) {
                args += Timestamp.from(it.readAt); args += Timestamp.from(it.readAt); args += it.userId
            } else args += it.userId
        }
        args += size
        val sql = """WITH eligible AS MATERIALIZED (
                SELECT u.id AS user_id, u.name, latest.number AS generation_number, latest.position,
                       CASE WHEN ack.acknowledged_at <= ? THEN ack.acknowledged_at END AS read_at
                FROM users u
                LEFT JOIN LATERAL (
                    SELECT g.number, m.position FROM memberships m JOIN generations g ON g.id = m.generation_id
                    WHERE m.user_id = u.id ORDER BY g.number DESC, m.id DESC LIMIT 1
                ) latest ON TRUE
                LEFT JOIN post_acknowledgements ack ON ack.user_id = u.id AND ack.post_id = ?
                WHERE ${PostAccessSql.allUsersRecipient("u.id")}
            ), totals AS (
                SELECT COUNT(*) AS recipient_count, COUNT(read_at) AS read_count FROM eligible
            ), page AS (
                SELECT * FROM eligible e $cursorSql
                ORDER BY e.read_at ASC NULLS LAST, e.user_id ASC LIMIT ?
            )
            SELECT totals.recipient_count, totals.read_count, page.* FROM totals LEFT JOIN page ON TRUE
            ORDER BY page.read_at ASC NULLS LAST, page.user_id ASC NULLS LAST""".trimIndent()
        var recipientCount = 0L
        var readCount = 0L
        val items = jdbc.query(sql, { rs, _ ->
            recipientCount = rs.getLong("recipient_count")
            readCount = rs.getLong("read_count")
            val userId = rs.getObject("user_id") ?: return@query null
            val readAt = rs.getTimestamp("read_at")?.toInstant()
            AdminPostRecipient(
                (userId as Number).toLong(), rs.getString("name"), (rs.getObject("generation_number") as? Number)?.toInt(),
                rs.getString("position")?.let(Position::valueOf), readAt != null, readAt,
            )
        }, *args.toTypedArray()).filterNotNull()
        return AdminPostRecipientPage(items, recipientCount, readCount)
    }

    @Transactional
    override fun claimImagesForCleanup(now: Instant, limit: Int): List<CleanupPostImage> = jdbc.query(
        """WITH due AS (
                SELECT storage_key FROM post_image_uploads
                WHERE status IN ('PENDING', 'REJECTED', 'EXPIRED', 'DETACHED')
                  AND cleanup_after <= ? AND cleanup_claimed_at IS NULL
                ORDER BY cleanup_after, storage_key FOR UPDATE SKIP LOCKED LIMIT ?
            )
            UPDATE post_image_uploads p SET cleanup_claimed_at = ?, updated_at = ?
            FROM due WHERE p.storage_key = due.storage_key RETURNING p.storage_key""".trimIndent(),
        { rs, _ -> CleanupPostImage(rs.getString(1)) }, Timestamp.from(now), limit, Timestamp.from(now), Timestamp.from(now),
    )

    override fun markImageDeleted(imageKey: String, deletedAt: Instant) {
        jdbc.update(
            "UPDATE post_image_uploads SET status = 'DELETED', cleanup_after = NULL, cleanup_claimed_at = NULL, deleted_at = ?, updated_at = ? WHERE storage_key = ? AND status <> 'ATTACHED'",
            Timestamp.from(deletedAt), Timestamp.from(deletedAt), imageKey,
        )
    }

    override fun releaseImageCleanupClaim(imageKey: String) {
        jdbc.update(
            "UPDATE post_image_uploads SET cleanup_claimed_at = NULL, cleanup_attempt_count = cleanup_attempt_count + 1, updated_at = CURRENT_TIMESTAMP WHERE storage_key = ? AND status <> 'ATTACHED'",
            imageKey,
        )
    }

    private fun insertPostChildren(postId: Long, post: Post, recipients: List<EligiblePostRecipient>) {
        (post.audience as? AssignmentAudience)?.positions?.forEach {
            jdbc.update("INSERT INTO post_audience_positions (post_id, position) VALUES (?, ?)", postId, it.name)
        }
        post.assignmentDetails?.let {
            jdbc.update(
                """INSERT INTO assignment_post_details
                    (post_id, generation_id, deadline_date, submission_url, submission_link_text, deadline_at, submission_audience_set_id)
                    VALUES (?, ?, ?, ?, ?, NULL, NULL)""".trimIndent(),
                postId, post.generationId.value, it.deadlineDate, it.submissionUrl, it.submissionLinkText,
            )
        }
        insertImages(postId, post.images)
        recipients.forEach {
            jdbc.update(
                """INSERT INTO post_recipients
                    (post_id, user_id, name_at_publish, generation_number_at_publish, position_at_publish)
                    VALUES (?, ?, ?, ?, ?)""".trimIndent(),
                postId, it.userId, it.name, it.generationNumber, it.position?.name,
            )
        }
        if (post.images.isNotEmpty()) attachImages(post.images.map { it.storageKey }.toSet(), postId)
    }

    private fun findCreationRequest(generationId: Long, actorStaffId: Long, idempotencyKey: String): Triple<Long, String, Boolean>? = jdbc.query(
        """SELECT r.post_id, r.request_fingerprint, p.deleted_at IS NOT NULL AS deleted
           FROM post_creation_requests r JOIN posts p ON p.id = r.post_id
           WHERE r.generation_id = ? AND r.actor_staff_id = ? AND r.idempotency_key = ?""".trimIndent(),
        { rs, _ -> Triple(rs.getLong("post_id"), rs.getString("request_fingerprint"), rs.getBoolean("deleted")) },
        generationId, actorStaffId, idempotencyKey,
    ).firstOrNull()

    private fun insertImages(postId: Long, images: List<PostImageMetadata>) {
        images.forEach {
            jdbc.update(
                """INSERT INTO post_images (post_id, storage_key, original_filename, content_type, size_bytes, display_order)
                    VALUES (?, ?, ?, ?, ?, ?)""".trimIndent(),
                postId, it.storageKey, it.originalFilename, it.contentType, it.sizeBytes, it.displayOrder,
            )
        }
    }

    private fun updateImageStatuses(keys: Set<String>, status: String, postId: Long?, cleanupAfter: Instant?) {
        val placeholders = keys.joinToString(",") { "?" }
        val args = mutableListOf<Any?>()
        args += status; args += postId; args += cleanupAfter?.let(Timestamp::from)
        args += Instant.now().let(Timestamp::from)
        args.addAll(keys)
        jdbc.update(
            "UPDATE post_image_uploads SET status = ?, attached_post_id = ?, cleanup_after = ?, cleanup_claimed_at = NULL, updated_at = ? WHERE storage_key IN ($placeholders)",
            *args.toTypedArray(),
        )
    }

    private fun attachImages(keys: Set<String>, postId: Long) {
        val placeholders = keys.joinToString(",") { "?" }
        val args = mutableListOf<Any?>(postId, Timestamp.from(Instant.now()))
        args.addAll(keys)
        val updated = jdbc.update(
            """UPDATE post_image_uploads
                SET status = 'ATTACHED', attached_post_id = ?, cleanup_after = NULL, cleanup_claimed_at = NULL, updated_at = ?,
                    verified_content_type = expected_content_type, verified_size_bytes = expected_size_bytes,
                    verified_checksum_sha256 = expected_checksum_sha256
                WHERE status IN ('PENDING', 'UPLOADED_VERIFIED') AND attached_post_id IS NULL AND storage_key IN ($placeholders)""".trimIndent(),
            *args.toTypedArray(),
        )
        if (updated != keys.size) throw backend.yappplus.post.application.PostImageConflictException("An image was already attached or is no longer available.")
    }

    private fun loadPost(generationId: Long, postId: Long): Post? {
        val row = jdbc.query(
            """SELECT p.*, a.deadline_date, a.submission_url, a.submission_link_text
                FROM posts p LEFT JOIN assignment_post_details a ON a.post_id = p.id
                WHERE p.generation_id = ? AND p.id = ? AND p.deleted_at IS NULL""".trimIndent(),
            { rs, _ -> PostRow(rs.getLong("id"), rs.getLong("generation_id"), rs.getLong("author_staff_id"),
                rs.getString("category_code"), rs.getString("audience_kind"), rs.getString("audience_group"),
                rs.getString("title"), rs.getString("content_markdown"), rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("published_at").toInstant(), rs.getTimestamp("updated_at").toInstant(),
                rs.getObject("deadline_date", LocalDate::class.java), rs.getString("submission_url"), rs.getString("submission_link_text")) },
            generationId, postId,
        ).firstOrNull() ?: return null
        val positions = if (row.audienceKind == "POSITIONS") loadAudiencePositions(listOf(row.id))[row.id].orEmpty() else emptySet()
        val images = loadImages(row.id)
        val details = row.deadlineDate?.let { AssignmentPostDetails(it, requireNotNull(row.submissionUrl), requireNotNull(row.submissionLinkText)) }
        return Post(PostId(row.id), GenerationId(row.generationId), StaffId(row.authorStaffId), PostCategoryCode(row.categoryCode),
            audienceFor(row.audienceKind, row.audienceGroup, positions), row.title, row.content, row.createdAt,
            row.publishedAt, row.updatedAt, details, images)
    }

    private fun loadAudiencePositions(postIds: List<Long>): Map<Long, Set<Position>> {
        if (postIds.isEmpty()) return emptyMap()
        val ids = postIds.distinct()
        val placeholders = ids.joinToString(",") { "?" }
        return jdbc.query(
            "SELECT post_id, position FROM post_audience_positions WHERE post_id IN ($placeholders) ORDER BY post_id, position",
            { rs, _ -> rs.getLong("post_id") to Position.valueOf(rs.getString("position")) }, *ids.toTypedArray(),
        ).groupBy({ it.first }, { it.second }).mapValues { (_, values) -> values.toSet() }
    }

    private fun audienceFor(kind: String, group: String?, positions: Set<Position>): PostAudience =
        if (kind == "POSITIONS") AssignmentAudience(positions) else GroupAudience(AudienceGroup.valueOf(requireNotNull(group)))

    private inline fun <T> readPostQuery(block: () -> T): T = try {
        block()
    } catch (error: DataAccessException) {
        when (error) {
            is TransientDataAccessException, is RecoverableDataAccessException, is DataAccessResourceFailureException ->
                throw PostQueryUnavailableException(error)
            else -> throw PostQueryFailedException(error)
        }
    }

    private data class PostListRow(val id: Long, val title: String, val categoryCode: String, val createdAt: Instant,
        val deadlineDate: LocalDate?, val audienceKind: String, val audienceGroup: String?, val recipientCount: Long, val readCount: Long)

    private data class PostRow(val id: Long, val generationId: Long, val authorStaffId: Long, val categoryCode: String,
        val audienceKind: String, val audienceGroup: String?, val title: String, val content: String, val createdAt: Instant,
        val publishedAt: Instant, val updatedAt: Instant, val deadlineDate: LocalDate?, val submissionUrl: String?, val submissionLinkText: String?)

    private fun loadImages(postId: Long): List<PostImageMetadata> = jdbc.query(
        """SELECT storage_key, original_filename, content_type, size_bytes, display_order
            FROM post_images WHERE post_id = ? ORDER BY display_order""".trimIndent(),
        { rs, _ -> PostImageMetadata(rs.getString(1), rs.getString(2), rs.getString(3), rs.getLong(4), rs.getInt(5)) }, postId,
    )

    private val imageRowMapper = RowMapper { rs, _ ->
        StoredPostImage(
            rs.getString("storage_key"), rs.getLong("generation_id"), rs.getLong("owner_staff_id"), rs.getString("original_filename"),
            rs.getString("expected_content_type"), rs.getLong("expected_size_bytes"), rs.getString("expected_checksum_sha256"),
            PostImageUploadStatus.valueOf(rs.getString("status")),
        )
    }

    private val recipientSnapshotMapper = RowMapper { rs, _ ->
        EligiblePostRecipient(rs.getLong("id"), rs.getString("name"), (rs.getObject("number") as? Number)?.toInt(), rs.getString("position")?.let(Position::valueOf))
    }
}
