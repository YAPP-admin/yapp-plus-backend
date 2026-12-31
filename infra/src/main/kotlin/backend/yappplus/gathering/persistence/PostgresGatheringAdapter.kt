package backend.yappplus.gathering.persistence

import backend.yappplus.gathering.application.GatheringDateKey
import backend.yappplus.gathering.application.GatheringListKind

import backend.yappplus.gathering.Gathering
import backend.yappplus.gathering.GatheringCommentBody
import backend.yappplus.gathering.GatheringDefinition
import backend.yappplus.gathering.GatheringPostContent
import backend.yappplus.gathering.GatheringState
import backend.yappplus.gathering.GatheringWeek
import backend.yappplus.gathering.application.CreatedGatheringComment
import backend.yappplus.gathering.application.GatheringActivityPost
import backend.yappplus.gathering.application.GatheringActivityPostDetail
import backend.yappplus.gathering.application.GatheringActivityPostNotFoundException
import backend.yappplus.gathering.application.GatheringActivityQueryPort
import backend.yappplus.gathering.application.GatheringActivitySnapshot
import backend.yappplus.gathering.application.GatheringCommandPort
import backend.yappplus.gathering.application.GatheringDeletionConflictException
import backend.yappplus.gathering.application.GatheringNotActiveException
import backend.yappplus.gathering.application.GatheringComment
import backend.yappplus.gathering.application.GatheringCommentAnchor
import backend.yappplus.gathering.application.GatheringCommentCreatePort
import backend.yappplus.gathering.application.GatheringCommentQueryPort
import backend.yappplus.gathering.application.GatheringCommentSnapshot
import backend.yappplus.gathering.application.GatheringMembershipClosedException
import backend.yappplus.gathering.application.GatheringNotFoundException
import backend.yappplus.gathering.application.GatheringParticipant
import backend.yappplus.gathering.application.GatheringParticipantRole
import backend.yappplus.gathering.application.GatheringParticipants
import backend.yappplus.gathering.application.GatheringPersistenceException
import backend.yappplus.gathering.application.GatheringPostAnchor
import backend.yappplus.gathering.application.GatheringQueryPort
import backend.yappplus.gathering.application.GatheringRecruitmentAnchor
import backend.yappplus.gathering.application.GatheringSummary
import backend.yappplus.gathering.application.GatheringPhotoReservation
import backend.yappplus.gathering.application.GatheringPhotoUploadSpec
import backend.yappplus.gathering.application.GatheringPostCreateClosedException
import backend.yappplus.gathering.application.GatheringPostCreateForbiddenException
import backend.yappplus.gathering.application.GatheringPostCreatePort
import backend.yappplus.gathering.application.GatheringPostCreateTarget
import backend.yappplus.gathering.application.GatheringPostEditClosedException
import backend.yappplus.gathering.application.GatheringPostEditForbiddenException
import backend.yappplus.gathering.application.GatheringPostEditPort
import backend.yappplus.gathering.application.GatheringPostEditTarget
import backend.yappplus.gathering.application.GatheringPostFutureWeekException
import backend.yappplus.gathering.application.InvalidGatheringPhotoUploadException
import backend.yappplus.gathering.application.GatheringMemberCategory
import backend.yappplus.gathering.application.GatheringParticipantIneligibleException
import backend.yappplus.gathering.application.GatheringParticipationTarget
import backend.yappplus.gathering.application.GatheringTargetGeneration
import backend.yappplus.gathering.application.InvalidGatheringTargetException
import backend.yappplus.user.Position
import backend.yappplus.user.UserId
import backend.yappplus.user.application.MemberApprovalRequiredException
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.ResultSetExtractor
import org.springframework.jdbc.support.SqlArrayValue
import org.springframework.stereotype.Repository
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.TransactionException
import org.springframework.transaction.support.TransactionTemplate
import java.sql.ResultSet
import java.time.Clock
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

