package backend.yappplus.auth.persistence

import backend.yappplus.auth.application.ClientType
import backend.yappplus.auth.application.OidcAuthenticationException
import backend.yappplus.auth.application.OidcAuthorizationException
import backend.yappplus.auth.application.OidcIdentity
import backend.yappplus.auth.application.RegistrationTokenInvalidException
import backend.yappplus.auth.application.RegistrationTokenPort
import backend.yappplus.auth.application.SessionInvalidException
import backend.yappplus.auth.application.SessionPort
import backend.yappplus.auth.application.UserPort
import backend.yappplus.auth.config.AuthTokenProperties
import backend.yappplus.user.OidcProvider
import backend.yappplus.user.persistence.UserJpaEntity
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.persistence.autoconfigure.EntityScan
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.data.jpa.repository.config.EnableJpaRepositories
import org.springframework.transaction.annotation.Transactional
import org.testcontainers.postgresql.PostgreSQLContainer
import java.time.Instant

@SpringBootTest(
    classes = [AuthPersistenceAdapterIntegrationTest.TestApplication::class],
    properties = [
        "spring.config.import=classpath:application-db.yml",
        "yappplus.auth.token.access-ttl-seconds=3600",
        "yappplus.auth.token.refresh-ttl-seconds=2592000",
    ],
)
@Transactional
@ApplyExtension(SpringExtension::class)
internal class AuthPersistenceAdapterIntegrationTest @Autowired constructor(
    private val userPort: UserPort,
    private val registrationTokenPort: RegistrationTokenPort,
    private val sessionPort: SessionPort,
    private val oidcStateStore: OidcStateStore,
) : BehaviorSpec({
    val now = Instant.parse("2026-10-14T00:00:00Z")

    given("OIDC identity와 신규 사용자") {
        val identity = OidcIdentity(OidcProvider.KAKAO, "jpa-user-subject", "jpa-user@example.com")

        `when`("사용자를 저장하고 조회하면") {
            val created = userPort.create("JPA 사용자", "+821012345678", identity)

            then("OIDC provider와 subject로 동일 사용자를 찾는다") {
                userPort.find(identity.provider, identity.subject) shouldBe created
            }
        }
    }

    given("일회성 registration token") {
        val identity = OidcIdentity(OidcProvider.APPLE, "registration-subject", null)
        val grant = registrationTokenPort.issue(identity, now.plusSeconds(600))

        then("한 번만 소비할 수 있다") {
            registrationTokenPort.consume(grant.token, now) shouldBe identity
            shouldThrow<RegistrationTokenInvalidException> {
                registrationTokenPort.consume(grant.token, now)
            }
        }
    }

    given("발급된 refresh token") {
        val identity = OidcIdentity(OidcProvider.KAKAO, "session-subject", null)
        val user = userPort.create("세션 사용자", "+821087654321", identity)
        val issued = sessionPort.issue(user.id, now)

        `when`("세션을 갱신하면") {
            val renewed = sessionPort.renew(issued.refreshToken, now.plusSeconds(1))

            then("기존 refresh token은 폐기되고 새 token도 revoke할 수 있다") {
                shouldThrow<SessionInvalidException> {
                    sessionPort.renew(issued.refreshToken, now.plusSeconds(2))
                }
                sessionPort.revoke(renewed.refreshToken, now.plusSeconds(3))
                shouldThrow<SessionInvalidException> {
                    sessionPort.renew(renewed.refreshToken, now.plusSeconds(4))
                }
            }
        }
    }

    given("OIDC authorization state와 mobile handoff") {
        val stateHash = sha256("state")
        oidcStateStore.createAuthorizationAttempt(
            stateHash = stateHash,
            provider = OidcProvider.APPLE,
            clientType = ClientType.WEB,
            expectedNonce = "nonce-hash",
            pkceVerifier = null,
            expiresAt = now.plusSeconds(300),
        )

        then("authorization state는 한 번만 소비된다") {
            oidcStateStore.consumeAuthorizationAttempt(stateHash, OidcProvider.APPLE, now).expectedNonce shouldBe
                "nonce-hash"
            shouldThrow<OidcAuthorizationException> {
                oidcStateStore.consumeAuthorizationAttempt(stateHash, OidcProvider.APPLE, now)
            }
        }

        val handoffIdentity = OidcIdentity(OidcProvider.APPLE, "handoff-subject", null)
        val handoffHash = sha256("handoff")
        oidcStateStore.createMobileHandoff(handoffHash, handoffIdentity, now.plusSeconds(60))

        then("mobile handoff도 한 번만 소비된다") {
            oidcStateStore.consumeMobileHandoff(handoffHash, now) shouldBe handoffIdentity
            shouldThrow<OidcAuthorizationException> {
                oidcStateStore.consumeMobileHandoff(handoffHash, now)
            }
        }
    }

    given("이미 사용한 provider credential") {
        val fingerprint = sha256("credential")
        oidcStateStore.recordCredentialConsumption(fingerprint, OidcProvider.KAKAO, now.plusSeconds(3600))

        then("동일 fingerprint 저장을 거부한다") {
            shouldThrow<OidcAuthenticationException> {
                oidcStateStore.recordCredentialConsumption(fingerprint, OidcProvider.KAKAO, now.plusSeconds(3600))
            }
        }
    }
}) {
    @SpringBootConfiguration
    @EnableAutoConfiguration
    @EntityScan(basePackageClasses = [UserJpaEntity::class, AuthSessionJpaEntity::class])
    @EnableJpaRepositories(basePackageClasses = [AuthUserJpaRepository::class])
    @EnableConfigurationProperties(AuthTokenProperties::class)
    @Import(
        SecureRandomTokenGenerator::class,
        JpaUserPort::class,
        JpaRegistrationTokenPort::class,
        JpaSessionPort::class,
        JpaOidcStateStore::class,
        UserJpaEntity::class,
        RegistrationTokenJpaEntity::class,
        AuthSessionJpaEntity::class,
        OidcAuthorizationAttemptJpaEntity::class,
        OidcMobileHandoffJpaEntity::class,
        OidcCredentialConsumptionJpaEntity::class,
    )
    class TestApplication {
        @Bean
        @ServiceConnection
        fun postgres(): PostgreSQLContainer = PostgreSQLContainer("postgres:17-alpine")
    }
}
