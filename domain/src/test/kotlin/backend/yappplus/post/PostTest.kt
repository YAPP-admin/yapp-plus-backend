package backend.yappplus.post

import backend.yappplus.user.GenerationId
import backend.yappplus.user.Position
import backend.yappplus.staff.StaffId
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.time.Instant
import java.time.LocalDate

class PostTest : FunSpec({
    val publishedAt = Instant.parse("2026-10-13T01:00:00Z")

    test("과제 공지는 선택한 포지션의 플레이어를 대상으로 하고 제출 상세를 가진다") {
        aPost(
            categoryCode = PostCategoryCode.ASSIGNMENT,
            audience = AssignmentAudience(setOf(Position.PM, Position.DESIGN)),
            assignmentDetails = assignmentDetails(),
            publishedAt = publishedAt,
        )
    }

    test("과제 공지가 그룹 대상을 사용하면 거부한다") {
        shouldThrow<IllegalArgumentException> {
            aPost(
                categoryCode = PostCategoryCode.ASSIGNMENT,
                audience = GroupAudience(AudienceGroup.PLAYER),
                assignmentDetails = assignmentDetails(),
                publishedAt = publishedAt,
            )
        }
    }

    test("비과제 공지가 포지션 대상을 사용하면 거부한다") {
        shouldThrow<IllegalArgumentException> {
            aPost(
                categoryCode = PostCategoryCode.SESSION,
                audience = AssignmentAudience(setOf(Position.SERVER)),
                assignmentDetails = null,
                publishedAt = publishedAt,
            )
        }
    }

    test("공지 생성 시각과 게시 시각이 다르면 예약 게시로 간주하여 거부한다") {
        shouldThrow<IllegalArgumentException> {
            Post(
                generationId = GenerationId(29),
                authorStaffId = StaffId(1),
                categoryCode = PostCategoryCode.SESSION,
                audience = GroupAudience(AudienceGroup.ALL_USERS),
                title = "공지",
                contentMarkdown = "## 내용",
                createdAt = publishedAt.minusSeconds(1),
                publishedAt = publishedAt,
            )
        }
    }

    test("본문에서 같은 이미지 키를 여러 번 참조할 수 있다") {
        aPost(
            categoryCode = PostCategoryCode.SESSION,
            audience = GroupAudience(AudienceGroup.ALL_USERS),
            assignmentDetails = null,
            publishedAt = publishedAt,
            contentMarkdown = "![첫 이미지](post-image://posts/29/first.png)\n![반복](post-image://posts/29/first.png)",
            images = listOf(anImage("posts/29/first.png", 0)),
        )
    }

    test("본문에서 제거된 이미지를 이미지 목록에 남겨두면 거부한다") {
        shouldThrow<IllegalArgumentException> {
            aPost(
                categoryCode = PostCategoryCode.SESSION,
                audience = GroupAudience(AudienceGroup.ALL_USERS),
                assignmentDetails = null,
                publishedAt = publishedAt,
                images = listOf(anImage("posts/29/first.png", 0)),
            )
        }
    }

    test("공지 수정은 제목 본문 이미지와 수정 시각만 변경한다") {
        val original = aPost(
            categoryCode = PostCategoryCode.OPERATION,
            audience = GroupAudience(AudienceGroup.OB),
            assignmentDetails = null,
            publishedAt = publishedAt,
        )
        val updatedAt = publishedAt.plusSeconds(60)

        val updated = original.update("수정 제목", "수정 본문", emptyList(), updatedAt)

        updated.title shouldBe "수정 제목"
        updated.audience shouldBe original.audience
        updated.categoryCode shouldBe original.categoryCode
        updated.publishedAt shouldBe original.publishedAt
        updated.updatedAt shouldBe updatedAt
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
})

private fun aPost(
    categoryCode: PostCategoryCode,
    audience: PostAudience,
    assignmentDetails: AssignmentPostDetails?,
    publishedAt: Instant,
    contentMarkdown: String = "## 내용",
    images: List<PostImageMetadata> = emptyList(),
) = Post(
    generationId = GenerationId(29),
    authorStaffId = StaffId(1),
    categoryCode = categoryCode,
    audience = audience,
    title = "공지",
    contentMarkdown = contentMarkdown,
    createdAt = publishedAt,
    publishedAt = publishedAt,
    assignmentDetails = assignmentDetails,
    images = images,
)

private fun assignmentDetails() = AssignmentPostDetails(
    deadlineDate = LocalDate.parse("2026-10-20"),
    submissionUrl = "https://example.com/submit",
    submissionLinkText = "과제 제출하기",
)

private fun anImage(storageKey: String, displayOrder: Int) = PostImageMetadata(
    storageKey = storageKey,
    originalFilename = "image.png",
    contentType = "image/png",
    sizeBytes = 1_024,
    displayOrder = displayOrder,
)
