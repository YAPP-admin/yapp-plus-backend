package backend.yappplus.notification

import backend.yappplus.testing.STAFF_TEST_SECRET_HASH
import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import backend.yappplus.staff.application.StaffAuthenticationService
import backend.yappplus.staff.application.StaffLoginCommand
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.security.MessageDigest
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

@SpringBootTest(classes = [YappplusApplication::class], properties = [
    "yappplus.notification.send-enabled=true",
    "yappplus.client.web-app-origin=https://web.example.test",
    "yappplus.client.cors-allowed-origins=https://web.example.test",
    "yappplus.client.android-auth-return-uri=yappplus://auth/callback",
])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class NotificationAcceptanceTest @Autowired constructor(
    private val mvc: MockMvc,
    private val jdbc: JdbcTemplate,
    private val staffAuth: StaffAuthenticationService,
    private val mapper: tools.jackson.databind.ObjectMapper,
) : BehaviorSpec({
    given("Staff 인증과 미래 예약 요청이 있으면") {
        then("HTTP에서 예약 생성·멱등 재시도·취소를 제공한다") {
            val staff = jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES ('notify-http','$STAFF_TEST_SECRET_HASH') RETURNING id", Long::class.java)!!
            try {
                val token = staffAuth.login(StaffLoginCommand("notify-http", "secret")).accessToken
                val body = """{"content":"테스트 알림","targetRole":"ALL_USERS","position":"ALL","scheduledAt":"2040-01-01T10:00:00+09:00"}"""
                mvc.perform(post("/api/admin/notifications").contentType("application/json").header("Idempotency-Key", "http-key").content(body))
                    .andExpect(status().isUnauthorized)
                val first = mvc.perform(post("/api/admin/notifications").contentType("application/json")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer $token").header("Idempotency-Key", "http-key").content(body))
                    .andExpect(status().isAccepted).andExpect(jsonPath("$.status").value("SCHEDULED"))
                    .andReturn()
                val id = mapper.readTree(first.response.contentAsString).get("id").asLong()
                mvc.perform(post("/api/admin/notifications").contentType("application/json")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer $token").header("Idempotency-Key", "http-key").content(body))
                    .andExpect(status().isAccepted).andExpect(jsonPath("$.id").value(id))
                mvc.perform(post("/api/admin/notifications/$id/cancel").header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                    .andExpect(status().isNoContent)
                jdbc.queryForObject("SELECT status FROM notification_jobs WHERE id=?", String::class.java, id) shouldBe "CANCELED"
            } finally {
                jdbc.update("DELETE FROM notification_status_history WHERE job_id IN (SELECT id FROM notification_jobs WHERE staff_id=?)", staff)
                jdbc.update("DELETE FROM notification_jobs WHERE staff_id=?", staff)
                jdbc.update("DELETE FROM staff_sessions WHERE staff_id=?", staff)
                jdbc.update("DELETE FROM staff WHERE id=?", staff)
            }
        }
    }

    given("전체와 개별 직군을 선택하는 운영진 알림") {
        then("모든 역할과 9개 직군의 조합을 저장하고 전체 직군은 내부 NULL로 보존한다") {
            val login="notify-position-${UUID.randomUUID()}"
            val staff=jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES (?,'$STAFF_TEST_SECRET_HASH') RETURNING id",Long::class.java,login)!!
            try {
                val token=staffAuth.login(StaffLoginCommand(login,"secret")).accessToken
                val roles=listOf("ALL_USERS","PLAYER","OB_AND_PLAYER","COMPLETED_MEMBER")
                val positions=listOf("ALL","PM","DESIGN","ANDROID","IOS","MOBILE","WEB","SERVER","AI_NATIVE")
                roles.forEach { role -> positions.forEach { position ->
                    val key="$role-$position"
                    val scheduled=if(position=="ALL") "\"2040-01-01T10:00:00+09:00\"" else "null"
                    val body="""{"content":"직군 계약 검증","targetRole":"$role","position":"$position","scheduledAt":$scheduled}"""
                    fun submit(content:String=body)=mvc.perform(post("/api/admin/notifications").contentType("application/json")
                        .header(HttpHeaders.AUTHORIZATION,"Bearer $token").header("Idempotency-Key",key).content(content))
                    val first=submit().andExpect(status().isAccepted).andExpect(jsonPath("$.status").value(if(position=="ALL")"SCHEDULED"else"QUEUED")).andReturn()
                    val id=mapper.readTree(first.response.contentAsString)["id"].asLong()
                    submit().andExpect(status().isAccepted).andExpect(jsonPath("$.id").value(id))
                    submit(body.replace("직군 계약 검증","변경한 내용")).andExpect(status().isConflict).andExpect(jsonPath("$.code").value("NOTIFICATION_CONFLICT"))
                    jdbc.queryForObject("SELECT target_position FROM notification_jobs WHERE id=?",String::class.java,id) shouldBe position.takeUnless{it=="ALL"}
                    jdbc.queryForObject("SELECT target_role FROM notification_jobs WHERE id=?",String::class.java,id) shouldBe role
                    jdbc.queryForObject("SELECT count(*) FROM notification_jobs WHERE staff_id=? AND idempotency_key=?",Int::class.java,staff,key) shouldBe 1
                } }
                val immediate="""{"content":"전체 직군 즉시","targetRole":"ALL_USERS","position":"ALL"}"""
                mvc.perform(post("/api/admin/notifications").contentType("application/json").header(HttpHeaders.AUTHORIZATION,"Bearer $token")
                    .header("Idempotency-Key","all-immediate").content(immediate)).andExpect(status().isAccepted).andExpect(jsonPath("$.status").value("QUEUED"))
                mvc.perform(post("/api/admin/notifications").contentType("application/json").header(HttpHeaders.AUTHORIZATION,"Bearer $token").content(immediate))
                    .andExpect(status().isBadRequest)
            } finally {
                jdbc.update("DELETE FROM notification_status_history WHERE job_id IN (SELECT id FROM notification_jobs WHERE staff_id=?)",staff)
                jdbc.update("DELETE FROM notification_jobs WHERE staff_id=?",staff)
                jdbc.update("DELETE FROM staff_sessions WHERE staff_id=?",staff)
                jdbc.update("DELETE FROM staff WHERE id=?",staff)
            }
        }
        then("누락·NULL·잘못된 문자열과 모든 비문자열은 400이며 작업을 생성하지 않는다") {
            val login="notify-invalid-position-${UUID.randomUUID()}"
            val staff=jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES (?,'$STAFF_TEST_SECRET_HASH') RETURNING id",Long::class.java,login)!!
            try {
                val token=staffAuth.login(StaffLoginCommand(login,"secret")).accessToken
                val values=listOf<String?>(null,"null","\"UNKNOWN\"","\"all\"","\" ALL \"","\"\"","0","1","0.0","true","{}","[]","[\"ALL\"]")
                values.forEachIndexed{index,value->
                    val field=if(value==null)""else",\"position\":$value"
                    mvc.perform(post("/api/admin/notifications").contentType("application/json").header(HttpHeaders.AUTHORIZATION,"Bearer $token")
                        .header("Idempotency-Key","invalid-$index").content("""{"content":"잘못된직군","targetRole":"ALL_USERS"$field}"""))
                        .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("INVALID_NOTIFICATION_REQUEST"))
                    jdbc.queryForObject("SELECT count(*) FROM notification_jobs WHERE staff_id=?",Int::class.java,staff) shouldBe 0
                }
            } finally {
                jdbc.update("DELETE FROM notification_jobs WHERE staff_id=?",staff)
                jdbc.update("DELETE FROM staff_sessions WHERE staff_id=?",staff)
                jdbc.update("DELETE FROM staff WHERE id=?",staff)
            }
        }
    }

    given("로그인 세션의 기기 등록 요청이 있으면") {
        then("인증·형식 오류와 암호화 설정 부재를 HTTP 계약으로 반환한다") {
            val user = jdbc.queryForObject("""INSERT INTO users(name,phone_number,oidc_provider,oidc_subject)
                VALUES ('알림기기회원','+821099998603','APPLE','notify-device-http') RETURNING id""".trimIndent(), Long::class.java)!!
            val session = UUID.randomUUID()
            jdbc.update("INSERT INTO members(user_id,review_status,review_source,role,reviewed_at) VALUES (?,'APPROVED','AUTOMATIC','PLAYER',CURRENT_TIMESTAMP)", user)
            val accessToken = "notify-device-access"
            val now = Instant.now()
            jdbc.update("""INSERT INTO auth_sessions(session_id,user_id,access_token_hash,refresh_token_hash,access_expires_at,refresh_expires_at)
                VALUES (?,?,?,?,?,?)""".trimIndent(), session, user, sha256ForNotificationTest(accessToken),
                "e".repeat(64), Timestamp.from(now.plusSeconds(3600)), Timestamp.from(now.plusSeconds(86400)))
            val path = "/api/users/me/notification-devices/fid_8603"
            try {
                mvc.perform(put(path).contentType("application/json")
                    .content("""{"platform":"ANDROID","registrationToken":"token-1"}"""))
                    .andExpect(status().isUnauthorized)
                mvc.perform(put(path).header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken").contentType("application/json")
                    .content("""{"platform":"ANDROID","registrationToken":"token\u0000bad"}"""))
                    .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("INVALID_NOTIFICATION_DEVICE_REQUEST"))
                mvc.perform(put(path).header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken").contentType("application/json")
                    .content("""{"platform":"UNKNOWN","registrationToken":"token-1"}"""))
                    .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("INVALID_NOTIFICATION_DEVICE_REQUEST"))
                mvc.perform(put(path).header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken").contentType("application/json")
                    .content("""{"platform":"ANDROID","registrationToken":"token-1"}"""))
                    .andExpect(status().isServiceUnavailable).andExpect(jsonPath("$.code").value("NOTIFICATION_UNAVAILABLE"))
            } finally {
                jdbc.update("DELETE FROM notification_device_registrations WHERE user_id=?", user)
                jdbc.update("DELETE FROM auth_sessions WHERE user_id=?", user)
                jdbc.update("DELETE FROM members WHERE user_id=?", user)
                jdbc.update("DELETE FROM users WHERE id=?", user)
            }
        }
    }
})

private fun sha256ForNotificationTest(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
