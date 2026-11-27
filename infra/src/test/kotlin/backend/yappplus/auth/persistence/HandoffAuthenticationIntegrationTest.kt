package backend.yappplus.auth.persistence

import backend.yappplus.auth.application.AuthenticationDecisionPort
import backend.yappplus.auth.application.BrowserAuthentication
import backend.yappplus.auth.application.BrowserAuthorization
import backend.yappplus.auth.application.BrowserCallback
import backend.yappplus.auth.application.ClientType
import backend.yappplus.auth.application.NativeOidcCredential
import backend.yappplus.auth.application.OidcIdentity
import backend.yappplus.auth.application.OidcPort
import backend.yappplus.user.OidcProvider
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import java.time.Instant
import java.util.UUID

@SpringBootTest(
    classes = [AuthPersistenceAdapterIntegrationTest.TestApplication::class],
    properties = ["spring.config.import=classpath:application-db.yml"],
)
@ApplyExtension(SpringExtension::class)
internal class HandoffAuthenticationIntegrationTest @Autowired constructor(
    private val state: OidcStateStore,
    private val transactionManager: PlatformTransactionManager,
    private val jdbc: JdbcTemplate,
) : BehaviorSpec({
    val now = Instant.parse("2026-10-26T00:00:00Z")
    val code = "handoff-rollback-${UUID.randomUUID()}"
    val identity = OidcIdentity(OidcProvider.KAKAO, "handoff-rollback-subject", null)

    afterSpec { jdbc.update("DELETE FROM oidc_mobile_handoffs WHERE code_hash = ?", code) }

    given("사용 가능한 모바일 handoff가 있으면") {
        state.createMobileHandoff(code, identity, now.plusSeconds(600))
        val oidc = object : OidcPort {
            override fun consumeMobileHandoff(code: String): OidcIdentity = state.consumeMobileHandoff(code, now)
            override fun verifyNative(credential: NativeOidcCredential): OidcIdentity = error("사용하지 않음")
            override fun startBrowser(provider: OidcProvider, clientType: ClientType): BrowserAuthorization = error("사용하지 않음")
            override fun completeBrowser(callback: BrowserCallback): BrowserAuthentication = error("사용하지 않음")
        }
        val adapter = JpaHandoffAuthenticationAdapter(
            oidc,
            AuthenticationDecisionPort { _, _, _ -> error("로그인 판정 실패") },
            transactionManager,
        )

        `when`("handoff 소비 뒤 로그인 판정이 실패하면") {
            then("소비 기록도 같은 트랜잭션에서 롤백한다") {
                shouldThrow<IllegalStateException> { adapter.authenticate(code, now, 600) }
                jdbc.queryForObject("SELECT consumed_at IS NULL FROM oidc_mobile_handoffs WHERE code_hash = ?", Boolean::class.java, code) shouldBe true
                state.consumeMobileHandoff(code, now) shouldBe identity
            }
        }
    }
})