@Repository
class PostgresGatheringAdapter(
    private val jdbc: JdbcTemplate,
    transactionManager: PlatformTransactionManager,
    private val clock: Clock,
) : GatheringCommandPort, GatheringQueryPort, GatheringActivityQueryPort, GatheringCommentQueryPort, GatheringCommentCreatePort, GatheringPostEditPort, GatheringPostCreatePort {
    private val writes = TransactionTemplate(transactionManager)
    private val activityReads = TransactionTemplate(transactionManager).apply {
        isReadOnly = true
        isolationLevel = TransactionDefinition.ISOLATION_REPEATABLE_READ
    }

    override fun create(
        definition: GatheringDefinition,
        targetGenerationIds: Set<Long>,
        targetMemberCategories: Set<GatheringMemberCategory>,
        initialMembers: Set<UserId>,
    ): Gathering = persistence {
        checkNotNull(writes.execute {
            val createdAt = now()
            val stored = definition.copy(recruitmentClosesAt = definition.recruitmentClosesAt.truncatedTo(ChronoUnit.MICROS))
            if (stored.capacity != null) stored.requireClosingAfterCreation(createdAt)
            val openingGeneration = if (stored.capacity == null) {
                val today = createdAt.atZone(ZoneId.of("Asia/Seoul")).toLocalDate()
                val current = jdbc.query(
                    "SELECT id, activity_ended_at FROM generations WHERE ? BETWEEN activity_started_at AND activity_ended_at FOR SHARE",
                    { rs, _ -> rs.getLong(1) to rs.getObject(2, java.time.LocalDate::class.java) }, today,
                ).singleOrNull() ?: throw InvalidGatheringTargetException()
                if (current.first in targetGenerationIds && checkNotNull(stored.endDate) > current.second) {
                    throw InvalidGatheringTargetException()
                }
                current.first
            } else null
            requireApprovedParticipant(stored.leaderId)
            if (targetGenerationIds.isNotEmpty()) {
                val existingIds = jdbc.query(
                    "SELECT id FROM generations WHERE id = ANY (?) ORDER BY id FOR KEY SHARE",
                    { rs, _ -> rs.getLong(1) }, SqlArrayValue("bigint", *targetGenerationIds.toTypedArray()),
                )
                if (existingIds.size != targetGenerationIds.size) throw InvalidGatheringTargetException()
            }
            val id = checkNotNull(jdbc.queryForObject(
                """
                INSERT INTO gatherings (leader_user_id, title, subtitle, thumbnail_reference, capacity,
                                        created_at, recruitment_closes_at, opening_generation_id,
                                        activity_start_date, activity_end_date, open_chat_url)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING id
                """.trimIndent(),
                Long::class.java, stored.leaderId.value, stored.title, stored.subtitle.takeIf { it.isNotBlank() },
                stored.thumbnailReference, stored.capacity, createdAt.atOffset(ZoneOffset.UTC),
                stored.recruitmentClosesAt.atOffset(ZoneOffset.UTC), openingGeneration,
                stored.endDate?.let { stored.recruitmentClosesAt.atZone(ZoneId.of("Asia/Seoul")).toLocalDate() },
                stored.endDate, stored.openChatUrl,
            ))
            if (targetGenerationIds.isNotEmpty()) {
                jdbc.batchUpdate(
                    "INSERT INTO gathering_target_generations (gathering_id, generation_id) VALUES (?, ?)",
                    targetGenerationIds.sorted().map { generationId -> arrayOf<Any>(id, generationId) },
                )
            }
            if (targetMemberCategories.isNotEmpty()) {
                jdbc.batchUpdate(
                    "INSERT INTO gathering_target_member_categories (gathering_id, member_category) VALUES (?, ?)",
                    targetMemberCategories.sorted().map { category -> arrayOf<Any>(id, category.name) },
                )
            }
            for (member in initialMembers.sortedBy { it.value }) {
                requireApprovedParticipant(member)
                if (!matchesParticipationTarget(id, member, createdAt)) throw GatheringParticipantIneligibleException()
                jdbc.update(
                    "INSERT INTO gathering_members (gathering_id, leader_user_id, user_id, joined_at) VALUES (?, ?, ?, ?)",
                    id, stored.leaderId.value, member.value, createdAt.atOffset(ZoneOffset.UTC),
                )
            }
            Gathering(id, stored, createdAt)
        })
    }

    internal fun findParticipationTarget(gatheringId: Long): GatheringParticipationTarget? = persistence {
        val generations = jdbc.query(
            """
            SELECT gen.id, gen.number
            FROM gathering_target_generations target JOIN generations gen ON gen.id = target.generation_id
            WHERE target.gathering_id = ? ORDER BY gen.number DESC
            """.trimIndent(),
            { rs, _ -> GatheringTargetGeneration(rs.getLong("id"), rs.getInt("number")) }, gatheringId,
        )
        val categories = jdbc.query(
            "SELECT member_category FROM gathering_target_member_categories WHERE gathering_id = ?",
            { rs, _ -> GatheringMemberCategory.valueOf(rs.getString(1)) }, gatheringId,
        ).sorted()
        if (generations.isEmpty() && categories.isEmpty()) null else GatheringParticipationTarget(generations, categories)
    }

    override fun reservePhoto(target: GatheringPostCreateTarget, reservation: GatheringPhotoReservation) {
        persistence {
            writes.executeWithoutResult {
                lockPostCreation(target)
                val spec = reservation.spec
                jdbc.update(
                    """
                    INSERT INTO gathering_post_photo_uploads
                        (reference, gathering_id, uploader_user_id, content_type, size_bytes, checksum_sha256, expires_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """.trimIndent(),
                    reservation.reference, target.gatheringId, target.author.value, spec.contentType, spec.sizeBytes,
                    spec.checksumSha256, reservation.expiresAt.atOffset(ZoneOffset.UTC),
                )
            }
        }
    }

    override fun uploadsToVerify(
        target: GatheringPostCreateTarget,
        week: GatheringWeek,
        photoReferences: List<String>,
    ): List<GatheringPhotoReservation> = persistence {
        checkNotNull(writes.execute { creationUploads(target, week, photoReferences) })
    }

    override fun createPost(
        target: GatheringPostCreateTarget,
        week: GatheringWeek,
        content: GatheringPostContent,
        verifiedUploads: Set<GatheringPhotoReservation>,
    ): GatheringActivityPost = persistence {
        checkNotNull(writes.execute {
            val uploads = creationUploads(target, week, content.photoReferences)
            val createdAt = now().truncatedTo(ChronoUnit.MICROS)
            if (uploads.any { it !in verifiedUploads || it.expiresAt <= createdAt }) {
                throw InvalidGatheringPhotoUploadException()
            }
            val authorName = checkNotNull(jdbc.queryForObject(
                "SELECT name FROM users WHERE id = ?", String::class.java, target.author.value,
            ))
            val postId = checkNotNull(jdbc.queryForObject(
                """
                INSERT INTO gathering_activity_posts
                    (gathering_id, activity_week, author_user_id, body, photo_references, created_at)
                VALUES (?, ?, ?, ?, ?, ?) RETURNING id
                """.trimIndent(),
                Long::class.java, target.gatheringId, week.number, target.author.value, content.body,
                SqlArrayValue("text", *content.photoReferences.toTypedArray()), createdAt.atOffset(ZoneOffset.UTC),
            ))
            jdbc.batchUpdate(
                "UPDATE gathering_post_photo_uploads SET post_id = ?, attached_at = ? WHERE reference = ?",
                uploads.map { arrayOf<Any>(postId, createdAt.atOffset(ZoneOffset.UTC), it.reference) },
            )
            GatheringActivityPost(
                GatheringPostAnchor(week, createdAt, postId), target.author, authorName, content.body,
                content.photoReferences.take(3), content.photoReferences.size, 0, 0, false,
            )
        })
    }

    private fun creationUploads(
        target: GatheringPostCreateTarget,
        week: GatheringWeek,
        photoReferences: List<String>,
    ): List<GatheringPhotoReservation> {
        lockPostCreation(target, week)
        return photoReferences.map { findUnattachedUpload(it, target.author, gatheringId = target.gatheringId) }
    }

    private fun lockPostCreation(target: GatheringPostCreateTarget, week: GatheringWeek? = null) {
        if (!lockApprovedParticipant(target.author)) throw MemberApprovalRequiredException()
        val leaderId = lockPostGathering(target.gatheringId) ?: throw GatheringNotFoundException()
        if (!lockPostParticipant(target.gatheringId, leaderId, target.author.value)) {
            throw GatheringPostCreateForbiddenException()
        }
        val now = now()
        val summary = findAt(target.gatheringId, now) ?: throw GatheringNotFoundException()
        if (summary.state != GatheringState.ACTIVE) throw GatheringPostCreateClosedException()
        requirePostWeek(summary, week, now)
    }

    override fun reservePhoto(target: GatheringPostEditTarget, reservation: GatheringPhotoReservation) {
        persistence {
            writes.executeWithoutResult {
                lockEditablePost(target)
                val spec = reservation.spec
                jdbc.update(
                    """
                    INSERT INTO gathering_post_photo_uploads
                        (reference, post_id, uploader_user_id, content_type, size_bytes, checksum_sha256, expires_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """.trimIndent(),
                    reservation.reference, target.postId, target.author.value, spec.contentType, spec.sizeBytes,
                    spec.checksumSha256, reservation.expiresAt.atOffset(ZoneOffset.UTC),
                )
            }
        }
    }

    override fun uploadsToVerify(
        target: GatheringPostEditTarget,
        week: GatheringWeek,
        photoReferences: List<String>,
    ): List<GatheringPhotoReservation> = persistence {
        checkNotNull(writes.execute { newUploads(target, week, photoReferences) })
    }

    override fun edit(
        target: GatheringPostEditTarget,
        week: GatheringWeek,
        content: GatheringPostContent,
        verifiedUploads: Set<GatheringPhotoReservation>,
    ) {
        persistence {
            writes.executeWithoutResult {
                val uploads = newUploads(target, week, content.photoReferences)
                val updatedAt = now()
                if (uploads.any { it !in verifiedUploads || it.expiresAt <= updatedAt }) {
                    throw InvalidGatheringPhotoUploadException()
                }
                for (upload in uploads) {
                    jdbc.update(
                        "UPDATE gathering_post_photo_uploads SET attached_at = ? WHERE reference = ?",
                        updatedAt.atOffset(ZoneOffset.UTC), upload.reference,
                    )
                }
                jdbc.update(
                    "UPDATE gathering_activity_posts SET activity_week = ?, body = ?, photo_references = ? WHERE id = ?",
                    week.number, content.body, SqlArrayValue("text", *content.photoReferences.toTypedArray()), target.postId,
                )
            }
        }
    }

    private fun newUploads(
        target: GatheringPostEditTarget,
        week: GatheringWeek,
        photoReferences: List<String>,
    ): List<GatheringPhotoReservation> {
        val existingPhotos = lockEditablePost(target, week)
        return (photoReferences.toSet() - existingPhotos.toSet()).map { findUnattachedUpload(it, target.author, postId = target.postId) }
    }

    private fun lockEditablePost(target: GatheringPostEditTarget, week: GatheringWeek? = null): List<String> {
        // Follow the account → gathering → post lock order used by other post writes.
        jdbc.query(
            "SELECT id FROM users WHERE id = ? AND deleted_at IS NULL FOR SHARE",
            { rs, _ -> rs.getLong(1) }, target.author.value,
        ).singleOrNull() ?: throw MemberApprovalRequiredException()
        val leaderId = lockPostGathering(target.gatheringId) ?: throw GatheringActivityPostNotFoundException()
        val (authorId, photos) = jdbc.query(
            """
            SELECT author_user_id, photo_references FROM gathering_activity_posts
            WHERE id = ? AND gathering_id = ? AND deleted_at IS NULL FOR UPDATE
            """.trimIndent(),
            { rs, _ -> rs.getLong("author_user_id") to rs.references("photo_references") },
            target.postId, target.gatheringId,
        ).singleOrNull() ?: throw GatheringActivityPostNotFoundException()

        if (authorId != target.author.value || !lockPostParticipant(target.gatheringId, leaderId, authorId)) {
            throw GatheringPostEditForbiddenException()
        }
        val now = now()
        val summary = findAt(target.gatheringId, now) ?: throw GatheringActivityPostNotFoundException()
        if (summary.state != GatheringState.ACTIVE) throw GatheringPostEditClosedException()
        requirePostWeek(summary, week, now)
        return photos
    }

    private fun lockPostGathering(gatheringId: Long): Long? = jdbc.query(
        "SELECT leader_user_id FROM gatherings WHERE id = ? AND deleted_at IS NULL FOR UPDATE",
        { rs, _ -> rs.getLong(1) }, gatheringId,
    ).singleOrNull()

    private fun lockPostParticipant(gatheringId: Long, leaderId: Long, userId: Long): Boolean =
        leaderId == userId || jdbc.query(
            "SELECT user_id FROM gathering_members WHERE gathering_id = ? AND user_id = ? FOR KEY SHARE",
            { rs, _ -> rs.getLong(1) }, gatheringId, userId,
        ).isNotEmpty()

    private fun requirePostWeek(summary: GatheringSummary, week: GatheringWeek?, now: Instant) {
        if (week != null && week.number > summary.gathering.lastActivityWeekAt(now).number) {
            throw GatheringPostFutureWeekException()
        }
    }

    private fun findUnattachedUpload(
        reference: String,
        author: UserId,
        postId: Long? = null,
        gatheringId: Long? = null,
    ): GatheringPhotoReservation =
        jdbc.query(
            """
            SELECT content_type, size_bytes, checksum_sha256, expires_at FROM gathering_post_photo_uploads
            WHERE reference = ? AND post_id IS NOT DISTINCT FROM ?::bigint
              AND gathering_id IS NOT DISTINCT FROM ?::bigint
              AND uploader_user_id = ? AND attached_at IS NULL AND expires_at > ?
            FOR UPDATE
            """.trimIndent(),
            { rs, _ ->
                GatheringPhotoReservation(
                    reference,
                    GatheringPhotoUploadSpec(rs.getString("content_type"), rs.getLong("size_bytes"), rs.getString("checksum_sha256")),
                    rs.getObject("expires_at", OffsetDateTime::class.java).toInstant(),
                )
            },
            reference, postId, gatheringId, author.value, now().atOffset(ZoneOffset.UTC),
        ).singleOrNull() ?: throw InvalidGatheringPhotoUploadException()

    override fun find(id: Long): GatheringSummary? = persistence { findAt(id, now()) }

    override fun readActivity(
        gatheringId: Long,
        requester: UserId,
        now: Instant,
        after: GatheringPostAnchor?,
        limit: Int,
    ): GatheringActivitySnapshot? = persistence {
        activityReads.execute {
            val summary = findAt(gatheringId, now) ?: return@execute null
            if (summary.state == GatheringState.SCHEDULED || summary.state == GatheringState.RECRUITING || summary.state == GatheringState.REJECTED) {
                return@execute GatheringActivitySnapshot(summary, false, emptySet(), emptyList())
            }

            val lastWeek = summary.gathering.lastActivityWeekAt(now).number
            val completedWeeks = jdbc.query(
                """
                SELECT DISTINCT activity_week
                FROM gathering_activity_posts
                WHERE gathering_id = ? AND activity_week <= ? AND deleted_at IS NULL
                """.trimIndent(),
                { rs, _ -> GatheringWeek(rs.getInt(1)) }, gatheringId, lastWeek,
            ).toSet()
            val isParticipant = summary.state == GatheringState.ACTIVE &&
                (summary.gathering.definition.leaderId == requester || memberExists(gatheringId, requester))
            GatheringActivitySnapshot(
                summary, isParticipant, completedWeeks, activityPosts(gatheringId, requester, lastWeek, after, limit),
            )
        }
    }

    override fun readPost(
        gatheringId: Long,
        postId: Long,
        requester: UserId,
        now: Instant,
    ): GatheringActivityPostDetail? = persistence {
        activityReads.execute {
            val summary = findAt(gatheringId, now) ?: return@execute null
            if (summary.state == GatheringState.SCHEDULED || summary.state == GatheringState.RECRUITING || summary.state == GatheringState.REJECTED) {
                return@execute null
            }
            jdbc.query(
                """
                SELECT $ACTIVITY_POST_COLUMNS,
                       p.photo_references AS full_photos,
                       $AUTHOR_WITHDRAWN AS author_withdrawn
                FROM gathering_activity_posts p
                $ACTIVITY_POST_JOINS
                WHERE p.gathering_id = ? AND p.id = ? AND p.activity_week <= ? AND p.deleted_at IS NULL
                """.trimIndent(),
                { rs, _ ->
                    GatheringActivityPostDetail(rs.activityPost(), rs.getBoolean("author_withdrawn"), rs.references("full_photos"))
                },
                requester.value, gatheringId, postId, summary.gathering.lastActivityWeekAt(now).number,
            ).singleOrNull()
        }
    }

    private fun activityPosts(
        gatheringId: Long,
        requester: UserId,
        lastWeek: Int,
        after: GatheringPostAnchor?,
        limit: Int,
    ): List<GatheringActivityPost> {
        val boundary = if (after == null) "" else "AND (p.activity_week, p.created_at, p.id) < (?, ?, ?)"
        val args = buildList {
            add(gatheringId)
            add(lastWeek)
            if (after != null) {
                add(after.week.number)
                add(after.createdAt.atOffset(ZoneOffset.UTC))
                add(after.id)
            }
            add(limit)
            add(requester.value)
        }
        return jdbc.query(
            """
            WITH page AS (
                SELECT p.*
                FROM gathering_activity_posts p
                WHERE p.gathering_id = ? AND p.activity_week <= ? AND p.deleted_at IS NULL
                $boundary
                ORDER BY p.activity_week DESC, p.created_at DESC, p.id DESC
                LIMIT ?
            )
            SELECT $ACTIVITY_POST_COLUMNS
            FROM page p
            $ACTIVITY_POST_JOINS
            ORDER BY p.activity_week DESC, p.created_at DESC, p.id DESC
            """.trimIndent(),
            { rs, _ -> rs.activityPost() },
            *args.toTypedArray(),
        )
    }

    private fun ResultSet.references(column: String): List<String> {
        val photos = getArray(column)
        return try {
            (photos.array as Array<*>).map { it as String }
        } finally {
            photos.free()
        }
    }

    private fun ResultSet.activityPost(): GatheringActivityPost =
        GatheringActivityPost(
            anchor = GatheringPostAnchor(
                GatheringWeek(getInt("activity_week")),
                getObject("created_at", OffsetDateTime::class.java).toInstant(),
                getLong("id"),
            ),
            authorId = UserId(getLong("author_user_id")),
            authorName = getString("name"),
            body = getString("body"),
            photoPreviewReferences = references("preview_photos"),
            photoCount = getInt("photo_count"),
            likeCount = getLong("like_count"),
            commentCount = getLong("comment_count"),
            likedByMe = getBoolean("liked_by_me"),
        )

    override fun findParticipants(id: Long): GatheringParticipants? = persistence {
        jdbc.query(PARTICIPANTS_SQL, ResultSetExtractor { rows ->
            if (!rows.next()) {
                null
            } else {
                val title = rows.getString("title")
                val subtitle = rows.getString("subtitle").orEmpty()
                val thumbnailReference = rows.getString("thumbnail_reference")
                val capacity = rows.getObject("capacity", Int::class.javaObjectType)
                val openChatUrl = rows.getString("open_chat_url")
                val participants = buildList {
                    do {
                        val name = rows.getString("name") ?: continue
                        val role = if (rows.getBoolean("is_leader")) GatheringParticipantRole.LEADER else GatheringParticipantRole.MEMBER
                        add(GatheringParticipant(
                            name, role, rows.getObject("generation_number", Int::class.javaObjectType),
                            rows.getString("position")?.let(Position::valueOf),
                            rows.getLong("user_id"), rows.getObject("generation_id", Long::class.javaObjectType),
                            rows.getString("status")?.let(backend.yappplus.user.MembershipStatus::valueOf),
                        ))
                    } while (rows.next())
                }
                GatheringParticipants(title, subtitle, thumbnailReference, capacity, participants, openChatUrl)
            }
        }, id)
    }

    override fun createComment(
        requester: UserId,
        gatheringId: Long,
        postId: Long,
        body: GatheringCommentBody,
    ): CreatedGatheringComment = persistence {
        checkNotNull(writes.execute {
            // Use the same account → gathering → post lock order as the like writer.
            val author = jdbc.query(
                "SELECT author.name FROM users author WHERE author.id = ? AND NOT $AUTHOR_WITHDRAWN FOR SHARE OF author",
                { rs, _ -> CommentAuthor(rs.getString("name")) }, requester.value,
            ).singleOrNull() ?: throw MemberApprovalRequiredException()
            jdbc.query(
                "SELECT id FROM gatherings WHERE id = ? AND deleted_at IS NULL FOR UPDATE",
                { rs, _ -> rs.getLong("id") }, gatheringId,
            ).singleOrNull() ?: throw GatheringActivityPostNotFoundException()
            val week = jdbc.query(
                """
                SELECT activity_week FROM gathering_activity_posts
                WHERE id = ? AND gathering_id = ? AND deleted_at IS NULL FOR UPDATE
                """.trimIndent(),
                { rs, _ -> rs.getInt("activity_week") }, postId, gatheringId,
            ).singleOrNull() ?: throw GatheringActivityPostNotFoundException()

            val now = now()
            val summary = findAt(gatheringId, now) ?: throw GatheringActivityPostNotFoundException()
            if (summary.state !in setOf(GatheringState.ACTIVE, GatheringState.ENDED) ||
                week > summary.gathering.lastActivityWeekAt(now).number
            ) throw GatheringActivityPostNotFoundException()

            val id = checkNotNull(jdbc.queryForObject(
                """
                INSERT INTO gathering_activity_post_comments (post_id, author_user_id, body, created_at)
                VALUES (?, ?, ?, ?) RETURNING id
                """.trimIndent(), Long::class.java, postId, requester.value, body.value, now.atOffset(ZoneOffset.UTC),
            ))
            val count = checkNotNull(jdbc.queryForObject(
                "SELECT count(*) FROM gathering_activity_post_comments WHERE post_id = ? AND deleted_at IS NULL",
                Long::class.java, postId,
            ))
            CreatedGatheringComment(
                GatheringComment(GatheringCommentAnchor(now, id), requester, author.name, false, body.value, null),
                count,
                canEdit = summary.state == GatheringState.ACTIVE,
            )
        })
    }

    private data class CommentAuthor(val name: String?)

    override fun readComments(
        gatheringId: Long,
        postId: Long,
        now: Instant,
        after: GatheringCommentAnchor?,
        limit: Int,
    ): GatheringCommentSnapshot? = persistence {
        activityReads.execute {
            val summary = findAt(gatheringId, now) ?: return@execute null
            if (summary.state != GatheringState.ACTIVE && summary.state != GatheringState.ENDED) {
                return@execute null
            }
            val visible = jdbc.queryForObject(
                """
                SELECT EXISTS (
                    SELECT 1 FROM gathering_activity_posts
                    WHERE id = ? AND gathering_id = ? AND activity_week <= ? AND deleted_at IS NULL
                )
                """.trimIndent(),
                Boolean::class.java, postId, gatheringId, summary.gathering.lastActivityWeekAt(now).number,
            ) == true
            if (!visible) return@execute null

            GatheringCommentSnapshot(summary.state == GatheringState.ACTIVE, commentPage(postId, after, limit))
        }
    }

    private fun commentPage(postId: Long, after: GatheringCommentAnchor?, limit: Int): List<GatheringComment> {
        val boundary = if (after == null) "" else "AND (created_at, id) < (?, ?)"
        val args = buildList {
            add(postId)
            if (after != null) {
                add(after.createdAt.atOffset(ZoneOffset.UTC))
                add(after.id)
            }
            add(limit)
        }
        return jdbc.query(
            """
            WITH page AS (
                SELECT id, author_user_id, body, created_at, edited_at
                FROM gathering_activity_post_comments
                WHERE post_id = ? AND deleted_at IS NULL
                $boundary
                ORDER BY created_at DESC, id DESC
                LIMIT ?
            )
            SELECT c.*, author.name, $AUTHOR_WITHDRAWN AS author_withdrawn
            FROM page c
            JOIN users author ON author.id = c.author_user_id
            ORDER BY c.created_at DESC, c.id DESC
            """.trimIndent(),
            { rs, _ ->
                GatheringComment(
                    anchor = GatheringCommentAnchor(
                        rs.getObject("created_at", OffsetDateTime::class.java).toInstant(),
                        rs.getLong("id"),
                    ),
                    authorId = UserId(rs.getLong("author_user_id")),
                    authorName = rs.getString("name"),
                    authorWithdrawn = rs.getBoolean("author_withdrawn"),
                    body = rs.getString("body"),
                    editedAt = rs.getObject("edited_at", OffsetDateTime::class.java)?.toInstant(),
                )
            },
            *args.toTypedArray(),
        )
    }

    override fun list(afterId: Long?, limit: Int): List<GatheringSummary> = persistence {
        require(limit > 0) { "Gathering query limit must be positive." }
        val now = now()
        jdbc.query(
            "$SUMMARY_SQL AND g.id > ? ORDER BY g.id LIMIT ?",
            { rs, _ -> rs.summaryAt(now) }, afterId ?: Long.MIN_VALUE, limit,
        )
    }

    override fun listByDate(asOf: Instant, after: GatheringDateKey?, limit: Int): List<GatheringSummary> = persistence {
        val cursorCondition = if (after == null) "" else
            "AND ($START_DATE < ? OR ($START_DATE = ? AND (?, g.id) > (?, ?)))"
        val parameters = buildList {
            add(asOf.atOffset(ZoneOffset.UTC))
            if (after != null) {
                add(after.date)
                add(after.date)
                add(GatheringListKind.GATHERING.ordinal)
                add(after.kind.ordinal)
                add(after.id)
            }
            add(limit)
        }
        jdbc.query(
            """
            $SUMMARY_SQL AND g.created_at <= ?
            $cursorCondition
            ORDER BY $START_DATE DESC, g.id
            LIMIT ?
            """.trimIndent(),
            { row, _ -> row.summaryAt(asOf) },
            *parameters.toTypedArray(),
        )
    }

    override fun listByRecruitment(
        asOf: Instant,
        after: GatheringRecruitmentAnchor?,
        limit: Int,
        onlyRecruitingOrActive: Boolean,
    ): List<GatheringSummary> = persistence {
        require(limit > 0) { "Gathering query limit must be positive." }
        val cutoff = asOf.atOffset(ZoneOffset.UTC)
        val visibilityCondition = if (onlyRecruitingOrActive) {
            """AND (g.capacity IS NULL OR g.recruitment_closes_at > ? OR
                    (participants.has_member_at_close AND g.recruitment_closes_at >= ?
                     AND (g.activity_ended_at IS NULL OR g.activity_ended_at > ?)))"""
        } else ""
        val cursorCondition = if (after == null) "" else {
            "AND ($RECRUITMENT_ORDER) > (?, ?, ?)"
        }
        val parameters = buildList {
            add(cutoff)
            if (onlyRecruitingOrActive) {
                add(cutoff)
                add(Gathering.earliestActiveRecruitmentClosingAt(asOf).atOffset(ZoneOffset.UTC))
                add(cutoff)
            }
            if (after != null) {
                add(cutoff)
                add(after.closesAt <= asOf)
                add(after.closesAt.atOffset(ZoneOffset.UTC))
                add(after.id)
            }
            add(cutoff)
            add(limit)
        }
        jdbc.query(
            """
            $SUMMARY_SQL
              AND g.created_at <= ?
              $visibilityCondition
              $cursorCondition
            ORDER BY $RECRUITMENT_ORDER
            LIMIT ?
            """.trimIndent(),
            { rs, _ -> rs.summaryAt(asOf) },
            *parameters.toTypedArray(),
        )
    }

    override fun removeMember(gatheringId: Long, userId: UserId) {
        persistence {
            writes.executeWithoutResult {
                val leader = lockPostGathering(gatheringId) ?: throw GatheringNotFoundException()
                val summary = findAt(gatheringId, now()) ?: throw GatheringNotFoundException()
                if (summary.state !in setOf(GatheringState.SCHEDULED, GatheringState.ACTIVE) || leader == userId.value) {
                    throw GatheringMembershipClosedException()
                }
                if (!memberExists(gatheringId, userId)) return@executeWithoutResult
                if (summary.participantCount <= 2) throw GatheringMembershipClosedException()
                jdbc.update("DELETE FROM gathering_members WHERE gathering_id = ? AND user_id = ?", gatheringId, userId.value)
            }
        }
    }

    override fun update(gatheringId: Long, definition: GatheringDefinition, members: Set<UserId>) {
        persistence {
            writes.executeWithoutResult {
                (members + definition.leaderId).sortedBy { it.value }.forEach(::requireApprovedParticipant)
                val previousLeader = lockPostGathering(gatheringId) ?: throw GatheringNotFoundException()
                val now = now()
                val summary = findAt(gatheringId, now) ?: throw GatheringNotFoundException()
                if (summary.state !in setOf(GatheringState.SCHEDULED, GatheringState.ACTIVE)) {
                    throw GatheringMembershipClosedException()
                }
                val end = checkNotNull(definition.endDate)
                val today = now.atZone(ZoneId.of("Asia/Seoul")).toLocalDate()
                if (end < today || (summary.state == GatheringState.ACTIVE &&
                        definition.recruitmentClosesAt != summary.gathering.definition.recruitmentClosesAt)
                ) throw InvalidGatheringTargetException()
                val target = findParticipationTarget(gatheringId)
                val currentEnd = jdbc.query(
                    """
                    SELECT g.activity_ended_at FROM generations g
                    JOIN gathering_target_generations t ON t.generation_id = g.id
                    WHERE t.gathering_id = ? AND ? BETWEEN g.activity_started_at AND g.activity_ended_at FOR SHARE OF g
                    """.trimIndent(),
                    { rs, _ -> rs.getObject(1, java.time.LocalDate::class.java) }, gatheringId, today,
                ).singleOrNull()
                if (currentEnd != null && end > currentEnd) throw InvalidGatheringTargetException()
                val joined = jdbc.query(
                    "SELECT user_id, joined_at FROM gathering_members WHERE gathering_id = ?",
                    { rs, _ -> rs.getLong(1) to rs.getObject(2, OffsetDateTime::class.java) }, gatheringId,
                ).toMap()
                members.forEach { member ->
                    if (member.value !in joined && member.value != previousLeader && target != null &&
                        !matchesParticipationTarget(gatheringId, member, now)
                    ) throw GatheringParticipantIneligibleException()
                }
                jdbc.update("DELETE FROM gathering_members WHERE gathering_id = ?", gatheringId)
                jdbc.update(
                    """
                    UPDATE gatherings SET leader_user_id = ?, title = ?, subtitle = ?, thumbnail_reference = ?,
                        open_chat_url = ?, recruitment_closes_at = ?, activity_start_date = ?, activity_end_date = ?
                    WHERE id = ?
                    """.trimIndent(),
                    definition.leaderId.value, definition.title, definition.subtitle.takeIf { it.isNotBlank() },
                    definition.thumbnailReference, definition.openChatUrl, definition.recruitmentClosesAt.atOffset(ZoneOffset.UTC),
                    definition.recruitmentClosesAt.atZone(ZoneId.of("Asia/Seoul")).toLocalDate(), end, gatheringId,
                )
                jdbc.batchUpdate(
                    "INSERT INTO gathering_members (gathering_id, leader_user_id, user_id, joined_at) VALUES (?, ?, ?, ?)",
                    members.map { member ->
                        val joinedAt = joined[member.value] ?: if (member.value == previousLeader) {
                            summary.gathering.createdAt.atOffset(ZoneOffset.UTC)
                        } else now.atOffset(ZoneOffset.UTC)
                        arrayOf<Any>(gatheringId, definition.leaderId.value, member.value, joinedAt)
                    },
                )
            }
        }
    }

    override fun end(gatheringId: Long) {
        persistence {
            writes.executeWithoutResult {
                lockPostGathering(gatheringId) ?: throw GatheringNotFoundException()
                val now = now()
                val summary = findAt(gatheringId, now) ?: throw GatheringNotFoundException()
                if (summary.state == GatheringState.ENDED) return@executeWithoutResult
                if (summary.state != GatheringState.ACTIVE || now <= summary.gathering.definition.recruitmentClosesAt) {
                    throw GatheringNotActiveException()
                }
                jdbc.update("UPDATE gatherings SET activity_ended_at = ? WHERE id = ?", now.atOffset(ZoneOffset.UTC), gatheringId)
            }
        }
    }

    override fun delete(gatheringId: Long) {
        persistence {
            writes.executeWithoutResult {
                lockPostGathering(gatheringId) ?: throw GatheringNotFoundException()
                val hasHistory = jdbc.queryForObject(
                    "SELECT EXISTS (SELECT 1 FROM gathering_activity_posts WHERE gathering_id = ?)",
                    Boolean::class.java, gatheringId,
                )
                if (hasHistory == true) throw GatheringDeletionConflictException()
                jdbc.update("UPDATE gatherings SET deleted_at = ? WHERE id = ?", now().atOffset(ZoneOffset.UTC), gatheringId)
            }
        }
    }

    override fun addMember(gatheringId: Long, userId: UserId) {
        persistence {
            writes.executeWithoutResult {
                // Keep the account → gathering order used by activity writes.
                val approved = lockApprovedParticipant(userId)
                // The same lock must be held by any writer that changes capacity or the recruitment deadline.
                val leaderId = jdbc.query(
                    "SELECT leader_user_id FROM gatherings WHERE id = ? AND deleted_at IS NULL FOR UPDATE",
                    { rs, _ -> rs.getLong(1) }, gatheringId,
                ).singleOrNull() ?: throw GatheringNotFoundException()
                if (userId.value == leaderId || memberExists(gatheringId, userId)) return@executeWithoutResult

                val now = now()
                val summary = findAt(gatheringId, now) ?: throw GatheringNotFoundException()
                if (summary.state != GatheringState.SCHEDULED && summary.state != GatheringState.RECRUITING && summary.state != GatheringState.ACTIVE) {
                    throw GatheringMembershipClosedException()
                }
                if (!approved || !matchesParticipationTarget(gatheringId, userId, now)) {
                    throw GatheringParticipantIneligibleException()
                }
                jdbc.update(
                    "INSERT INTO gathering_members (gathering_id, leader_user_id, user_id, joined_at) VALUES (?, ?, ?, ?)",
                    gatheringId, leaderId, userId.value, now.atOffset(ZoneOffset.UTC),
                )
            }
        }
    }

    private fun requireApprovedParticipant(userId: UserId) {
        if (!lockApprovedParticipant(userId)) throw GatheringParticipantIneligibleException()
    }

    private fun lockApprovedParticipant(userId: UserId): Boolean = jdbc.query(
        """
        SELECT u.id FROM users u JOIN members member ON member.user_id = u.id
        WHERE u.id = ? AND u.deleted_at IS NULL AND member.review_status = 'APPROVED'
          AND (NOT EXISTS (SELECT 1 FROM memberships WHERE user_id = u.id)
               OR EXISTS (SELECT 1 FROM memberships WHERE user_id = u.id AND status <> 'WITHDRAWN'))
        FOR SHARE OF u, member
        """.trimIndent(),
        { rs, _ -> rs.getLong(1) }, userId.value,
    ).isNotEmpty()

    private fun matchesParticipationTarget(gatheringId: Long, userId: UserId, now: Instant): Boolean {
        val today = now.atZone(ZoneId.of("Asia/Seoul")).toLocalDate()
        return jdbc.queryForObject(
            """
            WITH target_generations AS (
                SELECT generation_id FROM gathering_target_generations WHERE gathering_id = ?
            ), target_categories AS (
                SELECT member_category FROM gathering_target_member_categories WHERE gathering_id = ?
            ), active_staff AS (
                SELECT 1 FROM memberships ms JOIN generations gen ON gen.id = ms.generation_id
                WHERE ms.user_id = ? AND ms.status = 'STAFF' AND ?::date BETWEEN gen.activity_started_at AND gen.activity_ended_at
            )
            SELECT (NOT EXISTS (SELECT 1 FROM target_generations) AND NOT EXISTS (SELECT 1 FROM target_categories))
               OR EXISTS (
                SELECT 1
                FROM memberships ms JOIN generations gen ON gen.id = ms.generation_id
                WHERE ms.user_id = ? AND ms.status <> 'WITHDRAWN'
                  AND (NOT EXISTS (SELECT 1 FROM target_generations)
                       OR ms.generation_id IN (SELECT generation_id FROM target_generations))
                  AND (NOT EXISTS (SELECT 1 FROM target_categories)
                       OR CASE
                           WHEN ms.status = 'STAFF' AND ?::date BETWEEN gen.activity_started_at AND gen.activity_ended_at
                               THEN 'ACTIVE_STAFF'
                           WHEN ms.status = 'STAFF' AND gen.activity_ended_at < ?::date
                               AND NOT EXISTS (SELECT 1 FROM active_staff) THEN 'FORMER_STAFF'
                           WHEN ms.status IN ('PLAYER', 'OB', 'COMPLETED_MEMBER') THEN ms.status
                       END IN (SELECT member_category FROM target_categories))
                FOR SHARE OF ms
            )
            """.trimIndent(),
            Boolean::class.java,
            gatheringId, gatheringId, userId.value, today, userId.value, today, today,
        ) == true
    }

    internal fun findAt(id: Long, now: Instant): GatheringSummary? = jdbc.query(
        "$SUMMARY_SQL AND g.id = ?", { rs, _ -> rs.summaryAt(now) }, id,
    ).singleOrNull()

    private fun memberExists(gatheringId: Long, userId: UserId): Boolean = jdbc.queryForObject(
        "SELECT EXISTS (SELECT 1 FROM gathering_members WHERE gathering_id = ? AND user_id = ?)",
        Boolean::class.java, gatheringId, userId.value,
    ) == true

    private fun ResultSet.summaryAt(now: Instant): GatheringSummary {
        val definition = GatheringDefinition(
            leaderId = UserId(getLong("leader_user_id")),
            title = getString("title"),
            subtitle = getString("subtitle").orEmpty(),
            thumbnailReference = getString("thumbnail_reference"),
            capacity = getObject("capacity", Int::class.javaObjectType),
            recruitmentClosesAt = getObject("recruitment_closes_at", OffsetDateTime::class.java).toInstant(),
            endDate = getObject("activity_end_date", java.time.LocalDate::class.java),
            openChatUrl = getString("open_chat_url"),
        )
        val gathering = Gathering(
            id = getLong("id"),
            definition = definition,
            createdAt = getObject("created_at", OffsetDateTime::class.java).toInstant(),
            activityEndedAt = getObject("activity_ended_at", OffsetDateTime::class.java)?.toInstant(),
        )
        return GatheringSummary(
            gathering, getInt("member_count") + 1, gathering.stateAt(now, getBoolean("has_member_at_close")),
        )
    }

    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)

    private inline fun <T> persistence(block: () -> T): T = try {
        block()
    } catch (failure: DataAccessException) {
        throw GatheringPersistenceException(failure)
    } catch (failure: TransactionException) {
        throw GatheringPersistenceException(failure)
    }

    private companion object {
        val AUTHOR_WITHDRAWN = """
            (author.deleted_at IS NOT NULL OR (
                EXISTS (SELECT 1 FROM memberships m WHERE m.user_id = author.id)
                AND NOT EXISTS (
                    SELECT 1 FROM memberships m WHERE m.user_id = author.id AND m.status <> 'WITHDRAWN'
                )
            ))
        """.trimIndent()

        val ACTIVITY_POST_COLUMNS = """
            p.id, p.activity_week, p.created_at, p.author_user_id, author.name, p.body,
            p.photo_references[1:3] AS preview_photos,
            cardinality(p.photo_references) AS photo_count,
            likes.total AS like_count, likes.mine AS liked_by_me,
            (SELECT count(*) FROM gathering_activity_post_comments c
             WHERE c.post_id = p.id AND c.deleted_at IS NULL) AS comment_count
        """.trimIndent()

        val ACTIVITY_POST_JOINS = """
            JOIN users author ON author.id = p.author_user_id
            CROSS JOIN LATERAL (
                SELECT count(*) AS total, coalesce(bool_or(l.user_id = ?), false) AS mine
                FROM gathering_activity_post_likes l
                WHERE l.post_id = p.id
            ) likes
        """.trimIndent()

        val PARTICIPANTS_SQL = """
            SELECT g.title, g.subtitle, g.thumbnail_reference, g.capacity, g.open_chat_url,
                   participant.id AS user_id, participant.name, participant.is_leader,
                   representative.generation_id, representative.generation_number, representative.position, representative.status
            FROM gatherings g
            LEFT JOIN LATERAL (
                SELECT u.id, u.name, roster.joined_at, roster.is_leader
                FROM (
                    SELECT g.leader_user_id AS user_id, g.created_at AS joined_at, true AS is_leader
                    UNION ALL
                    SELECT gm.user_id, gm.joined_at, false FROM gathering_members gm WHERE gm.gathering_id = g.id
                ) roster
                JOIN users u ON u.id = roster.user_id AND u.deleted_at IS NULL
                WHERE NOT EXISTS (SELECT 1 FROM memberships past WHERE past.user_id = u.id)
                   OR EXISTS (SELECT 1 FROM memberships active WHERE active.user_id = u.id AND active.status <> 'WITHDRAWN')
            ) participant ON true
            LEFT JOIN LATERAL (
                SELECT gen.id AS generation_id, gen.number AS generation_number, ms.position, ms.status
                FROM memberships ms
                JOIN generations gen ON gen.id = ms.generation_id
                WHERE ms.user_id = participant.id AND ms.status <> 'WITHDRAWN'
                ORDER BY gen.number DESC
                LIMIT 1
            ) representative ON true
            WHERE g.id = ? AND g.deleted_at IS NULL
            ORDER BY participant.is_leader DESC, participant.joined_at, participant.id
        """.trimIndent()

        const val RECRUITMENT_ORDER = "(g.recruitment_closes_at <= ?), g.recruitment_closes_at, g.id"
        const val START_DATE = "(g.recruitment_closes_at AT TIME ZONE 'Asia/Seoul')::date"

        val SUMMARY_SQL = """
            SELECT g.*, participants.member_count, participants.has_member_at_close
            FROM gatherings g
            CROSS JOIN LATERAL (
                SELECT count(*) AS member_count,
                       coalesce(bool_or(m.joined_at < g.recruitment_closes_at), false) AS has_member_at_close
                FROM gathering_members m
                WHERE m.gathering_id = g.id
            ) participants
            WHERE g.deleted_at IS NULL
        """.trimIndent()
    }
}
