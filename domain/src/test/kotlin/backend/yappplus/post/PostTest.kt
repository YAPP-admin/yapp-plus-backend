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

    test("본문에 이미지 참조가 없어도 별도 첨부를 허용하고 본문 원문을 유지한다") {
        val content = "  일반 본문\n**기호도 텍스트**  "
        val post = aPost(PostCategoryCode.SESSION, GroupAudience(AudienceGroup.ALL_USERS), null, publishedAt,
            content, listOf(anImage("posts/29/first.png", 0)))
        post.contentMarkdown shouldBe content
        post.images.single().storageKey shouldBe "posts/29/first.png"
    }

    test("첨부되지 않은 post-image 문자열을 일반 텍스트로 허용한다") {
        val content = "post-image://등록하지않은키 ![표현](post-image://missing-key)"
        val post = aPost(PostCategoryCode.SESSION, GroupAudience(AudienceGroup.ALL_USERS), null, publishedAt, content)
        post.contentMarkdown shouldBe content
        post.images shouldBe emptyList()
    }

    test("본문과 독립적으로 스무 장까지 허용하되 중복 키와 순서 및 초과 개수는 거절한다") {
        fun post(images: List<PostImageMetadata>) = aPost(PostCategoryCode.SESSION,
            GroupAudience(AudienceGroup.ALL_USERS), null, publishedAt, "일반 본문", images)
        post((0 until 20).map { anImage("image-$it", it) }).images.size shouldBe 20
        shouldThrow<IllegalArgumentException> { post((0 until 21).map { anImage("image-$it", it) }) }
        shouldThrow<IllegalArgumentException> { post(listOf(anImage("same", 0), anImage("same", 1))) }
        shouldThrow<IllegalArgumentException> { post(listOf(anImage("first", 0), anImage("second", 0))) }
    }

    test("기존 마커가 있던 본문도 일반 원문으로 수정하고 별도 이미지를 유지한다") {
        val original = aPost(PostCategoryCode.SESSION, GroupAudience(AudienceGroup.ALL_USERS), null, publishedAt,
            "![사진](post-image://existing)", listOf(anImage("existing", 0)))
        val updated = original.update("제목", "그냥 텍스트", original.images, publishedAt.plusSeconds(1))
        updated.contentMarkdown shouldBe "그냥 텍스트"
        updated.images shouldBe original.images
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
