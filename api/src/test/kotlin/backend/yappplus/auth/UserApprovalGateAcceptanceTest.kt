package backend.yappplus.auth

import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.http.HttpMethod
import java.security.MessageDigest
import java.time.Instant
import java.sql.Timestamp
import java.util.UUID

@SpringBootTest(classes = [YappplusApplication::class], properties = [
    "yappplus.client.web-app-origin=https://web.example.test",
    "yappplus.client.cors-allowed-origins=https://web.example.test",
    "yappplus.client.android-auth-return-uri=yappplus://auth/callback",
])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class UserApprovalGateAcceptanceTest @Autowired constructor(
    private val mvc: MockMvc,
    private val jdbc: JdbcTemplate,
    private val requestMappingHandlerMapping: RequestMappingHandlerMapping,
    private val transactionManager: PlatformTransactionManager,
) : BehaviorSpec({
    fun isolated(test: (Long, String, Long) -> Unit) = TransactionTemplate(transactionManager).executeWithoutResult { tx ->
        try {
            val unique = UUID.randomUUID().toString()
            val user = jdbc.queryForObject("INSERT INTO users(name,phone_number,oidc_provider,oidc_subject) VALUES ('승인 경계',?,'GOOGLE',?) RETURNING id", Long::class.java,
                "+82" + unique.filter(Char::isDigit).take(10).padEnd(10, '1'), "approval-gate-$unique")!!
            val staff = jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES (?,crypt('test-password',gen_salt('bf',12))) RETURNING id", Long::class.java, "gate-$unique")!!
            val token = "gate-$unique"
            fun hash(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
            jdbc.update("INSERT INTO auth_sessions(session_id,user_id,access_token_hash,refresh_token_hash,access_expires_at,refresh_expires_at) VALUES (?,?,?,?,?,?)",
                UUID.randomUUID(), user, hash(token), hash("refresh-$unique"), Timestamp.from(Instant.now().plusSeconds(3600)), Timestamp.from(Instant.now().plusSeconds(7200)))
            test(user, token, staff)
        } finally { tx.setRollbackOnly() }
    }
    fun reject(user: Long, staff: Long) { jdbc.update("UPDATE members SET review_status='REJECTED',review_source='STAFF',reviewed_by_staff_id=?,reviewed_at=now(),rejection_reason='심사 반려' WHERE user_id=?", staff, user) }
    given("실제 Controller의 모든 앱 업무 endpoint") {
        then("PENDING·REJECTED와 Member 누락을 공통 403으로 막고 미인증은 401이다") {
            val endpoints = requestMappingHandlerMapping.handlerMethods.keys.flatMap { mapping ->
                mapping.patternValues.flatMap { path -> mapping.methodsCondition.methods.map { it.name to path } }
            }.filter { (method, path) -> UserApiAccessPolicy.requiresApproval(method, path) }.distinct()
            check(endpoints.size >= 20) { "앱 업무 매핑 누락: $endpoints" }
            isolated { user, token, staff ->
                listOf<String?>(null, "PENDING", "REJECTED").forEach { state ->
                    if (state == "PENDING") jdbc.update("INSERT INTO members(user_id,review_status) VALUES (?,'PENDING')", user)
                    if (state == "REJECTED") reject(user, staff)
                    endpoints.filterNot { (method, template) -> state == "PENDING" && UserApiAccessPolicy.permitsPendingDevice(method, template) }.forEach { (method, template) ->
                        val path = template.replace(Regex("\\{[^}]+}"), "1")
                        mvc.perform(request(HttpMethod.valueOf(method), path).header("Authorization", "Bearer $token").contentType("application/json").content("{}"))
                            .andExpect(status().isForbidden).andExpect(jsonPath("$.code").value("MEMBER_APPROVAL_REQUIRED"))
                        mvc.perform(request(HttpMethod.valueOf(method), path).contentType("application/json").content("{}"))
                            .andExpect(status().isUnauthorized).andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"))
                    }
                }
                jdbc.queryForObject("SELECT count(*) FROM notification_device_registrations WHERE user_id=?", Int::class.java, user) shouldBe 0
                jdbc.queryForObject("SELECT count(*) FROM afterparty_recipients WHERE user_id=?", Int::class.java, user) shouldBe 0
            }
        }
        then("같은 세션의 승인 상태 변경이 알림 조회에 즉시 반영된다") {
            isolated { user, token, staff ->
                jdbc.update("INSERT INTO members(user_id,review_status) VALUES (?,'PENDING')", user)
                val path = "/api/users/me/notifications"
                mvc.perform(get(path).header("Authorization", "Bearer $token")).andExpect(status().isForbidden)
                jdbc.update("UPDATE members SET review_status='APPROVED',review_source='AUTOMATIC',role='PLAYER',reviewed_at=now() WHERE user_id=?", user)
                mvc.perform(get(path).header("Authorization", "Bearer $token")).andExpect(status().isOk)
                reject(user, staff)
                mvc.perform(get(path).header("Authorization", "Bearer $token")).andExpect(status().isForbidden)
            }
        }
        then("대기 사용자는 프로필 조회·탈퇴를 허용받으며 공지 ACL을 우회하지 못한다") {
            isolated { user, token, _ ->
                jdbc.update("INSERT INTO members(user_id,review_status) VALUES (?,'PENDING')", user)
                mvc.perform(get("/api/users/me").header("Authorization", "Bearer $token"))
                    .andExpect(status().isOk).andExpect(jsonPath("$.reviewStatus").doesNotExist())
                mvc.perform(get("/api/posts/9223372036854775807").header("Authorization", "Bearer $token"))
                    .andExpect(status().isNotFound).andExpect(jsonPath("$.code").value("POST_NOT_FOUND"))
                mvc.perform(delete("/api/users/me").header("Authorization", "Bearer $token")).andExpect(status().isNoContent)
            }
        }
    }
})
