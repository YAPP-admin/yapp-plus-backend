package backend.yappplus.auth.persistence

import backend.yappplus.auth.application.ClientType
import backend.yappplus.auth.application.AccessTokenAuthenticationPort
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
import backend.yappplus.user.persistence.MemberJpaEntity
import backend.yappplus.user.persistence.MemberReviewHistoryJpaEntity
import backend.yappplus.user.persistence.MemberReviewHistoryJpaRepository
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
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.data.jpa.repository.config.EnableJpaRepositories
import org.springframework.transaction.annotation.Transactional
import org.testcontainers.postgresql.PostgreSQLContainer
import java.time.Instant
import java.util.UUID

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
    private val accessTokenAuthenticationPort: AccessTokenAuthenticationPort,
    private val oidcStateStore: OidcStateStore,
    private val jdbc: JdbcTemplate,
) : BehaviorSpec({
    val now = Instant.parse("2026-10-14T00:00:00Z")

    given("OIDC 식별 정보와 신규 사용자") {
        val identity = OidcIdentity(OidcProvider.KAKAO, "jpa-user-subject", "jpa-user@example.com")

        `when`("사용자를 저장하고 조회하면") {
            val created = userPort.create("JPA 사용자", "+821012345678", identity)

            then("OIDC 제공자와 주체 식별자로 동일 사용자를 찾는다") {
                userPort.find(identity.provider, identity.subject) shouldBe created
            }
        }
    }

    given("일회성 가입 토큰") {
        val identity = OidcIdentity(OidcProvider.APPLE, "registration-subject", null, UUID.randomUUID(), now)
        val grant = registrationTokenPort.issue(identity, now.plusSeconds(600))

        then("한 번만 소비할 수 있다") {
            registrationTokenPort.consume(grant.token, now) shouldBe identity
            shouldThrow<RegistrationTokenInvalidException> {
                registrationTokenPort.consume(grant.token, now)
            }
        }
    }

    given("발급된 갱신 토큰") {
        val identity = OidcIdentity(OidcProvider.KAKAO, "session-subject", null)
        val user = userPort.create("세션 사용자", "+821087654321", identity)
        val issued = sessionPort.issue(user.id, now)
        val oldSessionId = accessTokenAuthenticationPort.authenticateSession(issued.accessToken, now)!!.sessionId
        jdbc.update("""INSERT INTO notification_device_registrations
            (user_id,session_id,installation_digest,token_digest,installation_ciphertext,token_ciphertext,platform,updated_at)
            VALUES (?,?,?,?,?,?,?,?)""".trimIndent(), user.id, oldSessionId, "a".repeat(64), "b".repeat(64),
            "fid".toByteArray(), "token".toByteArray(), "ANDROID", java.sql.Timestamp.from(now))

        `when`("세션을 갱신하면") {
            val renewed = sessionPort.renew(issued.refreshToken, now.plusSeconds(1))
            val newSessionId = accessTokenAuthenticationPort.authenticateSession(renewed.accessToken, now.plusSeconds(1))!!.sessionId

            then("기존 갱신 토큰은 폐기되고 새 토큰도 폐기할 수 있다") {
                jdbc.queryForObject("SELECT session_id FROM notification_device_registrations WHERE user_id=?", java.util.UUID::class.java, user.id) shouldBe newSessionId
                shouldThrow<SessionInvalidException> {
                    sessionPort.renew(issued.refreshToken, now.plusSeconds(2))
                }
                sessionPort.revoke(renewed.refreshToken, now.plusSeconds(3))
                jdbc.queryForObject("SELECT COUNT(*) FROM notification_device_registrations WHERE user_id=?", Int::class.java, user.id) shouldBe 0
                shouldThrow<SessionInvalidException> {
                    sessionPort.renew(renewed.refreshToken, now.plusSeconds(4))
                }
            }
        }
    }

    given("발급된 access token") {
        val identity = OidcIdentity(OidcProvider.KAKAO, "access-session-subject", null)
        val user = userPort.create("접근 사용자", "+821011111111", identity)
        val issued = sessionPort.issue(user.id, now)

        then("만료 전에는 User 식별자를 반환하고 만료 시각부터 거부한다") {
            accessTokenAuthenticationPort.authenticate(issued.accessToken, now)?.value shouldBe user.id
            accessTokenAuthenticationPort.authenticate(issued.accessToken, issued.accessExpiresAt) shouldBe null
            accessTokenAuthenticationPort.authenticate("unknown-token", now) shouldBe null
        }

        `when`("refresh token을 폐기하면") {
            sessionPort.revoke(issued.refreshToken, now.plusSeconds(1))

            then("연결된 access token도 거부한다") {
                accessTokenAuthenticationPort.authenticate(issued.accessToken, now.plusSeconds(2)) shouldBe null
            }
        }
    }

    given("OIDC 인가 상태와 모바일 인증 인계") {
        val stateHash = sha256("state")
        oidcStateStore.createAuthorizationAttempt(
            stateHash = stateHash,
            provider = OidcProvider.APPLE,
            clientType = ClientType.WEB,
            expectedNonce = "nonce-hash",
            pkceVerifier = null,
            expiresAt = now.plusSeconds(300),
        )

        then("인가 상태는 한 번만 소비된다") {
            oidcStateStore.consumeAuthorizationAttempt(stateHash, OidcProvider.APPLE, now).expectedNonce shouldBe
                "nonce-hash"
            shouldThrow<OidcAuthorizationException> {
                oidcStateStore.consumeAuthorizationAttempt(stateHash, OidcProvider.APPLE, now)
            }
        }

        val handoffIdentity = OidcIdentity(OidcProvider.APPLE, "handoff-subject", null, UUID.randomUUID(), now)
        val handoffHash = sha256("handoff")
        oidcStateStore.createMobileHandoff(handoffHash, handoffIdentity, now.plusSeconds(60))

        then("모바일 인증 인계도 한 번만 소비된다") {
            oidcStateStore.consumeMobileHandoff(handoffHash, now) shouldBe handoffIdentity
            shouldThrow<OidcAuthorizationException> {
                oidcStateStore.consumeMobileHandoff(handoffHash, now)
            }
        }
    }

    given("이미 사용한 제공자 인증 정보") {
        val fingerprint = sha256("credential")
        oidcStateStore.recordCredentialConsumption(fingerprint, OidcProvider.KAKAO, now.plusSeconds(3600))

        then("동일 지문값 저장을 거부한다") {
            shouldThrow<OidcAuthenticationException> {
                oidcStateStore.recordCredentialConsumption(fingerprint, OidcProvider.KAKAO, now.plusSeconds(3600))
            }
        }
    }
}) {
    @SpringBootConfiguration
    @EnableAutoConfiguration
    @EntityScan(basePackageClasses = [UserJpaEntity::class, AuthSessionJpaEntity::class, MemberJpaEntity::class, MemberReviewHistoryJpaEntity::class])
    @EnableJpaRepositories(basePackageClasses = [AuthUserJpaRepository::class, MemberReviewHistoryJpaRepository::class])
    @EnableConfigurationProperties(AuthTokenProperties::class)
    @Import(
        SecureRandomTokenGenerator::class,
        JpaUserPort::class,
        JpaRegistrationTokenPort::class,
        JpaRegistrationCompletionPort::class,
        RegistrationAutoApproval::class,
        JpaSessionPort::class,
        JpaAccessTokenAuthenticationAdapter::class,
        JpaAuthenticationDecisionAdapter::class,
        backend.yappplus.user.persistence.JdbcMemberApprovalAccessAdapter::class,
        OidcIdentityLock::class,
        backend.yappplus.user.persistence.JdbcUserWithdrawalAdapter::class,
        backend.yappplus.user.persistence.JdbcRetainedHistoryAdapter::class,
        backend.yappplus.attendance.persistence.PostgresTeamAttendancePhotoAdapter::class,
        backend.yappplus.attendance.persistence.PostgresAttendanceEventAdapter::class,
        backend.yappplus.post.persistence.UserPostPersistenceAdapter::class,
        JpaOidcStateStore::class,
        UserJpaEntity::class,
        RegistrationTokenJpaEntity::class,
        AuthSessionJpaEntity::class,
        OidcAuthorizationAttemptJpaEntity::class,
        OidcMobileHandoffJpaEntity::class,
        OidcCredentialConsumptionJpaEntity::class,
        MemberJpaEntity::class,
        MemberReviewHistoryJpaEntity::class,
    )
    class TestApplication {
        @Bean
        @ServiceConnection
        fun postgres(): PostgreSQLContainer = PostgreSQLContainer("postgres:17-alpine")
    }
}
