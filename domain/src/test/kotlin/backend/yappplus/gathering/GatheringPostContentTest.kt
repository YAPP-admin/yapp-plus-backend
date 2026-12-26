package backend.yappplus.gathering

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class GatheringPostContentTest : FunSpec({
    test("COM-03에 따라 사진 한 장과 본문 없는 인증 내용을 허용한다") {
        val content = GatheringPostContent(null, listOf("photo-1"))

        content.body shouldBe null
        content.photoReferences shouldBe listOf("photo-1")
    }

    test("사진 10장과 본문 500자를 허용한다") {
        val photos = List(10) { "photo-$it" }
        val body = "글".repeat(500)
        val content = GatheringPostContent(body, photos)

        content.body shouldBe body
        content.photoReferences shouldBe photos
    }

    test("사진이 없거나 11장이거나 사진 참조가 비어 있으면 거절한다") {
        shouldThrow<IllegalArgumentException> { GatheringPostContent(null, emptyList()) }
        shouldThrow<IllegalArgumentException> { GatheringPostContent(null, List(11) { "photo-$it" }) }
        shouldThrow<IllegalArgumentException> { GatheringPostContent(null, listOf(" ")) }
    }

    test("본문이 500자를 초과하면 거절한다") {
        shouldThrow<IllegalArgumentException> { GatheringPostContent("글".repeat(501), listOf("photo-1")) }
    }

    test("COM-03 인증 본문에서 이모지와 결합 문자를 각각 한 글자로 세어 500자까지만 허용한다") {
        val body = "👩‍💻e\u0301".repeat(250)

        GatheringPostContent(body, listOf("photo-1")).body shouldBe body
        shouldThrow<IllegalArgumentException> { GatheringPostContent(body + "글", listOf("photo-1")) }
    }

    test("사진 순서를 바꾸면 첫 번째 사진이 대표 사진이 된다") {
        GatheringPostContent(null, listOf("photo-1", "photo-2")).representativePhotoReference shouldBe "photo-1"
        GatheringPostContent(null, listOf("photo-2", "photo-1")).representativePhotoReference shouldBe "photo-2"
    }

    test("호출자가 전달하거나 조회한 목록을 바꿔도 검증된 사진 목록을 유지한다") {
        val photos = mutableListOf("photo-1", "photo-2")
        val content = GatheringPostContent(null, photos)
        photos.clear()
        shouldThrow<UnsupportedOperationException> { (content.photoReferences as MutableList<String>).clear() }

        content.photoReferences shouldBe listOf("photo-1", "photo-2")
    }
})
