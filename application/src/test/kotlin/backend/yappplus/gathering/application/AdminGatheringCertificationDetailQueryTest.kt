package backend.yappplus.gathering.application

import backend.yappplus.gathering.Gathering
import backend.yappplus.gathering.GatheringDefinition
import backend.yappplus.gathering.GatheringWeek
import backend.yappplus.user.UserId
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import java.time.Instant

internal class AdminGatheringCertificationDetailQueryTest : BehaviorSpec({
    val closesAt = Instant.parse("2026-12-19T06:00:00Z")
    val weekTwoStart = Instant.parse("2026-12-20T15:00:00Z")
    val gathering = Gathering(1L, GatheringDefinition(UserId(1L), "책 모임", "매주 한 권", "cover", 3, closesAt), closesAt.minusSeconds(3600))
    val issued = mutableListOf<String>()
    val photos = GatheringPhotoReadPort { reference ->
        issued += reference
        "https://photos.test/$reference"
    }
    val representative = AdminGatheringCertificationPost(
        1L, "작성자", closesAt, null, listOf("first", "second"), 1, 0, emptyList(),
    )
    val details = object : AdminGatheringCertificationDetailPort {
        override fun read(gatheringId: Long, week: GatheringWeek, now: Instant, after: GatheringPostAnchor?, limit: Int): AdminGatheringCertificationDetailSnapshot? {
            if (gatheringId != gathering.id) return null
            return AdminGatheringCertificationDetailSnapshot(
                GatheringSummary(gathering, 2, gathering.stateAt(now, hasMemberAtClose = true)),
                if (week.number == 1) listOf(representative) else emptyList(),
            )
        }
    }
    val query = AdminGatheringCertificationDetailQuery(details, photos)

    beforeEach { issued.clear() }

    given("COM-03 모집 마감과 한국 시간 월요일 정각을 기준으로 주차를 조회할 때") {
        then("월요일 정각부터 새 주차를 조회하고 첫 주차는 실제 모집 마감 시각부터 시작한다") {
            shouldThrow<AdminGatheringCertificationFutureWeekException> {
                query.read(gathering.id, GatheringWeek(2), weekTwoStart.minusNanos(1))
            }
            val nextWeek = query.read(gathering.id, GatheringWeek(2), weekTwoStart)
            nextWeek.startsAt shouldBe weekTwoStart
            nextWeek.status shouldBe AdminGatheringCertificationDetailStatus.IN_PROGRESS
            nextWeek.representativePost shouldBe null
            issued shouldBe emptyList()

            val firstWeek = query.read(gathering.id, GatheringWeek(1), weekTwoStart)
            firstWeek.startsAt shouldBe closesAt
            firstWeek.endsAt shouldBe weekTwoStart
            firstWeek.status shouldBe AdminGatheringCertificationDetailStatus.COMPLETED
            firstWeek.representativePost?.photoUrls shouldBe listOf("https://photos.test/first", "https://photos.test/second")
        }
    }

    given("삭제된 소모임과 활동을 시작하지 않은 소모임을 조회할 때") {
        then("오류를 구분하고 대표 글이 있어도 사진 읽기 URL을 발급하지 않는다") {
            shouldThrow<GatheringNotFoundException> { query.read(2L, GatheringWeek(1), weekTwoStart) }
            shouldThrow<AdminGatheringCertificationNotActiveException> {
                query.read(gathering.id, GatheringWeek(1), closesAt.minusNanos(1))
            }
            issued shouldBe emptyList()
        }
    }

    given("같은 시각의 인증 글이 21개인 주차를 조회할 때") {
        then("20번째 글을 커서로 사용하고 다음 페이지에 마지막 글만 반환한다") {
            val week = GatheringWeek(1)
            val summary = GatheringSummary(gathering, 2, gathering.stateAt(weekTwoStart, hasMemberAtClose = true))
            val port = object : AdminGatheringCertificationDetailPort {
                override fun read(
                    gatheringId: Long, week: GatheringWeek, now: Instant, after: GatheringPostAnchor?, limit: Int,
                ): AdminGatheringCertificationDetailSnapshot {
                    val rows = (1L..21L).filter { it > (after?.id ?: 0L) }.take(limit)
                    return AdminGatheringCertificationDetailSnapshot(summary, rows.map { representative.copy(id = it) })
                }
            }
            val pages = AdminGatheringCertificationDetailQuery(port, photos)
            val first = pages.posts(gathering.id, week, weekTwoStart, null)
            first.items.size shouldBe 20
            first.nextAnchor shouldBe GatheringPostAnchor(week, closesAt, 20L)
            val second = pages.posts(gathering.id, week, weekTwoStart, first.nextAnchor)
            second.items.single().post.id shouldBe 21L
            second.nextAnchor shouldBe null
        }
    }

    given("종료된 모임의 마지막 주를 조회할 때") {
        then("미인증 주는 진행 중으로 표시하지 않고 조기 종료 시각까지 집계한다") {
            val endedAt = weekTwoStart.plusSeconds(3600)
            val ended = Gathering(gathering.id, gathering.definition, closesAt.minusSeconds(3600), endedAt)
            val summary = GatheringSummary(ended, 2, ended.stateAt(endedAt, hasMemberAtClose = true))
            val result = AdminGatheringCertificationQuery { _, _ ->
                AdminGatheringCertificationSnapshot(summary, "모임장", emptyMap())
            }.read(ended.id, endedAt.plusSeconds(86400))
            result.activityEndsAt shouldBe endedAt
            result.weeks.first().endsAt shouldBe endedAt
            result.currentWeekStatus shouldBe GatheringCertificationStatus.NOT_CERTIFIED
            result.countedWeekCount shouldBe 2
            query.read(gathering.id, GatheringWeek(14), gathering.activityEndsAt).status shouldBe
                AdminGatheringCertificationDetailStatus.NOT_CERTIFIED
        }
    }
})
