package backend.yappplus.auth.persistence

import backend.yappplus.auth.application.OidcIdentity
import backend.yappplus.auth.application.AccessTokenAuthenticationPort
import backend.yappplus.auth.application.RandomTokenGenerator
import backend.yappplus.auth.application.RegistrationGrant
import backend.yappplus.auth.application.RegistrationTokenInvalidException
import backend.yappplus.auth.application.RegistrationTokenPort
import backend.yappplus.auth.application.RegistrationCompletionPort
import backend.yappplus.auth.application.RegistrationCompletion
import backend.yappplus.auth.application.SessionInvalidException
import backend.yappplus.auth.application.SessionPort
import backend.yappplus.auth.application.SessionTokens
import backend.yappplus.auth.application.PhoneNumberAlreadyExistsException
import backend.yappplus.auth.application.OidcIdentityAlreadyExistsException
import backend.yappplus.auth.application.UserRegistrationPersistenceException
import backend.yappplus.auth.application.UserPort
import backend.yappplus.auth.application.UserRecord
import backend.yappplus.auth.application.OidcAuthenticationException
import backend.yappplus.auth.application.AppleRevokePendingException
import backend.yappplus.auth.application.AppleLifecycleUnavailableException
import backend.yappplus.auth.apple.AppleAccountEventPersistence
import backend.yappplus.auth.apple.AppleCredentialPersistence
import backend.yappplus.auth.apple.AppleIdentityBlockedException
import backend.yappplus.auth.config.OidcProperties
import backend.yappplus.auth.config.AuthTokenProperties
import backend.yappplus.user.OidcProvider
import backend.yappplus.user.UserId
import backend.yappplus.user.persistence.UserJpaEntity
import backend.yappplus.user.persistence.MemberJpaEntity
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.dao.DataAccessException
import org.hibernate.exception.ConstraintViolationException
import org.springframework.stereotype.Component
import org.springframework.beans.factory.ObjectProvider
import org.springframework.stereotype.Repository
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.transaction.support.TransactionTemplate
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64
import java.util.UUID

@Component
internal class SecureRandomTokenGenerator : RandomTokenGenerator {
    private val random = SecureRandom()

    override fun generate(): String {
        val bytes = ByteArray(32)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }
}

@Repository
internal class JpaUserPort(
    private val repository: AuthUserJpaRepository,
    private val memberRepository: AuthMemberJpaRepository,
) : UserPort {
    @Transactional(readOnly = true)
    override fun find(provider: OidcProvider, subject: String): UserRecord? =
        repository.findByOidcProviderAndOidcSubject(provider, subject)
            ?.takeIf { it.deletedAt == null }?.toRecord()

    @Transactional
    override fun create(name: String, phoneNumber: String, identity: OidcIdentity): UserRecord = try {
        repository.saveAndFlush(
            UserJpaEntity(
                name = name,
                phoneNumber = phoneNumber,
                oidcProvider = identity.provider,
                oidcSubject = identity.subject,
                oidcEmail = identity.email,
            ),
        ).also { userEntity -> memberRepository.saveAndFlush(MemberJpaEntity(user = userEntity)) }.toRecord()
    } catch (exception: DataIntegrityViolationException) {
        when (exception.constraintName()) {
            "uk_users_phone_number", "uk_users_active_phone_number" -> throw PhoneNumberAlreadyExistsException()
            "uk_users_oidc_provider_subject", "uk_users_active_oidc_provider_subject" -> throw OidcIdentityAlreadyExistsException()
            else -> throw UserRegistrationPersistenceException()
        }
    } catch (_: DataAccessException) {
        throw UserRegistrationPersistenceException()
    }
}

