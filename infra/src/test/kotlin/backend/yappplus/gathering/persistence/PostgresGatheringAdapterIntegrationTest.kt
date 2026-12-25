package backend.yappplus.gathering.persistence

import backend.yappplus.gathering.GatheringDefinition
import backend.yappplus.gathering.GatheringState
import backend.yappplus.gathering.InvalidGatheringDefinitionException
import backend.yappplus.gathering.application.GatheringCapacityReachedException
import backend.yappplus.gathering.application.GatheringCommandPort
import backend.yappplus.gathering.application.GatheringMembershipClosedException
import backend.yappplus.gathering.application.GatheringParticipantIneligibleException
import backend.yappplus.gathering.application.GatheringQueries
import backend.yappplus.gathering.application.GatheringQueryPort
import backend.yappplus.gathering.application.GatheringRecruitmentAnchor
import backend.yappplus.testing.ClonedPostgresTestConfiguration
import backend.yappplus.user.UserId
import backend.yappplus.user.application.MemberApprovalAccessService
import backend.yappplus.user.application.MemberApprovalRequiredException
import backend.yappplus.user.persistence.JdbcMemberApprovalAccessAdapter
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@SpringBootTest(
    classes = [GatheringPersistenceTestApplication::class],
    properties = [
        "spring.config.import=classpath:application-db.yml",
        "spring.autoconfigure.exclude=org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration,org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration",
    ],
)
@ApplyExtension(SpringExtension::class)
class PostgresGatheringAdapterIntegrationTest @Autowired constructor(
    commands: GatheringCommandPort,
    reads: GatheringQueryPort,
    jdbc: JdbcTemplate,
    queries: GatheringQueries,
    clock: GatheringTestClock,
    transactionManager: PlatformTransactionManager,
) : BehaviorSpec({
    beforeEach { clock.now = CREATED_AT }

    given("소모임과 참여 관계를 저장할 때") {
        then("모임장을 한 번만 집계하고 동시 추가에도 정원을 넘지 않는다") {
            val leader = user(jdbc)
            val first = user(jdbc)
            val second = user(jdbc)
            val gathering = commands.create(definition(leader))
            commands.addMember(gathering.id, leader)
            reads.find(gathering.id)?.participantCount shouldBe 1

            val start = CountDownLatch(1)
            Executors.newFixedThreadPool(2).use { executor ->
                val additions = listOf(first, second).map { member ->
                    executor.submit<Boolean> {
                        start.await()
                        try {
                            commands.addMember(gathering.id, member)
                            commands.addMember(gathering.id, member)
                            true
                        } catch (_: GatheringCapacityReachedException) {
                            false
                        }
                    }
                }
                start.countDown()
                additions.count { it.get(10, TimeUnit.SECONDS) } shouldBe 1
            }
            val summary = checkNotNull(reads.find(gathering.id))
            summary.gathering shouldBe gathering
            summary.participantCount shouldBe 2
        }

        then("마감 시각과 참조 무결성, 참여자 중복을 PostgreSQL이 강제한다") {
            val leader = user(jdbc)
            val member = user(jdbc)
            shouldThrow<InvalidGatheringDefinitionException> {
                commands.create(definition(leader).copy(recruitmentClosesAt = CREATED_AT))
            }
            shouldThrow<GatheringParticipantIneligibleException> {
                commands.create(definition(UserId(Long.MAX_VALUE)))
            }
            val gathering = commands.create(definition(leader))
            commands.addMember(gathering.id, member)
            shouldThrow<DataIntegrityViolationException> {
                jdbc.update("UPDATE gatherings SET recruitment_closes_at = NULL WHERE id = ?", gathering.id)
            }
            shouldThrow<DataIntegrityViolationException> {
                jdbc.update("UPDATE gatherings SET capacity = 1 WHERE id = ?", gathering.id)
            }
            listOf(member, leader, UserId(Long.MAX_VALUE)).forEach { invalid ->
                shouldThrow<DataIntegrityViolationException> {
                    jdbc.update(
                        "INSERT INTO gathering_members (gathering_id, leader_user_id, user_id, joined_at) VALUES (?, ?, ?, now())",
                        gathering.id, leader.value, invalid.value,
                    )
                }
            }
        }
    }

    given("소모임 종료 및 삭제 요청") {
        then("삭제된 인증 글도 이력에 포함하고 조기 종료 시각은 다시 요청해도 유지한다") {
            val leader = user(jdbc)
            val member = user(jdbc)
            val active = commands.create(definition(leader))
            val empty = commands.create(definition(leader))
            commands.addMember(active.id, member)
            commands.delete(empty.id)
            reads.find(empty.id) shouldBe null
            clock.now = CLOSES_AT.plusSeconds(60)
            val now = clock.now.atOffset(java.time.ZoneOffset.UTC)
            jdbc.update(
                """
                INSERT INTO gathering_activity_posts (gathering_id, author_user_id, activity_week, created_at, photo_references, deleted_at)
                VALUES (?, ?, 1, ?, ARRAY['cover'], ?)
                """.trimIndent(), active.id, leader.value, now, now,
            )
            shouldThrow<backend.yappplus.gathering.application.GatheringDeletionConflictException> {
                commands.delete(active.id)
            }
            commands.end(active.id)
            clock.now = clock.now.plusSeconds(60)
            commands.end(active.id)
            reads.find(active.id)?.state shouldBe GatheringState.ENDED
            reads.find(active.id)?.gathering?.activityEndedAt shouldBe now.toInstant()
        }
    }

    given("모집 마감과 활동 종료 경계에서") {
        then("모임장만 있는 소모임은 마감 시 반려되고 모집 중 멤버가 합류한 모임은 활동을 시작한다") {
            val leader = user(jdbc)
            val member = user(jdbc)
            val lateMember = user(jdbc)
            val rejected = commands.create(definition(leader))
            val active = commands.create(definition(leader).copy(capacity = 3))
            clock.now = CLOSES_AT.minusNanos(1_000)
            commands.addMember(active.id, member)
            reads.find(rejected.id)?.state shouldBe GatheringState.RECRUITING

            clock.now = CLOSES_AT
            reads.find(rejected.id)?.state shouldBe GatheringState.REJECTED
            shouldThrow<GatheringMembershipClosedException> { commands.addMember(rejected.id, lateMember) }
            reads.find(active.id)?.state shouldBe GatheringState.ACTIVE
            commands.addMember(active.id, lateMember)
            reads.find(active.id)?.participantCount shouldBe 3

            clock.now = Instant.parse("2027-03-21T15:00:00Z")
            reads.find(active.id)?.state shouldBe GatheringState.ENDED
        }
    }

    given("앱과 어드민이 같은 조회를 사용할 때") {
        then("승인된 비멤버가 조회할 수 있고 삭제된 소모임과 승인되지 않거나 탈퇴한 요청자를 제외한다") {
            val leader = user(jdbc)
            val viewer = user(jdbc)
            val pending = user(jdbc, approved = false)
            val withdrawn = user(jdbc)
            jdbc.update("INSERT INTO members (user_id) VALUES (?)", pending.value)
            jdbc.update("UPDATE users SET name=NULL, phone_number=NULL, oidc_subject=NULL, deleted_at=now() WHERE id=?", withdrawn.value)
            val deleted = commands.create(definition(leader))
            val visible = commands.create(definition(leader))
            jdbc.update("UPDATE gatherings SET deleted_at = created_at WHERE id = ?", deleted.id)

            queries.appFind(viewer, visible.id)?.gathering shouldBe visible
            queries.appList(viewer, deleted.id - 1, 1).map { it.gathering.id } shouldBe listOf(visible.id)
            queries.adminList(deleted.id - 1, 1) shouldBe queries.appList(viewer, deleted.id - 1, 1)
            queries.appFind(viewer, deleted.id) shouldBe null
            queries.adminFind(deleted.id) shouldBe null
            shouldThrow<MemberApprovalRequiredException> { queries.appFind(pending, visible.id) }
            shouldThrow<MemberApprovalRequiredException> { queries.appList(withdrawn, null, 1) }
        }
    }

    given("마감 시각으로 소모임 목록을 페이지 조회할 때") {
        then("모집 중 우선과 마감 시각·ID 오름차순을 유지하고 삭제 항목은 제외한다") {
            val asOf = Instant.parse("2025-12-17T06:00:00Z")
            clock.now = asOf.minusSeconds(3_600)
            val leader = user(jdbc)
            fun create(secondsFromCutoff: Long) =
                commands.create(definition(leader).copy(recruitmentClosesAt = asOf.plusSeconds(secondsFromCutoff)))

            val closedAtCutoff = create(0)
            val later = create(120)
            val first = create(60)
            val tied = create(60)
            val closedEarlier = create(-60)
            val deleted = create(30)
            jdbc.update("UPDATE gatherings SET deleted_at = ? WHERE id = ?", asOf.atOffset(ZoneOffset.UTC), deleted.id)

            val page = reads.listByRecruitment(asOf, null, 2)
            page.map { it.gathering.id } shouldBe listOf(first.id, tied.id)
            page.map { it.state } shouldBe listOf(GatheringState.RECRUITING, GatheringState.RECRUITING)
            val anchor = GatheringRecruitmentAnchor(tied.definition.recruitmentClosesAt, tied.id)

            clock.now = asOf.plusSeconds(150)
            create(180)
            val next = reads.listByRecruitment(asOf, anchor, 3)
            next.map { it.gathering.id } shouldBe listOf(later.id, closedEarlier.id, closedAtCutoff.id)
            next.map { it.state } shouldBe listOf(GatheringState.RECRUITING, GatheringState.REJECTED, GatheringState.REJECTED)

            val last = GatheringRecruitmentAnchor(closedAtCutoff.definition.recruitmentClosesAt, closedAtCutoff.id)
            reads.listByRecruitment(asOf, last, 2) shouldBe emptyList()
        }
    }

    given("COM-03의 모집 마감과 활동 종료가 같은 시각에 발생할 때") {
        then("소모임 필터는 반려·종료·삭제를 페이지 제한 전에 제외한다") {
            TransactionTemplate(transactionManager).executeWithoutResult { transaction ->
                transaction.setRollbackOnly()
                val asOf = Instant.parse("2024-04-07T15:00:00Z")
                clock.now = Instant.parse("2023-12-30T00:00:00Z")
                val leader = user(jdbc)
                val member = user(jdbc)
                fun create(closesAt: Instant) = commands.create(definition(leader).copy(recruitmentClosesAt = closesAt))

                val endsAtCutoff = create(Instant.parse("2023-12-31T15:00:00Z"))
                commands.addMember(endsAtCutoff.id, member)
                val rejected = create(asOf)
                val active = create(asOf)
                commands.addMember(active.id, member)
                val earlyEnded = create(asOf.minusSeconds(3_600))
                commands.addMember(earlyEnded.id, member)
                jdbc.update("UPDATE gatherings SET activity_ended_at = ? WHERE id = ?", asOf.atOffset(ZoneOffset.UTC), earlyEnded.id)
                val recruiting = create(asOf.plusSeconds(60))
                val deleted = create(asOf.plusSeconds(30))
                jdbc.update("UPDATE gatherings SET deleted_at = ? WHERE id = ?", asOf.atOffset(ZoneOffset.UTC), deleted.id)

                val before = reads.listByRecruitment(asOf.minusNanos(1_000), null, 10, onlyRecruitingOrActive = true)
                before.map { it.gathering.id } shouldBe listOf(rejected.id, active.id, recruiting.id, endsAtCutoff.id, earlyEnded.id)
                before.takeLast(2).map { it.state } shouldBe listOf(GatheringState.ACTIVE, GatheringState.ACTIVE)
                reads.listByRecruitment(asOf, null, 10).single { it.gathering.id == earlyEnded.id }.state shouldBe GatheringState.ENDED

                val first = reads.listByRecruitment(asOf, null, 1, onlyRecruitingOrActive = true).single()
                first.gathering.id shouldBe recruiting.id
                first.state shouldBe GatheringState.RECRUITING
                first.participantCount shouldBe 1

                val anchor = GatheringRecruitmentAnchor(recruiting.definition.recruitmentClosesAt, recruiting.id)
                val next = reads.listByRecruitment(asOf, anchor, 1, onlyRecruitingOrActive = true).single()
                next.gathering.id shouldBe active.id
                next.state shouldBe GatheringState.ACTIVE
                next.participantCount shouldBe 2
                reads.listByRecruitment(
                    asOf, GatheringRecruitmentAnchor(asOf, active.id), 1, onlyRecruitingOrActive = true,
                ) shouldBe emptyList()
            }
        }
    }
})

