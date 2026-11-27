package backend.yappplus.auth.apple

import backend.yappplus.auth.config.OidcProperties
import backend.yappplus.auth.application.AppleNotificationPort
import backend.yappplus.auth.application.AppleRevokeJobPort
import backend.yappplus.auth.persistence.OidcIdentityLock
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

@Configuration(proxyBeanMethods = false)
internal class AppleInfrastructureConfiguration(properties: OidcProperties) {
    init {
        check(!(properties.apple.enabled || properties.apple.notificationEnabled) || properties.apple.revokeSchedulingConfigured) {
            "Apple login and notifications require the scheduled revoke and privacy cleanup worker."
        }
    }

    @Bean
    fun appleSigningKey(properties: OidcProperties): ApplePrivateKeyProvider =
        ApplePrivateKeyProvider(properties.apple.privateKeySecretArn, SecretsManagerApplePemSource())

    @Bean
    fun appleClientSecretSigner(properties: OidcProperties, key: ApplePrivateKeyProvider): AppleClientSecretSigner =
        AppleClientSecretSigner(properties.apple.teamId, properties.apple.keyId, key)

    @Bean
    fun appleCredentialCipher(properties: OidcProperties): AppleCredentialCipher =
        AppleCredentialCipher(properties.apple.credentialKmsKeyArn, KmsAppleDataKeySource())

    @Bean
    fun appleCredentials(jdbc: JdbcTemplate, cipher: AppleCredentialCipher, lock: OidcIdentityLock, manager: PlatformTransactionManager): AppleCredentialPersistence =
        AppleCredentialPersistence(jdbc, cipher, lock, manager)

    @Bean
    fun appleAccountEvents(jdbc: JdbcTemplate, lock: OidcIdentityLock, manager: PlatformTransactionManager): AppleAccountEventPersistence =
        AppleAccountEventPersistence(jdbc, lock, manager)

    @Bean
    fun appleNotificationPort(properties: OidcProperties, events: AppleAccountEventPersistence): AppleNotificationPort =
        AppleNotificationAdapter(
            AppleNotificationVerifier(properties.apple.iosClientId, AppleJwksHttpSource()), events,
        )

    @Bean
    fun appleRevokeOutbox(jdbc: JdbcTemplate, lock: OidcIdentityLock, manager: PlatformTransactionManager): AppleRevokeOutboxPersistence =
        AppleRevokeOutboxPersistence(jdbc, lock, manager)

    @Bean
    fun applePrivacyCleanup(jdbc: JdbcTemplate, lock: OidcIdentityLock, manager: PlatformTransactionManager): ApplePrivacyCleanup =
        ApplePrivacyCleanup(jdbc, lock, manager)

    @Bean
    fun appleRevokeWorker(
        outbox: AppleRevokeOutboxPersistence,
        cipher: AppleCredentialCipher,
        signer: AppleClientSecretSigner,
        properties: OidcProperties,
    ): AppleRevokeWorker = AppleRevokeWorker(
        outbox, cipher, HttpAppleTokenRevoker(signer), enabled = properties.apple.revokeWorkerEnabled,
    )

    @Bean
    fun appleRevokeJob(
        credentials: AppleCredentialPersistence,
        outbox: AppleRevokeOutboxPersistence,
        worker: AppleRevokeWorker,
        privacy: ApplePrivacyCleanup,
        properties: OidcProperties,
        manager: PlatformTransactionManager,
    ): AppleRevokeJobPort {
        val transactions = TransactionTemplate(manager)
        return AppleRevokeJobAdapter(
            enqueueExpired = { now -> requireNotNull(transactions.execute { credentials.purgeExpiredPending(now, 25) }) },
            dispatch = { worker.runOnce(3) },
            cleanup = { now -> privacy.runOnce(now) },
            unresolved = { outbox.unresolvedCount() },
            enabled = properties.apple.revokeWorkerEnabled,
        )
    }
}
