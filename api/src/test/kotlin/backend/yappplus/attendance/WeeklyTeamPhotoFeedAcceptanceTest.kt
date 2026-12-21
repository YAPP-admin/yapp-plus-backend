package backend.yappplus.attendance

import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import backend.yappplus.testing.STAFF_TEST_PASSWORD_HASH
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.sql.Timestamp
import java.time.Instant

@SpringBootTest(classes = [YappplusApplication::class])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class, UserTeamQueryTestConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class WeeklyTeamPhotoFeedAcceptanceTest @Autowired constructor(
    private val mvc: MockMvc,
    private val jdbc: JdbcTemplate,
    private val txManager: PlatformTransactionManager,
    private val storage: UserTeamQueryTestStorage,
) : BehaviorSpec({
    fun isolated(test: (PhotoQueryFixture) -> Unit) = TransactionTemplate(txManager).executeWithoutResult { tx ->
        storage.fail = false
        try {
            val fixture = photoQueryFixture(jdbc)
            jdbc.update("UPDATE generations SET activity_started_at = '2026-11-01', activity_ended_at = '2026-11-30' WHERE id = ?", fixture.generation)
            jdbc.update("UPDATE sessions SET starts_at = '2026-11-23T01:00:00Z', ends_at = '2026-11-23T04:00:00Z' WHERE id = ?", fixture.session)
            test(fixture)
        } finally {
            tx.setRollbackOnly()
        }
    }

    fun request(f: PhotoQueryFixture, user: Int = 1, session: Long = f.session) =
        mvc.perform(get("/api/sessions/$session/team-attendance-photos/feed")
            .header(HttpHeaders.AUTHORIZATION, "Bearer ${f.tokens[user]}"))

    fun approve(photo: Long): Long {
        val staff = jdbc.queryForObject("INSERT INTO staff(login_id, password_hash) VALUES ('weekly-photo-test', ?) RETURNING id",
            Long::class.java, STAFF_TEST_PASSWORD_HASH)!!
        jdbc.update("UPDATE team_attendance_photos SET status = 'APPROVED', decision_at = ?, decision_by_staff_id = ? WHERE id = ?",
            Timestamp.from(QUERY_NOW), staff, photo)
        return staff
    }

    given("주차별 팀 인증 피드") {
        then("운영진 승인 사진만 노출하고 승인 전 카드 없이 빈 목록을 반환한다") {
            isolated { f ->
                val first = f.photo()
                val second = f.photo(teamId = f.otherTeam, uploaderIndex = 2, roster = listOf(f.members[2]))
                request(f).andExpect(status().isOk).andExpect(jsonPath("$.items").isEmpty)
                jdbc.update("UPDATE team_attendance_photos SET status = 'APPROVED', decision_at = ?, automatically_approved = true WHERE id = ?",
                    Timestamp.from(QUERY_NOW), second)
                approve(first)
                request(f).andExpect(status().isOk).andExpect(header().string("Cache-Control", "no-store"))
                    .andExpect(jsonPath("$.sessionTitle").value("조회 세션"))
                    .andExpect(jsonPath("$.items.length()").value(1))
                    .andExpect(jsonPath("$.items[0].photoId").value(first))
                    .andExpect(jsonPath("$.items[0].uploader.position").value("SERVER"))
                    .andExpect(jsonPath("$.items[0].uploadedTime").value("11.23 10:59"))
                    .andExpect(jsonPath("$.items[0].imageUrl").value("https://photo.example.test/version-1"))
            }
        }
        then("같은 업로드 시각의 사진 ID 역순과 보관 만료·탈퇴 정보를 반영한다") {
            isolated { f ->
                val first = f.photo()
                val second = f.photo(teamId = f.otherTeam, uploaderIndex = 2, roster = listOf(f.members[2]))
                val staff = approve(first)
                jdbc.update("UPDATE team_attendance_photos SET status = 'APPROVED', decision_at = ?, decision_by_staff_id = ? WHERE id = ?",
                    Timestamp.from(QUERY_NOW), staff, second)
                request(f).andExpect(status().isOk)
                    .andExpect(jsonPath("$.items[0].photoId").value(second))
                    .andExpect(jsonPath("$.items[1].photoId").value(first))
                jdbc.update("UPDATE users SET deleted_at = ? WHERE id = ?", Timestamp.from(QUERY_NOW), f.users[2])
                jdbc.update("UPDATE team_attendance_photos SET uploaded_at = ? WHERE id = ?",
                    Timestamp.from(Instant.parse("2026-05-23T02:00:00Z")), second)
                request(f).andExpect(status().isOk)
                    .andExpect(jsonPath("$.items[1].uploader").value(null as Any?))
                    .andExpect(jsonPath("$.items[1].imageUrl").value(null as Any?))
                    .andExpect(jsonPath("$.items[1].imageUrlExpiresAt").value(null as Any?))
            }
        }
        then("제출 당시 명단에 운영진 정정을 적용하고 사진 선택과 팀 이동을 집계에 반영하지 않는다") {
            isolated { f ->
                val staff = approve(f.photo(roster = f.members))
                f.members.forEach { membership ->
                    jdbc.update("""
                        INSERT INTO attendance_records(generation_id, session_id, membership_id, presence_status)
                        VALUES (?, ?, ?, 'ABSENT')
                    """.trimIndent(), f.generation, f.session, membership)
                }
                fun correct(member: Int, status: String) {
                    jdbc.update("""
                        UPDATE attendance_records SET staff_override_status = ?, staff_override_at = ?, staff_override_by_staff_id = ?
                        WHERE session_id = ? AND membership_id = ?
                    """.trimIndent(), status, Timestamp.from(QUERY_NOW), staff, f.session, f.members[member])
                }
                correct(0, "PRESENT")
                request(f).andExpect(status().isOk)
                    .andExpect(jsonPath("$.items[0].attendedCount").value(1))
                    .andExpect(jsonPath("$.items[0].teamMemberCount").value(3))
                correct(0, "ABSENT")
                correct(1, "LATE_ONE_HOUR")
                correct(2, "EARLY_LEAVE_THREE_HOUR")
                jdbc.update("UPDATE memberships SET team_id = ? WHERE id = ?", f.otherTeam, f.members[1])
                request(f).andExpect(status().isOk)
                    .andExpect(jsonPath("$.items[0].attendedCount").value(2))
                    .andExpect(jsonPath("$.items[0].teamMemberCount").value(3))
            }
        }
        then("가입 승인과 현재 기수 역할을 검사하고 없는 세션과 정규 세션을 구분한다") {
            isolated { f ->
                mvc.perform(get("/api/sessions/${f.session}/team-attendance-photos/feed")).andExpect(status().isUnauthorized)
                jdbc.update("UPDATE memberships SET status = 'STAFF', team_id = NULL WHERE id = ?", f.members[1])
                request(f).andExpect(status().isOk)
                jdbc.update("UPDATE memberships SET status = 'OB' WHERE id = ?", f.members[1])
                request(f).andExpect(status().isForbidden).andExpect(jsonPath("$.code").value("TEAM_PHOTO_NOT_ELIGIBLE"))
                request(f, user = 0, session = Long.MAX_VALUE).andExpect(status().isNotFound)
                jdbc.update("UPDATE sessions SET starts_at = '2026-11-23T02:00:01Z' WHERE id = ?", f.session)
                request(f, user = 0).andExpect(status().isNotFound)
                jdbc.update("UPDATE sessions SET starts_at = '2026-11-23T02:00:00Z' WHERE id = ?", f.session)
                request(f, user = 0).andExpect(status().isOk)
                jdbc.update("UPDATE sessions SET session_type = 'REGULAR', location_name = '장소' WHERE id = ?", f.session)
                request(f, user = 0).andExpect(status().isConflict)
                jdbc.update("UPDATE generations SET activity_ended_at = '2026-11-22' WHERE id = ?", f.generation)
                request(f, user = 0).andExpect(status().isNotFound)
            }
        }
        then("생성한 OpenAPI가 상세 피드와 인증 및 오류 응답을 공개한다") {
            val operation = "\$['paths']['/api/sessions/{sessionId}/team-attendance-photos/feed']['get']"
            mvc.perform(get("/v3/api-docs")).andExpect(status().isOk)
                .andExpect(jsonPath("$operation.security[0].userBearerAuth").isArray)
                .andExpect(jsonPath("$operation.responses['200'].headers['Cache-Control']").exists())
                .andExpect(jsonPath("$operation.responses['403'].description").isString)
                .andExpect(jsonPath("\$['components']['schemas']['WeeklyTeamPhotoResponse']['properties']['attendedCount']").exists())
        }
    }
})