@Repository
internal class JpaRegistrationCompletionPort(
    private val jdbc: JdbcTemplate,
    private val registrationTokenPort: RegistrationTokenPort,
    private val userPort: UserPort,
    private val sessionPort: SessionPort,
    private val tokenRepository: RegistrationTokenJpaRepository,
    private val identityLock: OidcIdentityLock,
    transactionManager: PlatformTransactionManager,
    private val autoApproval: RegistrationAutoApproval,
    private val appleEvents: AppleAccountEventPersistence? = null,
    private val appleCredentials: AppleCredentialPersistence? = null,
    private val oidcProperties: OidcProperties? = null,
) : RegistrationCompletionPort {
    private val transactionTemplate = TransactionTemplate(transactionManager)

    override fun complete(token: String, name: String, phoneNumber: String, now: Instant): RegistrationCompletion {
        // The port returns only after commit, so a caller-owned transaction is not supported.
        if (TransactionSynchronizationManager.isActualTransactionActive()) throw UserRegistrationPersistenceException()
        return try {
            requireNotNull(transactionTemplate.execute {
                backend.yappplus.notification.persistence.NotificationMutationGate.actor(jdbc)
                val candidate = tokenRepository.findIdentity(sha256(token))
                    ?: throw RegistrationTokenInvalidException()
                identityLock.acquire(candidate.provider, candidate.subject)
                val identity = registrationTokenPort.consume(token, now)
                if (identity.provider == OidcProvider.APPLE && identity.verifiedTokenIssuedAt == null) {
                    throw RegistrationTokenInvalidException()
                }
                identity.verifiedTokenIssuedAt?.takeIf { identity.provider == OidcProvider.APPLE }?.let { issuedAt ->
                    (appleEvents ?: throw OidcAuthenticationException("Apple identity checks are unavailable."))
                        .assertRevokeClear(oidcProperties?.apple?.iosClientId.orEmpty(), identity.subject, issuedAt, now)
                }
                val user = userPort.create(name, phoneNumber, identity)
                identity.verifiedTokenIssuedAt?.takeIf { identity.provider == OidcProvider.APPLE }?.let { issuedAt ->
                    try {
                        (appleEvents ?: throw OidcAuthenticationException("Apple identity checks are unavailable."))
                            .recordAuthentication(oidcProperties?.apple?.iosClientId.orEmpty(), identity.subject, user.id, issuedAt)
                    } catch (_: AppleIdentityBlockedException) {
                        throw OidcAuthenticationException("Apple identity is unavailable.")
                    } catch (exception: AppleRevokePendingException) {
                        throw exception
                    } catch (_: Exception) {
                        throw AppleLifecycleUnavailableException()
                    }
                    identity.appleAttemptId?.let { attempt ->
                        (appleCredentials ?: throw OidcAuthenticationException("Apple credential storage is unavailable."))
                            .attach(attempt, identity.subject, user.id, now)
                    }
                }
                val approved = autoApproval.approveIfMatched(user.id, name, phoneNumber, now)
                if (!approved) {
                    autoApproval.recordPending(user.id, now)
                }
                RegistrationCompletion(user, sessionPort.issue(user.id, now),
                    if (approved) backend.yappplus.user.MemberReviewStatus.APPROVED else backend.yappplus.user.MemberReviewStatus.PENDING)
            })
        } catch (exception: RegistrationTokenInvalidException) {
            throw exception
        } catch (exception: PhoneNumberAlreadyExistsException) {
            throw exception
        } catch (exception: OidcIdentityAlreadyExistsException) {
            throw exception
        } catch (exception: UserRegistrationPersistenceException) {
            throw exception
        } catch (exception: AppleRevokePendingException) {
            throw exception
        } catch (exception: AppleLifecycleUnavailableException) {
            throw exception
        } catch (exception: OidcAuthenticationException) {
            throw exception
        } catch (_: RuntimeException) {
            // Includes failures raised while TransactionTemplate commits or rolls back.
            throw UserRegistrationPersistenceException()
        }
    }
}

