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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.sql.Timestamp

@SpringBootTest(classes = [YappplusApplication::class])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class, UserTeamQueryTestConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class UserTeamMembersAcceptanceTest @Autowired constructor(
    private val mvc: MockMvc,
    private val jdbc: JdbcTemplate,
    private val txManager: PlatformTransactionManager,
) : BehaviorSpec({
    fun isolated(test: (PhotoQueryFixture) -> Unit) = TransactionTemplate(txManager).executeWithoutResult { tx ->
        try { test(photoQueryFixture(jdbc)) } finally { tx.setRollbackOnly() }
    }
    fun request(f: PhotoQueryFixture) = mvc.perform(get("/api/sessions/${f.session}/team-members")
        .header(HttpHeaders.AUTHORIZATION, "Bearer ${f.tokens[1]}"))

    given("TEAM 세션 기수의 현재 팀 PLAYER 사용자") {
        then("자기 팀의 선택 가능한 PLAYER만 membershipId순으로 보여주고 본인을 구분한다") {
            isolated { f ->
                jdbc.update("UPDATE memberships SET position=NULL WHERE id=?", f.members[0])
                request(f).andExpect(status().isOk).andExpect(header().string("Cache-Control", "no-store"))
                    .andExpect(jsonPath("$.teamId").value(f.team))
                    .andExpect(jsonPath("$.teamName").value("사진 팀"))
                    .andExpect(jsonPath("$.members.length()").value(2))
                    .andExpect(jsonPath("$.members[0].membershipId").value(f.members[0]))
                    .andExpect(jsonPath("$.members[0].name").value("사진 회원0"))
                    .andExpect(jsonPath("$.members[0].position").value(null as Any?))
                    .andExpect(jsonPath("$.members[0].isMe").value(false))
                    .andExpect(jsonPath("$.members[1].membershipId").value(f.members[1]))
                    .andExpect(jsonPath("$.members[1].position").value("SERVER"))
                    .andExpect(jsonPath("$.members[1].isMe").value(true))
                    .andExpect(jsonPath("$.members[1].userId").doesNotExist())
            }
        }
        then("OB 수료 유예 탈퇴와 soft delete 팀원은 사진 선택 명단에서 제외한다") {
            isolated { f ->
                listOf("OB", "COMPLETED_MEMBER", "DEFERRED", "WITHDRAWN").forEach { state ->
                    jdbc.update("UPDATE memberships SET status=?,withdrawn_at=CASE WHEN ?='WITHDRAWN' THEN clock_timestamp() ELSE NULL END WHERE id=?", state, state, f.members[0])
                    request(f).andExpect(status().isOk).andExpect(jsonPath("$.members.length()").value(1))
                        .andExpect(jsonPath("$.members[0].isMe").value(true))
                }
                jdbc.update("UPDATE memberships SET status='PLAYER',withdrawn_at=NULL WHERE id=?", f.members[0])
                jdbc.update("UPDATE users SET deleted_at=? WHERE id=?", Timestamp.from(QUERY_NOW), f.users[0])
                request(f).andExpect(status().isOk).andExpect(jsonPath("$.members.length()").value(1))
            }
        }
        then("팀을 이동하면 사진 스냅샷이 아닌 현재 팀 선택 명단으로 즉시 바뀐다") {
            isolated { f ->
                f.photo()
                jdbc.update("UPDATE memberships SET team_id=? WHERE id=?", f.otherTeam, f.members[1])
                request(f).andExpect(status().isOk).andExpect(jsonPath("$.teamId").value(f.otherTeam))
                    .andExpect(jsonPath("$.teamName").value("다른 팀"))
                    .andExpect(jsonPath("$.members.length()").value(2))
                    .andExpect(jsonPath("$.members[0].membershipId").value(f.members[1]))
                    .andExpect(jsonPath("$.members[0].isMe").value(true))
                    .andExpect(jsonPath("$.members[1].membershipId").value(f.members[2]))
            }
        }
        then("팀이 없거나 삭제됐거나 PLAYER가 아니면 조회를 차단한다") {
            isolated { f ->
                jdbc.update("UPDATE teams SET deleted_at=? WHERE id=?", Timestamp.from(QUERY_NOW), f.team)
                request(f).andExpect(status().isForbidden)
                jdbc.update("UPDATE teams SET deleted_at=NULL WHERE id=?", f.team)
                jdbc.update("UPDATE memberships SET team_id=NULL WHERE id=?", f.members[1])
                request(f).andExpect(status().isForbidden)
                jdbc.update("UPDATE memberships SET team_id=?,status='OB' WHERE id=?", f.team, f.members[1])
                request(f).andExpect(status().isForbidden)
            }
        }
        then("미인증 정규 세션 없는 세션과 다른 기수 접근을 구분한다") {
            isolated { f ->
                mvc.perform(get("/api/sessions/${f.session}/team-members")).andExpect(status().isUnauthorized)
                mvc.perform(head("/api/sessions/${f.session}/team-members")).andExpect(status().isUnauthorized)
                jdbc.update("UPDATE sessions SET session_type='REGULAR',location_name='장소' WHERE id=?", f.session)
                request(f).andExpect(status().isConflict).andExpect(jsonPath("$.code").value("TEAM_PHOTO_UNAVAILABLE"))
                jdbc.update("UPDATE sessions SET session_type='TEAM',location_name=NULL,deleted_at=? WHERE id=?", Timestamp.from(QUERY_NOW), f.session)
                request(f).andExpect(status().isNotFound)
                mvc.perform(get("/api/sessions/9223372036854775807/team-members").header(HttpHeaders.AUTHORIZATION, "Bearer ${f.tokens[1]}"))
                    .andExpect(status().isNotFound)
                val generation = jdbc.queryForObject("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (21602,'다른 기수','2161-01-01','2161-06-30') RETURNING id", Long::class.java)!!
                val session = jdbc.queryForObject("INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at) VALUES (?,'타 기수 세션','TEAM','2161-01-10T05:00:00Z','2161-01-10T09:00:00Z') RETURNING id", Long::class.java, generation)!!
                mvc.perform(get("/api/sessions/$session/team-members").header(HttpHeaders.AUTHORIZATION, "Bearer ${f.tokens[1]}"))
                    .andExpect(status().isForbidden)
            }
        }
    }
})
