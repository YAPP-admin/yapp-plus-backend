package backend.yappplus.session

import backend.yappplus.testing.STAFF_TEST_PASSWORD_HASH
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
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import java.util.UUID

@SpringBootTest(classes = [YappplusApplication::class], properties = [
    "yappplus.client.web-app-origin=https://web.example.test",
    "yappplus.client.cors-allowed-origins=https://web.example.test",
    "yappplus.client.android-auth-return-uri=yappplus://auth/callback",
    "yappplus.test.legacy-read-retirement=true",
])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class LegacyAttendanceReadRetirementAcceptanceTest @Autowired constructor(
    private val mvc: MockMvc, private val jdbc: JdbcTemplate, private val staffAuth: StaffAuthenticationService,
) : BehaviorSpec({
    given("구형 보고 구조를 읽지 않는 1차 호환 코드") {
        then("현행 보고만 있으면 삭제·시각·유형 변경은 409이며 이름 변경과 보존 이력은 유지된다") {
            val marker = UUID.randomUUID().toString()
            val login = "retire-http-$marker"
            val staff = jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES (?,'$STAFF_TEST_PASSWORD_HASH') RETURNING id", Long::class.java, login)!!
            val generation = jdbc.queryForObject("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (?,'참조 제거 검증','2650-01-01','2650-12-31') RETURNING id", Long::class.java, 191000 + staff)!!
            val user = jdbc.queryForObject("INSERT INTO users(name,phone_number,oidc_provider,oidc_subject) VALUES ('보고 회원',?,'GOOGLE',?) RETURNING id", Long::class.java, "+8210" + (10000000 + staff), marker)!!
            val member = jdbc.queryForObject("INSERT INTO memberships(user_id,generation_id,joined_as,status,joined_at,status_changed_at) VALUES (?,?,'PLAYER','PLAYER',now(),now()) RETURNING id", Long::class.java, user, generation)!!
            val session = jdbc.queryForObject("INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at,location_name) VALUES (?,'보고 보호','REGULAR','2650-01-05T05:00:00Z','2650-01-05T09:00:00Z','장소') RETURNING id", Long::class.java, generation)!!
            val legacy = listOf("attendance_report_history_items", "attendance_report_items", "attendance_report_histories", "attendance_reports")
            val renamed = mutableListOf<String>()
            try {
                val token = staffAuth.login(StaffLoginCommand(login, "test-password")).accessToken
                val path = "/api/admin/generations/$generation/sessions/$session"
                val retained = "/api/admin/users/$user/retained-history"
                jdbc.update("INSERT INTO attendance_report_submissions(generation_id,session_id,membership_id,report_type,reason) VALUES (?,?,?,'LATE','현행 보고 사유')", generation, session, member)
                jdbc.update("INSERT INTO membership_status_histories(membership_id,previous_status,changed_status,reason,changed_at) VALUES (?,'PLAYER','OB','보존 상태 사유',now()-INTERVAL '1 minute')", member)
                fun body(type: String = "REGULAR", end: String = "18:00", name: String = "보고 보호") =
                    if (type == "TEAM") """{"name":"$name","location":null,"date":"2650-01-05","startTime":"14:00","endTime":"$end","type":"TEAM"}"""
                    else """{"name":"$name","location":"장소","date":"2650-01-05","startTime":"14:00","endTime":"$end","type":"REGULAR","roadAddress":"테스트 도로","latitude":37.5,"longitude":127.0}"""
                // No schema is dropped: temporarily hide only the legacy names in this isolated Testcontainers DB.
                legacy.forEach { table -> jdbc.execute("ALTER TABLE $table RENAME TO retired_test_$table"); renamed += table }
                mvc.perform(delete(path).header("Authorization", "Bearer $token"))
                    .andExpect(status().isConflict).andExpect(jsonPath("$.code").value("SESSION_DELETE_CONFLICT"))
                mvc.perform(put(path).header("Authorization", "Bearer $token").contentType("application/json").content(body(end = "19:00")))
                    .andExpect(status().isConflict).andExpect(jsonPath("$.code").value("SESSION_UPDATE_CONFLICT"))
                mvc.perform(put(path).header("Authorization", "Bearer $token").contentType("application/json").content(body(type = "TEAM")))
                    .andExpect(status().isConflict)
                mvc.perform(put(path).header("Authorization", "Bearer $token").contentType("application/json").content(body(name = "이름 정정")))
                    .andExpect(status().isNoContent)
                mvc.perform(get(retained).header("Authorization", "Bearer $token"))
                    .andExpect(status().isOk).andExpect(jsonPath("$.items.length()").value(2))
                    .andExpect(jsonPath("$.items[0].sourceType").value("ATTENDANCE_SUBMISSION"))
                    .andExpect(jsonPath("$.items[0].reason").value("현행 보고 사유"))
                    .andExpect(jsonPath("$.items[1].sourceType").value("MEMBERSHIP_STATUS"))
                    .andExpect(jsonPath("$.items[1].reason").value("보존 상태 사유"))
                    .andExpect(jsonPath("$.nextCursor").value(null as Any?))
                mvc.perform(get(retained)).andExpect(status().isUnauthorized)
                jdbc.queryForObject("SELECT COUNT(*) FROM attendance_report_submissions WHERE session_id=?", Long::class.java, session) shouldBe 1L
                jdbc.queryForObject("SELECT COUNT(*) FROM attendance_records WHERE session_id=?", Long::class.java, session) shouldBe 0L
                jdbc.queryForObject("SELECT deleted_at FROM sessions WHERE id=?", java.sql.Timestamp::class.java, session) shouldBe null
                // With no current report, deletion still succeeds without any legacy relation name available.
                jdbc.update("DELETE FROM attendance_report_submissions WHERE session_id=?", session)
                mvc.perform(delete(path).header("Authorization", "Bearer $token")).andExpect(status().isNoContent)
                mvc.perform(get(retained).header("Authorization", "Bearer $token"))
                    .andExpect(status().isOk).andExpect(jsonPath("$.items.length()").value(1))
            } finally {
                renamed.asReversed().forEach { table -> jdbc.execute("ALTER TABLE retired_test_$table RENAME TO $table") }
                jdbc.update("DELETE FROM attendance_report_submissions WHERE session_id=?", session)
                jdbc.update("DELETE FROM membership_status_histories WHERE membership_id=?", member)
                jdbc.update("DELETE FROM sessions WHERE id=?", session)
                jdbc.update("DELETE FROM memberships WHERE id=?", member)
                jdbc.update("DELETE FROM users WHERE id=?", user)
                jdbc.update("DELETE FROM generations WHERE id=?", generation)
                jdbc.update("DELETE FROM staff_sessions WHERE staff_id=?", staff)
                jdbc.update("DELETE FROM staff WHERE id=?", staff)
            }
        }
    }
})
