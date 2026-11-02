package backend.yappplus.auth.apple

import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class AppleJwksHttpSourceTest : FunSpec({
    test("공개키를 캐시하고 알 수 없는 Key ID에서는 강제로 갱신한다") {
        val key = RSAKeyGenerator(2048).keyID("apple-key").generate().toPublicJWK()
        var fetches = 0
        val source = AppleJwksHttpSource(
            AppleKeysFetcher { fetches++; "{\"keys\":[${key.toJSONString()}]}" },
            Clock.fixed(Instant.parse("2026-11-02T00:00:00Z"), ZoneOffset.UTC),
        )

        source.get(false).keys.single().keyID shouldBe "apple-key"
        source.get(false).keys.single().keyID shouldBe "apple-key"
        fetches shouldBe 1
        source.get(true).keys.single().keyID shouldBe "apple-key"
        fetches shouldBe 2
    }
})