@Repository
internal class JpaRegistrationTokenPort(
    private val repository: RegistrationTokenJpaRepository,
    private val tokenGenerator: RandomTokenGenerator,
    private val identityLock: OidcIdentityLock,
) : RegistrationTokenPort {
    @Transactional
    override fun issue(identity: OidcIdentity, expiresAt: Instant): RegistrationGrant {
        identityLock.acquire(identity.provider, identity.subject)
        val token = tokenGenerator.generate()
        repository.save(
            RegistrationTokenJpaEntity(
                tokenHash = sha256(token),
                oidcProvider = identity.provider,
                oidcSubject = identity.subject,
                oidcEmail = identity.email,
                appleAttemptId = identity.appleAttemptId,
                verifiedTokenIssuedAt = identity.verifiedTokenIssuedAt,
                expiresAt = expiresAt,
            ),
        )
        return RegistrationGrant(token, identity, expiresAt)
    }

    @Transactional
    override fun consume(token: String, now: Instant): OidcIdentity {
        val candidate = repository.findIdentity(sha256(token)) ?: throw RegistrationTokenInvalidException()
        identityLock.acquire(candidate.provider, candidate.subject)
        val entity = repository.findForUpdate(sha256(token)) ?: throw RegistrationTokenInvalidException()
        if (entity.consumedAt != null || !entity.expiresAt.isAfter(now)) throw RegistrationTokenInvalidException()
        entity.consumedAt = now
        return OidcIdentity(entity.oidcProvider, entity.oidcSubject, entity.oidcEmail, entity.appleAttemptId, entity.verifiedTokenIssuedAt)
    }
}

@Repository
internal class JpaSessionPort(
    private val repository: AuthSessionJpaRepository,
    private val users: AuthUserJpaRepository,
    private val tokenGenerator: RandomTokenGenerator,
    private val tokenProperties: AuthTokenProperties,
    private val jdbc: JdbcTemplate,
    private val identityLock: OidcIdentityLock,
    private val appleEvents: ObjectProvider<AppleAccountEventPersistence>,
    private val oidcConfiguration: ObjectProvider<OidcProperties>,
) : SessionPort {
    @Transactional
    override fun issue(userId: Long, now: Instant): SessionTokens {
        backend.yappplus.notification.persistence.NotificationMutationGate.actor(jdbc)
        requireActiveUser(userId)
        return issueNew(userId, now).first
    }

    @Transactional
    override fun renew(refreshToken: String, now: Instant): SessionTokens {
        backend.yappplus.notification.persistence.NotificationMutationGate.actor(jdbc)
        val userId = repository.findUserIdByRefreshTokenHash(sha256(refreshToken)) ?: throw SessionInvalidException()
        requireActiveUser(userId)
        val entity = repository.findByRefreshTokenHashForUpdate(sha256(refreshToken)) ?: throw SessionInvalidException()
        if (entity.revokedAt != null || !entity.refreshExpiresAt.isAfter(now)) throw SessionInvalidException()
        entity.revokedAt = now
        val (tokens, newSessionId) = issueNew(entity.userId, now)
        jdbc.update("UPDATE notification_device_registrations SET session_id = ? WHERE session_id = ?", newSessionId, entity.sessionId)
        return tokens
    }

    @Transactional
    override fun revoke(refreshToken: String, now: Instant) {
        backend.yappplus.notification.persistence.NotificationMutationGate.actor(jdbc)
        val userId = repository.findUserIdByRefreshTokenHash(sha256(refreshToken)) ?: return
        acquireIdentityLock(userId)
        users.findForUpdate(userId) ?: return
        repository.findByRefreshTokenHashForUpdate(sha256(refreshToken))
            ?.takeIf { it.revokedAt == null }
            ?.let {
                it.revokedAt = now
                jdbc.update("DELETE FROM notification_device_registrations WHERE session_id = ?", it.sessionId)
            }
    }

    private fun requireActiveUser(userId: Long) {
        acquireIdentityLock(userId)
        val user = users.findForUpdate(userId)?.takeIf { it.deletedAt == null } ?: throw SessionInvalidException()
        // The pre-lock identity lookup can place an old User entity in the persistence context.
        // Read committed state after the lock before issuing a session.
        val active = jdbc.queryForObject(
            "SELECT COUNT(*) FROM users WHERE id = ? AND deleted_at IS NULL",
            Long::class.java,
            userId,
        ) ?: 0L
        if (active == 0L) throw SessionInvalidException()
        if (user.oidcProvider == OidcProvider.APPLE) appleSessionState()?.assertUserSessionActive(userId)
    }

    private fun acquireIdentityLock(userId: Long) {
        val user = users.findById(userId).orElse(null) ?: return
        val subject = user.oidcSubject ?: return
        identityLock.acquire(user.oidcProvider, subject)
    }

    private fun appleSessionState(): AppleAccountEventPersistence? =
        appleEvents.getIfAvailable() ?: run {
            if (oidcConfiguration.getIfAvailable()?.apple?.enabled == true) throw SessionInvalidException()
            null
        }

    private fun issueNew(userId: Long, now: Instant): Pair<SessionTokens, UUID> {
        val tokens = SessionTokens(
            accessToken = tokenGenerator.generate(),
            refreshToken = tokenGenerator.generate(),
            accessExpiresAt = now.plusSeconds(tokenProperties.accessTtlSeconds),
            refreshExpiresAt = now.plusSeconds(tokenProperties.refreshTtlSeconds),
        )
        val sessionId = UUID.randomUUID()
        repository.saveAndFlush(
            AuthSessionJpaEntity(
                sessionId = sessionId,
                userId = userId,
                accessTokenHash = sha256(tokens.accessToken),
                refreshTokenHash = sha256(tokens.refreshToken),
                accessExpiresAt = tokens.accessExpiresAt,
                refreshExpiresAt = tokens.refreshExpiresAt,
            ),
        )
        return tokens to sessionId
    }
}

