package backend.yappplus.auth.apple

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

internal class AppleRevokeResponseTest : FunSpec({
    test("Apple 200은 이미 무효화된 토큰도 철회 완료로 기록한다") {
        classifyRevokeResponse(200, "") shouldBe AppleRevokeResult.Succeeded
    }

    test("Apple의 문서화된 400 오류도 설정 교정 후 재시도할 수 있게 남긴다") {
        classifyRevokeResponse(400, "{\"error\":\"invalid_client\",\"detail\":\"do-not-store\"}") shouldBe
            AppleRevokeResult.Retry("apple_invalid_client")
        classifyRevokeResponse(400, "{\"error\":\"invalid_grant\"}") shouldBe
            AppleRevokeResult.Retry("apple_invalid_grant")
    }

    test("알 수 없거나 잘못된 400 응답은 암호문을 유지한 채 재시도한다") {
        classifyRevokeResponse(400, "{\"error\":\"new_provider_error\"}") shouldBe
            AppleRevokeResult.Retry("provider_400_unclassified")
        classifyRevokeResponse(400, "not-json") shouldBe AppleRevokeResult.Retry("provider_400_unclassified")
    }

    test("Apple 429와 서버 오류는 재시도한다") {
        classifyRevokeResponse(429, "") shouldBe AppleRevokeResult.Retry("provider_429")
        classifyRevokeResponse(503, "") shouldBe AppleRevokeResult.Retry("provider_503")
    }
})