@SpringBootConfiguration
@EnableAutoConfiguration
@Import(ClonedPostgresTestConfiguration::class, PostgresGatheringAdapter::class, JdbcMemberApprovalAccessAdapter::class)
internal class GatheringPersistenceTestApplication {
    @Bean
    fun clock() = GatheringTestClock()

    @Bean
    fun queries(port: GatheringQueryPort, approval: JdbcMemberApprovalAccessAdapter) =
        GatheringQueries(port, MemberApprovalAccessService(approval))
}

class GatheringTestClock : Clock() {
    @Volatile
    var now: Instant = CREATED_AT

    override fun instant(): Instant = now
    override fun getZone(): ZoneId = ZoneOffset.UTC
    override fun withZone(zone: ZoneId): Clock = Clock.fixed(now, zone)
}

private val CREATED_AT = Instant.parse("2026-12-17T00:00:00Z")
private val CLOSES_AT = Instant.parse("2026-12-19T06:00:00Z")
private val sequence = AtomicInteger(810000)

private fun definition(leader: UserId) =
    GatheringDefinition(leader, "책 모임", "함께 읽어요", "gathering/thumbnail", 2, CLOSES_AT)

private fun user(jdbc: JdbcTemplate, approved: Boolean = true): UserId {
    val n = sequence.incrementAndGet()
    val id = checkNotNull(jdbc.queryForObject(
        "INSERT INTO users (name, phone_number, oidc_provider, oidc_subject) VALUES (?, ?, 'GOOGLE', ?) RETURNING id",
        Long::class.java, "회원 $n", "+8210$n", "gathering-$n",
    ))
    if (approved) jdbc.update(
        "INSERT INTO members (user_id, review_status, review_source, role, reviewed_at) VALUES (?, 'APPROVED', 'AUTOMATIC', 'PLAYER', now())",
        id,
    )
    return UserId(id)
}