@Repository
internal class JpaAccessTokenAuthenticationAdapter(
    private val repository: AuthSessionJpaRepository,
    private val users: AuthUserJpaRepository,
    private val appleEvents: ObjectProvider<AppleAccountEventPersistence>,
    private val oidcConfiguration: ObjectProvider<OidcProperties>,
) : AccessTokenAuthenticationPort {
    @Transactional(readOnly = true)
    override fun authenticate(accessToken: String, now: Instant): UserId? =
        repository.findByAccessTokenHash(sha256(accessToken))
            ?.takeIf { it.revokedAt == null && it.accessExpiresAt.isAfter(now) }
            ?.takeIf { session -> users.findById(session.userId).orElse(null)?.let { it.deletedAt == null && activeAppleSession(it) } == true }
            ?.let { UserId(it.userId) }

    @Transactional(readOnly = true)
    override fun authenticateSession(accessToken: String, now: Instant): backend.yappplus.auth.application.AuthenticatedUserSession? =
        repository.findByAccessTokenHash(sha256(accessToken))
            ?.takeIf { it.revokedAt == null && it.accessExpiresAt.isAfter(now) }
            ?.takeIf { session -> users.findById(session.userId).orElse(null)?.let { it.deletedAt == null && activeAppleSession(it) } == true }
            ?.let { backend.yappplus.auth.application.AuthenticatedUserSession(UserId(it.userId), it.sessionId) }

    private fun activeAppleSession(user: UserJpaEntity): Boolean = try {
        if (user.oidcProvider == OidcProvider.APPLE) {
            val state = appleEvents.getIfAvailable()
            if (state == null && oidcConfiguration.getIfAvailable()?.apple?.enabled == true) throw SessionInvalidException()
            state?.assertUserSessionActive(requireNotNull(user.id))
        }
        true
    } catch (_: SessionInvalidException) { false }
}

internal fun UserJpaEntity.toRecord(): UserRecord = UserRecord(
    id = requireNotNull(id),
    name = requireNotNull(name),
    phoneNumber = requireNotNull(phoneNumber),
    provider = oidcProvider,
    subject = requireNotNull(oidcSubject),
    email = oidcEmail,
)

internal fun sha256(value: String): String =
    MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(StandardCharsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

private fun DataIntegrityViolationException.constraintName(): String? =
    generateSequence<Throwable>(this) { it.cause }
        .filterIsInstance<ConstraintViolationException>()
        .firstOrNull()
        ?.constraintName
