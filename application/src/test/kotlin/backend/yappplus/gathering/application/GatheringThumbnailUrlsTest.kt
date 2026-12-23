package backend.yappplus.gathering.application

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class GatheringThumbnailUrlsTest : FunSpec({
    test("공개 HTTPS 주소는 쿼리 문자열을 포함해 그대로 반환한다") {
        val thumbnails = GatheringThumbnailUrls { error("공개 주소는 서명하지 않는다") }
        val url = "https://images.example.test/cover.png?size=large"
        thumbnails.resolve(url) shouldBe url
    }

    test("기존 대표 이미지 키는 매 조회에 읽기 URL을 발급한다") {
        var requests = 0
        val thumbnails = GatheringThumbnailUrls { key ->
            "https://images.example.test/$key?request=${++requests}"
        }
        thumbnails.resolve("gathering/cover") shouldBe "https://images.example.test/gathering/cover?request=1"
        thumbnails.resolve("gathering/cover") shouldBe "https://images.example.test/gathering/cover?request=2"
    }

    test("다른 이미지 경로와 사용할 수 없는 주소는 기본 이미지로 처리한다") {
        val thumbnails = GatheringThumbnailUrls { error("대표 이미지 경로 외에는 서명하지 않는다") }
        listOf(
            "gathering-post-uploads/private.png",
            "gathering/../private.png",
            "gathering/",
            "http://images.example.test/cover.png",
            "//images.example.test/cover.png",
            "https:/cover.png",
            "https://user:password@images.example.test/cover.png",
        ).forEach { thumbnails.resolve(it) shouldBe "" }
    }

    test("이미지 저장소에서 읽기 URL을 발급할 수 없으면 기본 이미지로 처리한다") {
        val thumbnails = GatheringThumbnailUrls { throw GatheringPhotoUnavailableException() }
        thumbnails.resolve("gathering/cover") shouldBe ""
    }
})
