package backend.yappplus.post.persistence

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
import backend.yappplus.post.application.CleanupPostImage
import backend.yappplus.post.application.EligiblePostRecipient
import backend.yappplus.post.application.PersistAdminPostCommand
import backend.yappplus.post.application.PersistAdminPostUpdateCommand
import backend.yappplus.post.application.PostIdempotencyConflictException
import backend.yappplus.post.application.PostImageUploadStatus
import backend.yappplus.post.application.PostListCursor
import backend.yappplus.post.application.RecipientCursor
import backend.yappplus.post.application.StoredPostImage
import backend.yappplus.user.GenerationId
import backend.yappplus.user.Position
import backend.yappplus.user.UserId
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
        actorUserId: Long,
        idempotencyKey: String,
        requestFingerprint: String,
    ): Long? {
        val prior = findCreationRequest(generationId, actorUserId, idempotencyKey) ?: return null
        if (prior.second != requestFingerprint) throw PostIdempotencyConflictException()
        return prior.first
    }

    override fun registerImage(image: StoredPostImage, expiresAt: Instant, cleanupAfter: Instant) {
        try {
            jdbc.update(
                """INSERT INTO post_image_uploads
                    (storage_key, generation_id, owner_user_id, original_filename, expected_content_type,
                     expected_size_bytes, expected_checksum_sha256, status, upload_expires_at, cleanup_after)
                    VALUES (?, ?, ?, ?, ?, ?, ?, 'PENDING', ?, ?)""".trimIndent(),
                image.imageKey, image.generationId, image.ownerUserId, image.originalFilename, image.contentType,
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
            """SELECT storage_key, generation_id, owner_user_id, original_filename, expected_content_type,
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
                    WHERE member.review_status = 'APPROVED' AND m.generation_id = ? AND m.status = 'PLAYER' AND m.position IN ($placeholders)""".trimIndent() to
                    listOf(generationId) + positions
            }
            is GroupAudience -> when (audience.target) {
                AudienceGroup.PLAYER -> """SELECT DISTINCT m.user_id FROM memberships m JOIN members member ON member.user_id = m.user_id
                    WHERE member.review_status = 'APPROVED' AND m.generation_id = ? AND m.status = 'PLAYER'""".trimIndent() to listOf(generationId)
                AudienceGroup.COMPLETED_MEMBER -> """SELECT DISTINCT m.user_id FROM memberships m JOIN members member ON member.user_id = m.user_id
                    WHERE member.review_status = 'APPROVED' AND (m.status = 'COMPLETED_MEMBER' OR EXISTS (
                      SELECT 1 FROM membership_status_histories h WHERE h.membership_id = m.id AND h.changed_status = 'COMPLETED_MEMBER'))""".trimIndent() to emptyList()
                AudienceGroup.OB -> """SELECT DISTINCT m.user_id FROM memberships m JOIN members member ON member.user_id = m.user_id
                    WHERE member.review_status = 'APPROVED' AND (m.status = 'OB' OR EXISTS (
                      SELECT 1 FROM membership_status_histories h WHERE h.membership_id = m.id AND h.changed_status = 'OB'))""".trimIndent() to emptyList()
                AudienceGroup.ALL_USERS -> """SELECT DISTINCT member.user_id
                    FROM members member
                    WHERE member.review_status = 'APPROVED'
                      AND (EXISTS (SELECT 1 FROM memberships m WHERE m.user_id = member.user_id)
                           OR EXISTS (SELECT 1 FROM generation_staff gs WHERE gs.user_id = member.user_id AND gs.revoked_at IS NULL))""".trimIndent() to emptyList()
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
                SELECT source.number, source.position FROM (
                    SELECT g.number, m.position, m.id sort_id
                    FROM memberships m JOIN generations g ON g.id = m.generation_id WHERE m.user_id = u.id $snapshotFilter
                    UNION ALL
                    SELECT g.number, NULL::VARCHAR position, gs.id sort_id
                    FROM generation_staff gs JOIN generations g ON g.id = gs.generation_id
                    WHERE gs.user_id = u.id AND gs.revoked_at IS NULL
                      AND NOT EXISTS (SELECT 1 FROM memberships m WHERE m.user_id = u.id)
                ) source ORDER BY source.number DESC, source.sort_id DESC LIMIT 1
            ) latest ON TRUE
            ORDER BY u.id""".trimIndent()
        return jdbc.query(sql, recipientSnapshotMapper, *(arguments + snapshotArguments).toTypedArray())
    }

    @Transactional
    override fun create(command: PersistAdminPostCommand): Long {
        val post = command.post
        jdbc.query(
            "SELECT pg_advisory_xact_lock(hashtextextended(?, 0))",
            { _, _ -> Unit },
            "${post.generationId.value}:${post.authorUserId.value}:${command.idempotencyKey}",
        )
        val prior = findCreationRequest(post.generationId.value, post.authorUserId.value, command.idempotencyKey)
        if (prior != null) {
            if (prior.second != command.requestFingerprint) throw PostIdempotencyConflictException()
            return prior.first
        }

        val keyHolder: KeyHolder = GeneratedKeyHolder()
        jdbc.update({ connection ->
            connection.prepareStatement(
                """INSERT INTO posts
                    (generation_id, author_user_id, visibility_audience_set_id, category_code, audience_kind,
                     audience_group, title, content_markdown, published_at, created_at, updated_at)
                    VALUES (?, ?, NULL, ?, ?, ?, ?, ?, ?, ?, ?)""".trimIndent(),
                arrayOf("id"),
            ).apply {
                setLong(1, post.generationId.value)
                setLong(2, post.authorUserId.value)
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
        insertPostChildren(postId, post, command.recipients)
        jdbc.update(
            "INSERT INTO post_creation_requests (generation_id, actor_user_id, idempotency_key, request_fingerprint, post_id) VALUES (?, ?, ?, ?, ?)",
            post.generationId.value, post.authorUserId.value, command.idempotencyKey, command.requestFingerprint, postId,
        )
        return postId
    }

    override fun findPost(generationId: Long, postId: Long): Post? = loadPost(generationId, postId)

    @Transactional
    override fun update(command: PersistAdminPostUpdateCommand) {
        val postId = requireNotNull(command.post.id).value
        val updated = jdbc.update(
            "UPDATE posts SET title = ?, content_markdown = ?, updated_at = ? WHERE id = ? AND generation_id = ?",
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

    override fun findPostList(generationId: Long, categoryCode: PostCategoryCode?, cursor: PostListCursor?, size: Int): List<AdminPostListItem> {
        val conditions = mutableListOf("p.generation_id = ?")
        val args = mutableListOf<Any>(generationId)
        categoryCode?.let { conditions += "p.category_code = ?"; args += it.value }
        cursor?.let {
            conditions += "(p.published_at < ? OR (p.published_at = ? AND p.id < ?))"
            args += Timestamp.from(it.publishedAt); args += Timestamp.from(it.publishedAt); args += it.postId
        }
        args += size
        val sql = """SELECT p.id, p.title, p.category_code, p.created_at, p.audience_kind, p.audience_group,
                a.deadline_date,
                (SELECT COUNT(*) FROM post_recipients r WHERE r.post_id = p.id) recipient_count,
                (SELECT COUNT(*) FROM post_acknowledgements ack WHERE ack.post_id = p.id) read_count
            FROM posts p LEFT JOIN assignment_post_details a ON a.post_id = p.id
            WHERE ${conditions.joinToString(" AND ")}
            ORDER BY p.published_at DESC, p.id DESC LIMIT ?""".trimIndent()
        return jdbc.query(sql, { rs, _ ->
            val id = rs.getLong("id")
            AdminPostListItem(
                id, rs.getString("title"), PostCategoryCode(rs.getString("category_code")), rs.getTimestamp("created_at").toInstant(),
                rs.getObject("deadline_date", LocalDate::class.java), audienceFor(id, rs.getString("audience_kind"), rs.getString("audience_group")),
                rs.getLong("recipient_count"), rs.getLong("read_count"),
            )
        }, *args.toTypedArray())
    }

    override fun countPosts(generationId: Long, categoryCode: PostCategoryCode?): Long = if (categoryCode == null) {
        jdbc.queryForObject("SELECT COUNT(*) FROM posts WHERE generation_id = ?", Long::class.java, generationId) ?: 0
    } else {
        jdbc.queryForObject("SELECT COUNT(*) FROM posts WHERE generation_id = ? AND category_code = ?", Long::class.java, generationId, categoryCode.value) ?: 0
    }

    override fun findPostDetail(generationId: Long, postId: Long): AdminPostDetail? {
        val post = loadPost(generationId, postId) ?: return null
        val counts = jdbc.queryForObject(
            """SELECT (SELECT COUNT(*) FROM post_recipients WHERE post_id = ?) recipients,
                      (SELECT COUNT(*) FROM post_acknowledgements WHERE post_id = ?) reads""".trimIndent(),
            { rs, _ -> rs.getLong("recipients") to rs.getLong("reads") }, postId, postId,
        )
        return AdminPostDetail(post, counts.first, counts.second, emptyMap())
    }

    override fun findRecipients(generationId: Long, postId: Long, cursor: RecipientCursor?, asOf: Instant, size: Int): List<AdminPostRecipient> {
        if (jdbc.queryForObject("SELECT COUNT(*) FROM posts WHERE id = ? AND generation_id = ?", Long::class.java, postId, generationId) == 0L) {
            throw AdminPostNotFoundException(postId)
        }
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

    override fun countRecipients(generationId: Long, postId: Long, asOf: Instant): Pair<Long, Long> = jdbc.queryForObject(
        """SELECT COUNT(*) recipient_count,
                  COUNT(*) FILTER (WHERE ack.acknowledged_at <= ?) read_count
           FROM post_recipients r
           JOIN posts p ON p.id = r.post_id
           LEFT JOIN post_acknowledgements ack ON ack.post_id = r.post_id AND ack.user_id = r.user_id
           WHERE p.generation_id = ? AND r.post_id = ?""".trimIndent(),
        { rs, _ -> rs.getLong("recipient_count") to rs.getLong("read_count") },
        Timestamp.from(asOf), generationId, postId,
    )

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

    private fun findCreationRequest(generationId: Long, actorUserId: Long, idempotencyKey: String): Pair<Long, String>? = jdbc.query(
        """SELECT post_id, request_fingerprint FROM post_creation_requests
           WHERE generation_id = ? AND actor_user_id = ? AND idempotency_key = ?""".trimIndent(),
        { rs, _ -> rs.getLong("post_id") to rs.getString("request_fingerprint") },
        generationId, actorUserId, idempotencyKey,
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

    private fun loadPost(generationId: Long, postId: Long): Post? = jdbc.query(
        """SELECT p.*, a.deadline_date, a.submission_url, a.submission_link_text
            FROM posts p LEFT JOIN assignment_post_details a ON a.post_id = p.id
            WHERE p.generation_id = ? AND p.id = ?""".trimIndent(),
        { rs, _ ->
            val id = rs.getLong("id")
            val details = rs.getObject("deadline_date", LocalDate::class.java)?.let {
                AssignmentPostDetails(it, rs.getString("submission_url"), rs.getString("submission_link_text"))
            }
            Post(
                PostId(id), GenerationId(rs.getLong("generation_id")), UserId(rs.getLong("author_user_id")),
                PostCategoryCode(rs.getString("category_code")), audienceFor(id, rs.getString("audience_kind"), rs.getString("audience_group")),
                rs.getString("title"), rs.getString("content_markdown"), rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("published_at").toInstant(), rs.getTimestamp("updated_at").toInstant(), details, loadImages(id),
            )
        }, generationId, postId,
    ).firstOrNull()

    private fun audienceFor(postId: Long, kind: String, group: String?): PostAudience = if (kind == "POSITIONS") {
        AssignmentAudience(jdbc.query("SELECT position FROM post_audience_positions WHERE post_id = ? ORDER BY position", { rs, _ -> Position.valueOf(rs.getString(1)) }, postId).toSet())
    } else GroupAudience(AudienceGroup.valueOf(requireNotNull(group)))

    private fun loadImages(postId: Long): List<PostImageMetadata> = jdbc.query(
        """SELECT storage_key, original_filename, content_type, size_bytes, display_order
            FROM post_images WHERE post_id = ? ORDER BY display_order""".trimIndent(),
        { rs, _ -> PostImageMetadata(rs.getString(1), rs.getString(2), rs.getString(3), rs.getLong(4), rs.getInt(5)) }, postId,
    )

    private val imageRowMapper = RowMapper { rs, _ ->
        StoredPostImage(
            rs.getString("storage_key"), rs.getLong("generation_id"), rs.getLong("owner_user_id"), rs.getString("original_filename"),
            rs.getString("expected_content_type"), rs.getLong("expected_size_bytes"), rs.getString("expected_checksum_sha256"),
            PostImageUploadStatus.valueOf(rs.getString("status")),
        )
    }

    private val recipientSnapshotMapper = RowMapper { rs, _ ->
        EligiblePostRecipient(rs.getLong("id"), rs.getString("name"), (rs.getObject("number") as? Number)?.toInt(), rs.getString("position")?.let(Position::valueOf))
    }
}
