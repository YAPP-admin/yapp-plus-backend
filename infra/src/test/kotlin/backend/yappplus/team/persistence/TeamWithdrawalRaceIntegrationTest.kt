package backend.yappplus.team.persistence

import backend.yappplus.team.application.CreateTeamCommand
import backend.yappplus.team.application.ReplaceTeamMembersCommand
import backend.yappplus.team.application.TeamManagementPort
import backend.yappplus.team.application.TeamMemberCommand
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@SpringBootTest(classes = [TeamTestApplication::class], properties = ["spring.config.import=classpath:application-db.yml"])
@ApplyExtension(SpringExtension::class)
internal class TeamWithdrawalRaceIntegrationTest @Autowired constructor(
    private val teams: TeamManagementPort,
    private val jdbc: JdbcTemplate,
    private val transactions: PlatformTransactionManager,
) : BehaviorSpec({
    given("Team 전체 교체가 Membership 잠금을 기다리는 동안 탈퇴가 확정되면") {
        then("잠금 후 최신 WITHDRAWN 상태를 읽어 과거 Team 연결을 보존한다") {
            val generationId = jdbc.queryForObject("""INSERT INTO generations(number, name, activity_started_at, activity_ended_at)
                VALUES (205, '205기', DATE '2029-01-01', DATE '2029-06-30') RETURNING id""".trimIndent(), Long::class.java)!!
            val userId = jdbc.queryForObject("""INSERT INTO users(name, phone_number, oidc_provider, oidc_subject)
                VALUES ('경합 회원', '+821020000205', 'APPLE', 'team-race-205') RETURNING id""".trimIndent(), Long::class.java)!!
            val membershipId = jdbc.queryForObject("""INSERT INTO memberships(user_id, generation_id, joined_as, status, joined_at, status_changed_at)
                VALUES (?, ?, 'PLAYER', 'PLAYER', now(), now()) RETURNING id""".trimIndent(), Long::class.java, userId, generationId)!!
            val team = teams.create(CreateTeamCommand(generationId, "경합 팀", null,
                listOf(TeamMemberCommand(membershipId, null)), 9001))
            val held = CountDownLatch(1)
            val release = CountDownLatch(1)
            val executor = Executors.newFixedThreadPool(2)
            try {
                val withdrawal = executor.submit<Boolean> {
                    TransactionTemplate(transactions).execute {
                        jdbc.queryForObject("SELECT id FROM memberships WHERE id = ? FOR UPDATE", Long::class.java, membershipId)
                        jdbc.update("UPDATE memberships SET status = 'WITHDRAWN', withdrawn_at = now(), status_changed_at = now() WHERE id = ?", membershipId)
                        held.countDown()
                        check(release.await(10, TimeUnit.SECONDS))
                        true
                    }
                }
                held.await(10, TimeUnit.SECONDS) shouldBe true
                val replacement = executor.submit<backend.yappplus.team.application.TeamView> {
                    teams.replaceMembers(ReplaceTeamMembersCommand(generationId, team.teamId, team.version,
                        emptyList(), 9001))
                }
                val blocked = (1..100).any {
                    if (jdbc.queryForObject("""SELECT EXISTS(SELECT 1 FROM pg_stat_activity
                        WHERE datname = current_database() AND cardinality(pg_blocking_pids(pid)) > 0)""".trimIndent(),
                            Boolean::class.java) == true) true else { Thread.sleep(30); false }
                }
                blocked shouldBe true
                release.countDown()
                withdrawal.get(10, TimeUnit.SECONDS) shouldBe true
                replacement.get(10, TimeUnit.SECONDS).totalMemberCount shouldBe 1
                jdbc.queryForObject("SELECT team_id FROM memberships WHERE id = ?", Long::class.java, membershipId) shouldBe team.teamId
                teams.find(generationId, team.teamId).members.single().name shouldBe "탈퇴 사용자"
            } finally {
                release.countDown()
                executor.shutdownNow()
                executor.awaitTermination(10, TimeUnit.SECONDS)
                jdbc.update("DELETE FROM memberships WHERE id = ?", membershipId)
                jdbc.update("DELETE FROM teams WHERE id = ?", team.teamId)
                jdbc.update("DELETE FROM users WHERE id = ?", userId)
                jdbc.update("DELETE FROM generations WHERE id = ?", generationId)
            }
        }
    }
})
