package backend.yappplus.attendance

import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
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
internal class GenerationTeamPhotoAcceptanceTest @Autowired constructor(
    private val mvc: MockMvc,
    private val jdbc: JdbcTemplate,
    private val txManager: PlatformTransactionManager,
) : BehaviorSpec({
    fun isolated(test: (PhotoQueryFixture) -> Unit) = TransactionTemplate(txManager).executeWithoutResult { tx ->
        val fixture = photoQueryFixture(jdbc)
        jdbc.update(
            "UPDATE generations SET activity_started_at='2026-11-23', activity_ended_at='2026-12-31' WHERE id=?",
            fixture.generation,
        )
        jdbc.update(
            "UPDATE sessions SET starts_at='2026-11-19T02:00:00Z', ends_at='2026-11-19T03:00:00Z' WHERE id=?",
            fixture.session,
        )
        try {
            test(fixture)
        } finally {
            tx.setRollbackOnly()
        }
    }

    fun path(generationId: Long) = "/api/generations/$generationId/team-attendance-photos"
    fun request(fixture: PhotoQueryFixture, url: String = path(fixture.generation)) =
        mvc.perform(get(url).header(HttpHeaders.AUTHORIZATION, "Bearer ${fixture.tokens.first()}"))

    fun session(generationId: Long, title: String, start: Instant, type: String = "TEAM"): Long =
        jdbc.queryForObject(
            "INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at,location_name) VALUES (?,?,?,?,?,?) RETURNING id",
            Long::class.java, generationId, title, type, Timestamp.from(start), Timestamp.from(start.plusSeconds(3600)),
            if (type == "REGULAR") "정규 세션 장소" else null,
        )!!

    given("HOME-03과 MEM-05에 따른 기수별 팀 세션 사진 조회") {
        then("진행 중인 세션과 종료된 세션을 반환하고 승인 사진이 없는 세션 제목을 유지한다") {
            isolated { fixture ->
                val current = session(fixture.generation, "7주차", QUERY_NOW)
                fixture.copy(session = current).photo()
                session(fixture.generation, "미래 세션", QUERY_NOW.plusSeconds(1))
                session(fixture.generation, "정규 세션", QUERY_NOW.minusSeconds(86400), "REGULAR")
                val deleted = session(fixture.generation, "삭제 세션", QUERY_NOW.minusSeconds(172800))
                jdbc.update("UPDATE sessions SET deleted_at=now() WHERE id=?", deleted)
                request(fixture).andExpect(status().isOk)
                    .andExpect(header().string("Cache-Control", "no-store"))
                    .andExpect(jsonPath("$.sessions.length()").value(2))
                    .andExpect(jsonPath("$.sessions[0].title").value("7주차"))
                    .andExpect(jsonPath("$.sessions[0].photos").isEmpty)
                    .andExpect(jsonPath("$.sessions[1].sessionId").value(fixture.session))
                    .andExpect(jsonPath("$.sessions[1].photos").isEmpty)
                jdbc.update("UPDATE sessions SET deleted_at=now() WHERE generation_id=?", fixture.generation)
                request(fixture).andExpect(status().isOk).andExpect(jsonPath("$.sessions").isEmpty)
            }
        }

        then("운영진 최종 승인 사진을 승인 최신순으로 반환하고 만료된 URL만 비운다") {
            isolated { fixture ->
                val staff = jdbc.queryForObject(
                    "INSERT INTO staff(login_id,password_hash) VALUES (?,?) RETURNING id",
                    Long::class.java, "generation-photos-${fixture.generation}", "\$2a\$12\$" + "a".repeat(53),
                )!!
                val current = fixture.copy(session = session(fixture.generation, "7주차", QUERY_NOW))
                val pending = current.photo()
                jdbc.update("UPDATE team_attendance_photos SET status='REPLACED' WHERE id=?", pending)
                val newer = current.photo()
                val older = current.photo(teamId = fixture.otherTeam, uploaderIndex = 2, roster = listOf(fixture.members[2]))
                jdbc.update(
                    "UPDATE team_attendance_photos SET status='APPROVED', decision_by_staff_id=?, decision_at=? WHERE id=?",
                    staff, Timestamp.from(QUERY_NOW), newer,
                )
                jdbc.update(
                    """UPDATE team_attendance_photos SET status='APPROVED', decision_by_staff_id=?, decision_at=?,
                        uploaded_at='2026-05-23T02:00:00Z' WHERE id=?""",
                    staff, Timestamp.from(QUERY_NOW.minusSeconds(1)), older,
                )
                val automatic = fixture.photo()
                jdbc.update(
                    "UPDATE team_attendance_photos SET status='APPROVED', automatically_approved=true, decision_at=? WHERE id=?",
                    Timestamp.from(QUERY_NOW), automatic,
                )
                val rejected = fixture.photo(teamId = fixture.otherTeam, uploaderIndex = 2, roster = listOf(fixture.members[2]))
                jdbc.update("UPDATE team_attendance_photos SET status='REJECTED' WHERE id=?", rejected)
                request(fixture).andExpect(status().isOk)
                    .andExpect(jsonPath("$.sessions[0].photos.length()").value(2))
                    .andExpect(jsonPath("$.sessions[0].photos[0].photoId").value(newer))
                    .andExpect(jsonPath("$.sessions[0].photos[0].teamName").value("사진 팀"))
                    .andExpect(jsonPath("$.sessions[0].photos[0].approvedAt").value(QUERY_NOW.toString()))
                    .andExpect(jsonPath("$.sessions[0].photos[0].imageUrl").value("https://photo.example.test/version-1"))
                    .andExpect(jsonPath("$.sessions[0].photos[0].imageUrlExpiresAt").value("2026-11-23T02:05:00Z"))
                    .andExpect(jsonPath("$.sessions[0].photos[1].photoId").value(older))
                    .andExpect(jsonPath("$.sessions[0].photos[1].imageUrl").value(null as Any?))
                    .andExpect(jsonPath("$.sessions[0].photos[1].imageUrlExpiresAt").value(null as Any?))
                    .andExpect(jsonPath("$.sessions[1].photos").isEmpty)
            }
        }

        then("가입 승인과 대상 기수의 PLAYER 또는 STAFF 소속을 모두 확인한다") {
            isolated { fixture ->
                mvc.perform(get(path(fixture.generation))).andExpect(status().isUnauthorized)
                request(fixture, "/api/generations/abc/team-attendance-photos").andExpect(status().isBadRequest)
                request(fixture).andExpect(status().isOk)
                jdbc.update("UPDATE memberships SET status='STAFF' WHERE id=?", fixture.members.first())
                request(fixture).andExpect(status().isOk)
                jdbc.update("UPDATE memberships SET status='OB' WHERE id=?", fixture.members.first())
                request(fixture).andExpect(status().isForbidden)
                    .andExpect(jsonPath("$.code").value("TEAM_PHOTO_NOT_ELIGIBLE"))
                jdbc.update("UPDATE memberships SET status='PLAYER' WHERE id=?", fixture.members.first())
                request(fixture, path(Long.MAX_VALUE)).andExpect(status().isForbidden)
                jdbc.update("UPDATE generations SET activity_ended_at='2026-11-22', activity_started_at='2026-10-01' WHERE id=?", fixture.generation)
                request(fixture).andExpect(status().isForbidden)
                jdbc.update("DELETE FROM members WHERE user_id=?", fixture.users.first())
                request(fixture).andExpect(status().isForbidden)
                    .andExpect(jsonPath("$.code").value("MEMBER_APPROVAL_REQUIRED"))
            }
        }
    }
})
