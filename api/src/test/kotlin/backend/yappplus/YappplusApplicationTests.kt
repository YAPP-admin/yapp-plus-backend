package backend.yappplus

import backend.yappplus.auth.ApiClientProperties
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.FunSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import

@SpringBootTest(
    classes = [YappplusApplication::class],
    properties = [
        "yappplus.client.web-app-origin=https://web.example.test",
        "yappplus.client.cors-allowed-origins=https://web.example.test,https://admin.example.test",
        "yappplus.client.android-auth-return-uri=yappplus://auth/callback",
    ],
)
@Import(ApiTestContainerConfiguration::class)
@ApplyExtension(SpringExtension::class)
class YappplusApplicationTests @Autowired constructor(
    private val clientProperties: ApiClientProperties,
) : FunSpec({
    test("PostgreSQL을 포함한 application context가 실행된다") {
    }

    test("클라이언트 origin과 return URI를 외부 설정으로 주입한다") {
        clientProperties.webAppOrigin shouldBe "https://web.example.test"
        clientProperties.corsAllowedOrigins shouldBe "https://web.example.test,https://admin.example.test"
        clientProperties.androidAuthReturnUri shouldBe "yappplus://auth/callback"
    }
})
