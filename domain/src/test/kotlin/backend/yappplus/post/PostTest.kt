package backend.yappplus.post

import backend.yappplus.user.CohortId
import backend.yappplus.user.MembershipId
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import java.time.Instant

class PostTest : FunSpec({
    val publishedAt = Instant.parse("2026-10-13T01:00:00Z")
    val deadlineAt = Instant.parse("2026-10-20T14:59:59Z")

    test("과제 게시글에는 제출 상세가 필요하다") {
        shouldThrow<IllegalArgumentException> {
            aPost(
                categoryCode = PostCategoryCode.ASSIGNMENT,
                assignmentDetails = null,
                publishedAt = publishedAt,
            )
        }
    }

    test("과제 게시글은 열람 대상과 제출 대상을 각각 가질 수 있다") {
        aPost(
            categoryCode = PostCategoryCode.ASSIGNMENT,
            assignmentDetails = AssignmentPostDetails(
                deadlineAt = deadlineAt,
                submissionUrl = "https://example.com/submit",
                submissionAudienceSetId = AudienceSetId(2),
            ),
            publishedAt = publishedAt,
        )
    }

    test("게시글 이미지는 JPEG 또는 PNG이며 10MB 이하여야 한다") {
        shouldThrow<IllegalArgumentException> {
            PostImageMetadata(
                storageKey = "posts/1/image.gif",
                originalFilename = "image.gif",
                contentType = "image/gif",
                sizeBytes = 1_024,
                displayOrder = 0,
            )
        }
    }

    test("이미지 표시 순서는 게시글 안에서 중복될 수 없다") {
        shouldThrow<IllegalArgumentException> {
            aPost(
                categoryCode = PostCategoryCode.SESSION,
                assignmentDetails = null,
                publishedAt = publishedAt,
                images = listOf(
                    anImage("posts/1/first.png", 0),
                    anImage("posts/1/second.png", 0),
                ),
            )
        }
    }
})

private fun aPost(
    categoryCode: PostCategoryCode,
    assignmentDetails: AssignmentPostDetails?,
    publishedAt: Instant,
    images: List<PostImageMetadata> = emptyList(),
) = Post(
    cohortId = CohortId(29),
    authorMembershipId = MembershipId(1),
    visibilityAudienceSetId = AudienceSetId(1),
    categoryCode = categoryCode,
    title = "공지",
    contentMarkdown = "## 내용",
    publishedAt = publishedAt,
    assignmentDetails = assignmentDetails,
    images = images,
)

private fun anImage(storageKey: String, displayOrder: Int) = PostImageMetadata(
    storageKey = storageKey,
    originalFilename = "image.png",
    contentType = "image/png",
    sizeBytes = 1_024,
    displayOrder = displayOrder,
)
