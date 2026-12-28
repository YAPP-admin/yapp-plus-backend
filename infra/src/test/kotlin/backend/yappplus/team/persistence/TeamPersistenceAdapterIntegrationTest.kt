package backend.yappplus.team.persistence

import backend.yappplus.gathering.application.GatheringMemberCategory
import backend.yappplus.team.application.CreateTeamCommand
import backend.yappplus.team.application.ReplaceTeamMembersCommand
import backend.yappplus.team.application.TeamAssignmentStaleException
import backend.yappplus.team.application.TeamMemberIneligibleException
import backend.yappplus.team.application.TeamManagementPort
import backend.yappplus.team.application.TeamMemberCommand
import backend.yappplus.user.persistence.GenerationJpaEntity
import backend.yappplus.user.persistence.GenerationJpaRepository
import backend.yappplus.user.persistence.UserJpaEntity
import backend.yappplus.user.persistence.MembershipJpaEntity
import com.zaxxer.hikari.HikariDataSource
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.persistence.autoconfigure.EntityScan
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Import
import org.springframework.data.jpa.repository.config.EnableJpaRepositories
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.annotation.Transactional
import org.testcontainers.postgresql.PostgreSQLContainer
import java.time.LocalDate

@SpringBootTest(
    classes = [TeamTestApplication::class],
    properties = ["spring.config.import=classpath:application-db.yml"],
)
@Transactional
@ApplyExtension(SpringExtension::class)
internal class TeamPersistenceAdapterIntegrationTest @Autowired constructor(
    private val teamPort: TeamManagementPort,
    private val jdbcTemplate: JdbcTemplate,
    private val entityManager: jakarta.persistence.EntityManager,
) : BehaviorSpec({
    given("같은 Generation의 PLAYER Membership 두 명") {
        val generationId = insertGeneration(jdbcTemplate, 201)
        val userA = insertUser(jdbcTemplate, "+821020000001", "team-a")
        val userB = insertUser(jdbcTemplate, "+821020000002", "team-b")
        val membershipA = insertMembership(jdbcTemplate, userA, generationId)
        val membershipB = insertMembership(jdbcTemplate, userB, generationId)

        `when`("Team을 생성하고 다른 Team의 팀원을 전체 교체로 이동하면") {
            val first = teamPort.create(
                CreateTeamCommand(
                    generationId,
                    "첫 팀",
                    null,
                    listOf(TeamMemberCommand(membershipA, null)),
                    9001,
                ),
            )
            val second = teamPort.create(
                CreateTeamCommand(
                    generationId,
                    "둘째 팀",
                    "서비스",
                    listOf(TeamMemberCommand(membershipB, null)),
                    9001,
                ),
            )
            val moved = teamPort.replaceMembers(
                ReplaceTeamMembersCommand(
                    generationId,
                    second.teamId,
                    second.version,
                    listOf(TeamMemberCommand(membershipA, first.teamId)),
                    9001,
                ),
            )

            then("원본 Team은 빈 상태로 남고 대상 Team으로 원자 이동된다") {
                teamPort.find(generationId, first.teamId).totalMemberCount shouldBe 0
                moved.members.single().membershipId shouldBe membershipA
                teamPort.findCandidates(generationId, null).map { it.membershipId to it.assigned }.toMap() shouldBe mapOf(membershipA to true, membershipB to false)
            }
        }

        `when`("현재 소속과 다른 기대값으로 교체하면") {
            val team = teamPort.findAll(generationId).first()
            then("stale 오류로 전체 요청이 거부된다") {
                io.kotest.assertions.throwables.shouldThrow<TeamAssignmentStaleException> {
                    teamPort.replaceMembers(
                        ReplaceTeamMembersCommand(
                            generationId,
                            team.teamId,
                            team.version,
                            listOf(TeamMemberCommand(membershipA, null)),
                            9001,
                        ),
                    )
                }
            }
        }
    }

    given("과거 기수와 현재 기수에 운영진 소속이 있을 때") {
        then("소모임 대상 분류를 소속별로 반환하고 유예회원도 후보에 유지한다") {
            val past = jdbcTemplate.queryForObject(
                "INSERT INTO generations(number, name, activity_started_at, activity_ended_at) VALUES (203, '203기', DATE '2025-01-01', DATE '2025-06-30') RETURNING id",
                Long::class.java,
            )!!
            val current = jdbcTemplate.queryForObject(
                "INSERT INTO generations(number, name, activity_started_at, activity_ended_at) VALUES (204, '204기', DATE '2026-07-01', DATE '2026-12-31') RETURNING id",
                Long::class.java,
            )!!
            val former = insertUser(jdbcTemplate, "+821020000011", "former")
            val active = insertUser(jdbcTemplate, "+821020000012", "active")
            val deferred = insertUser(jdbcTemplate, "+821020000013", "deferred")
            for (id in listOf(former, active)) {
                jdbcTemplate.update(
                    "INSERT INTO memberships (user_id, generation_id, joined_as, status, joined_at, status_changed_at) VALUES (?, ?, 'STAFF', 'STAFF', now(), now())",
                    id, past,
                )
            }
            jdbcTemplate.update(
                "INSERT INTO memberships (user_id, generation_id, joined_as, status, joined_at, status_changed_at) VALUES (?, ?, 'STAFF', 'STAFF', now(), now())",
                active, current,
            )
            val deferredId = insertMembership(jdbcTemplate, deferred, current)
            jdbcTemplate.update("UPDATE memberships SET status = 'DEFERRED' WHERE id = ?", deferredId)
            val old = teamPort.findCandidates(past, false).associateBy { it.userId }
            old.getValue(former).memberCategory shouldBe GatheringMemberCategory.FORMER_STAFF
            old.getValue(active).memberCategory shouldBe null
            val recent = teamPort.findCandidates(current, null).associateBy { it.userId }
            recent.getValue(active).memberCategory shouldBe GatheringMemberCategory.ACTIVE_STAFF
            recent.getValue(deferred).memberCategory shouldBe null
        }
    }

    given("Team 소속 회원이 탈퇴한 경우") {
        then("전체 교체와 Team 삭제 후에도 기존 연결을 보존하고 이름을 익명화한다") {
            val generationId = jdbcTemplate.queryForObject(
                "INSERT INTO generations(number, name, activity_started_at, activity_ended_at) VALUES (202, '202기', DATE '2027-01-01', DATE '2027-06-30') RETURNING id",
                Long::class.java,
            )!!
            val userId = insertUser(jdbcTemplate, "+821020000003", "team-withdrawn")
            val membershipId = insertMembership(jdbcTemplate, userId, generationId)
            val team = teamPort.create(CreateTeamCommand(generationId, "보존 팀", null,
                listOf(TeamMemberCommand(membershipId, null)), 9001))
            entityManager.flush()
            jdbcTemplate.update("UPDATE memberships SET status = 'WITHDRAWN', withdrawn_at = now(), status_changed_at = now() WHERE id = ?", membershipId)
            entityManager.clear()
            teamPort.find(generationId, team.teamId).members.single().name shouldBe "탈퇴 사용자"
            teamPort.findCandidates(generationId, null).none { it.membershipId == membershipId } shouldBe true
            io.kotest.assertions.throwables.shouldThrow<TeamMemberIneligibleException> {
                teamPort.replaceMembers(ReplaceTeamMembersCommand(generationId, team.teamId, team.version,
                    listOf(TeamMemberCommand(membershipId, team.teamId)), 9001))
            }
            val replaced = teamPort.replaceMembers(ReplaceTeamMembersCommand(generationId, team.teamId,
                team.version, emptyList(), 9001))
            replaced.totalMemberCount shouldBe 1
            jdbcTemplate.queryForObject("SELECT team_id FROM memberships WHERE id = ?", Long::class.java,
                membershipId) shouldBe team.teamId
            teamPort.delete(generationId, team.teamId, 9001)
            jdbcTemplate.queryForObject("SELECT team_id FROM memberships WHERE id = ?", Long::class.java,
                membershipId) shouldBe team.teamId
        }
    }

})

