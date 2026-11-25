package backend.yappplus.notification

import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import backend.yappplus.notification.NotificationDraft
import backend.yappplus.notification.application.*
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.http.HttpHeaders
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.security.MessageDigest
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

@SpringBootTest(classes = [YappplusApplication::class], properties = [
    "yappplus.client.web-app-origin=https://web.example.test",
    "yappplus.client.cors-allowed-origins=https://web.example.test",
    "yappplus.client.android-auth-return-uri=yappplus://auth/callback",
])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class, NotificationDeviceFakePortConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class NotificationDeviceHttpContractTest @Autowired constructor(
    private val mvc: MockMvc,
    private val jdbc: JdbcTemplate,
    private val fake: NotificationDeviceFakePort,
) : BehaviorSpec({
    given("유효한 User access token과 설치 ID") {
        then("현재 세션 등록·충돌·삭제 HTTP 계약을 제공한다") {
            val user = jdbc.queryForObject("""INSERT INTO users(name,phone_number,oidc_provider,oidc_subject)
                VALUES ('알림기기계약','+821099998604','APPLE','notify-device-contract') RETURNING id""".trimIndent(), Long::class.java)!!
            jdbc.update("INSERT INTO members(user_id,review_status,review_source,role,reviewed_at) VALUES (?,'APPROVED','AUTOMATIC','PLAYER',CURRENT_TIMESTAMP)", user)
            val session = UUID.randomUUID()
            val token = "notify-device-contract-access"
            val now = Instant.now()
            val hash = MessageDigest.getInstance("SHA-256").digest(token.toByteArray()).joinToString("") { "%02x".format(it) }
            jdbc.update("""INSERT INTO auth_sessions(session_id,user_id,access_token_hash,refresh_token_hash,access_expires_at,refresh_expires_at)
                VALUES (?,?,?,?,?,?)""".trimIndent(), session, user, hash, "f".repeat(64),
                Timestamp.from(now.plusSeconds(3600)), Timestamp.from(now.plusSeconds(86400)))
            val path = "/api/users/me/notification-devices/fid_8604"
            try {
                mvc.perform(put(path).header(HttpHeaders.AUTHORIZATION, "Bearer $token").contentType("application/json")
                    .content("""{"platform":"ANDROID","registrationToken":"registered-token"}"""))
                    .andExpect(status().isNoContent)
                fake.registered?.userId shouldBe user
                fake.registered?.sessionId shouldBe session
                mvc.perform(put(path).header(HttpHeaders.AUTHORIZATION, "Bearer $token").contentType("application/json")
                    .content("""{"platform":"ANDROID","registrationToken":"conflict"}"""))
                    .andExpect(status().isConflict).andExpect(jsonPath("$.code").value("NOTIFICATION_DEVICE_CONFLICT"))
                mvc.perform(delete(path).header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                    .andExpect(status().isNoContent)
                fake.removedSession shouldBe session
                jdbc.update("UPDATE members SET review_status='PENDING',review_source=NULL,role=NULL,reviewed_at=NULL WHERE user_id=?", user)
                mvc.perform(put(path).header(HttpHeaders.AUTHORIZATION, "Bearer $token").contentType("application/json").content("""{"platform":"ANDROID","registrationToken":"pending-token"}"""))
                    .andExpect(status().isNoContent)
                mvc.perform(delete(path).header(HttpHeaders.AUTHORIZATION, "Bearer $token")).andExpect(status().isNoContent)
                mvc.perform(get("/api/users/me/notifications").header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                    .andExpect(status().isForbidden).andExpect(jsonPath("$.code").value("MEMBER_APPROVAL_REQUIRED"))
                jdbc.update("DELETE FROM members WHERE user_id=?", user)
                mvc.perform(put(path).header(HttpHeaders.AUTHORIZATION, "Bearer $token").contentType("application/json").content("""{"platform":"ANDROID","registrationToken":"pending-token"}"""))
                    .andExpect(status().isForbidden)
                jdbc.update("UPDATE auth_sessions SET revoked_at=now() WHERE session_id=?", session)
                mvc.perform(delete(path).header(HttpHeaders.AUTHORIZATION, "Bearer $token")).andExpect(status().isUnauthorized)

            } finally {
                fake.registered = null
                fake.removedSession = null
                jdbc.update("DELETE FROM auth_sessions WHERE user_id=?", user)
                jdbc.update("DELETE FROM members WHERE user_id=?", user)
                jdbc.update("DELETE FROM users WHERE id=?", user)
            }
        }
    }
})

internal class NotificationDeviceFakePort : NotificationPort {
    var registered: DeviceRegistrationCommand? = null
    var removedSession: UUID? = null
    override fun create(staffId: Long, idempotencyKey: String, draft: NotificationDraft) =
        CreatedNotification(1, draft.initialStatus, draft.scheduledAt)
    override fun cancel(id: Long, now: Instant) = CancelResult.NOT_FOUND
    override fun registerDevice(command: DeviceRegistrationCommand, now: Instant) {
        if (command.registrationToken == "conflict") throw NotificationDeviceConflictException()
        registered = command
    }
    override fun removeDevice(userId: Long, sessionId: UUID, installationId: String) { removedSession = sessionId }
    override fun dispatchDue(now: Instant, limit: Int, sender: PushSenderPort) = DispatchSummary(0, 0)
}

@TestConfiguration(proxyBeanMethods = false)
internal class NotificationDeviceFakePortConfiguration {
    @Bean @Primary fun notificationDeviceFakePort() = NotificationDeviceFakePort()
}
