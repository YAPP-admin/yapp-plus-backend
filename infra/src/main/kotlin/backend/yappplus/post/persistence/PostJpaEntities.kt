package backend.yappplus.post.persistence

import backend.yappplus.post.AudienceMembershipRole
import backend.yappplus.post.AudienceTargetScope
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.IdClass
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.io.Serializable
import java.time.Instant

@Entity
@Table(name = "post_categories")
internal class PostCategoryJpaEntity(
    @Id
    @Column(name = "code", nullable = false, length = 50)
    var code: String,

    @Column(name = "display_name", nullable = false, length = 100)
    var displayName: String,

    @Column(name = "is_active", nullable = false)
    var isActive: Boolean = true,
)

@Entity
@Table(name = "audience_sets")
internal class AudienceSetJpaEntity(
    @Column(name = "owner_generation_id", nullable = false, updatable = false)
    var ownerGenerationId: Long,

    @Column(name = "created_by_user_id", nullable = false, updatable = false)
    var createdByUserId: Long,

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
)

@Entity
@Table(
    name = "audience_role_targets",
    uniqueConstraints = [
        UniqueConstraint(
            name = "uk_audience_role_targets_set_scope_role",
            columnNames = ["audience_set_id", "target_scope", "membership_role"],
        ),
    ],
)
internal class AudienceRoleTargetJpaEntity(
    @Column(name = "audience_set_id", nullable = false, updatable = false)
    var audienceSetId: Long,

    @Enumerated(EnumType.STRING)
    @Column(name = "target_scope", nullable = false, updatable = false, length = 20)
    var targetScope: AudienceTargetScope,

    @Enumerated(EnumType.STRING)
    @Column(name = "membership_role", nullable = false, updatable = false, length = 20)
    var membershipRole: AudienceMembershipRole,

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
)

@Entity
@Table(
    name = "audience_staff_targets",
    uniqueConstraints = [
        UniqueConstraint(
            name = "uk_audience_staff_targets_set_scope",
            columnNames = ["audience_set_id", "target_scope"],
        ),
    ],
)
internal class AudienceStaffTargetJpaEntity(
    @Column(name = "audience_set_id", nullable = false, updatable = false)
    var audienceSetId: Long,

    @Enumerated(EnumType.STRING)
    @Column(name = "target_scope", nullable = false, updatable = false, length = 20)
    var targetScope: AudienceTargetScope,

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
)

@Entity
@Table(
    name = "audience_user_targets",
    uniqueConstraints = [
        UniqueConstraint(
            name = "uk_audience_user_targets_set_user",
            columnNames = ["audience_set_id", "user_id"],
        ),
    ],
)
internal class AudienceUserTargetJpaEntity(
    @Column(name = "audience_set_id", nullable = false, updatable = false)
    var audienceSetId: Long,

    @Column(name = "user_id", nullable = false, updatable = false)
    var userId: Long,

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
)

@Entity
@Table(name = "posts")
internal class PostJpaEntity(
    @Column(name = "generation_id", nullable = false, updatable = false)
    var generationId: Long,

    @Column(name = "author_user_id", nullable = false, updatable = false)
    var authorUserId: Long,

    @Column(name = "visibility_audience_set_id", updatable = false)
    var visibilityAudienceSetId: Long? = null,

    @Column(name = "category_code", nullable = false, updatable = false, length = 50)
    var categoryCode: String,

    @Column(name = "audience_kind", nullable = false, updatable = false, length = 20)
    var audienceKind: String,

    @Column(name = "audience_group", updatable = false, length = 30)
    var audienceGroup: String? = null,

    @Column(name = "title", nullable = false, length = 200)
    var title: String,

    @Column(name = "content_markdown", nullable = false, columnDefinition = "TEXT")
    var contentMarkdown: String,

    @Column(name = "published_at", nullable = false, updatable = false)
    var publishedAt: Instant,

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
)

@Entity
@Table(name = "assignment_post_details")
internal class AssignmentPostDetailJpaEntity(
    @Id
    @Column(name = "post_id", nullable = false, updatable = false)
    var postId: Long,

    @Column(name = "generation_id", nullable = false, updatable = false)
    var generationId: Long,

    @Column(name = "deadline_at")
    var deadlineAt: Instant? = null,

    @Column(name = "deadline_date", nullable = false)
    var deadlineDate: java.time.LocalDate,

    @Column(name = "submission_url", nullable = false, length = 2_048)
    var submissionUrl: String,

    @Column(name = "submission_link_text", nullable = false, length = 200)
    var submissionLinkText: String,

    @Column(name = "submission_audience_set_id", updatable = false)
    var submissionAudienceSetId: Long? = null,
)

@Entity
@Table(
    name = "post_images",
    uniqueConstraints = [
        UniqueConstraint(name = "uk_post_images_storage_key", columnNames = ["storage_key"]),
        UniqueConstraint(
            name = "uk_post_images_post_display_order",
            columnNames = ["post_id", "display_order"],
        ),
    ],
)
internal class PostImageJpaEntity(
    @Column(name = "post_id", nullable = false, updatable = false)
    var postId: Long,

    @Column(name = "storage_key", nullable = false, updatable = false, length = 1_024)
    var storageKey: String,

    @Column(name = "original_filename", nullable = false, updatable = false, length = 255)
    var originalFilename: String,

    @Column(name = "content_type", nullable = false, updatable = false, length = 50)
    var contentType: String,

    @Column(name = "size_bytes", nullable = false, updatable = false)
    var sizeBytes: Long,

    @Column(name = "display_order", nullable = false)
    var displayOrder: Int,

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
)

internal data class PostAcknowledgementId(
    var postId: Long = 0,
    var userId: Long = 0,
) : Serializable

@Entity
@Table(name = "post_acknowledgements")
@IdClass(PostAcknowledgementId::class)
internal class PostAcknowledgementJpaEntity(
    @Id
    @Column(name = "post_id", nullable = false, updatable = false)
    var postId: Long,

    @Id
    @Column(name = "user_id", nullable = false, updatable = false)
    var userId: Long,

    @Column(name = "acknowledged_at", nullable = false, updatable = false)
    var acknowledgedAt: Instant,
)