@SpringBootConfiguration
@EnableAutoConfiguration
@EntityScan(basePackageClasses = [UserJpaEntity::class])
@EnableJpaRepositories(basePackageClasses = [TeamJpaRepository::class, TeamMembershipJpaRepository::class, GenerationJpaRepository::class])
@Import(TeamPersistenceAdapter::class)
internal class TeamTestApplication {
    @org.springframework.context.annotation.Bean
    fun clock(): java.time.Clock = java.time.Clock.fixed(java.time.Instant.parse("2026-06-30T15:00:00Z"), java.time.ZoneOffset.UTC)

    @org.springframework.context.annotation.Bean
    @ServiceConnection
    fun postgres(): PostgreSQLContainer = PostgreSQLContainer("postgres:17-alpine")
}

private fun insertGeneration(jdbcTemplate: JdbcTemplate, number: Int): Long = jdbcTemplate.queryForObject(
    "INSERT INTO generations (number, name, activity_started_at, activity_ended_at) VALUES (?, ?, ?, ?) RETURNING id",
    Long::class.java,
    number,
    "${number}기",
    LocalDate.of(2026, 1, 1),
    LocalDate.of(2026, 6, 30),
)!!

private fun insertUser(jdbcTemplate: JdbcTemplate, phone: String, subject: String): Long = jdbcTemplate.queryForObject(
    "INSERT INTO users (name, phone_number, oidc_provider, oidc_subject) VALUES (?, ?, 'APPLE', ?) RETURNING id",
    Long::class.java,
    subject,
    phone,
    subject,
)!!

private fun insertMembership(jdbcTemplate: JdbcTemplate, userId: Long, generationId: Long): Long = jdbcTemplate.queryForObject(
    "INSERT INTO memberships (user_id, generation_id, joined_as, status, joined_at, status_changed_at) VALUES (?, ?, 'PLAYER', 'PLAYER', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP) RETURNING id",
    Long::class.java,
    userId,
    generationId,
)!!
