package backend.yappplus.gathering.application

import backend.yappplus.impromptu.application.ImpromptuCard
import backend.yappplus.impromptu.application.ImpromptuQueries
import backend.yappplus.impromptu.application.ImpromptuQueryPort
import backend.yappplus.user.UserId
import backend.yappplus.user.application.MemberApprovalAccessService
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

enum class GatheringListKind { GATHERING, IMPROMPTU }

data class GatheringDateKey(val date: LocalDate, val kind: GatheringListKind, val id: Long)

sealed interface AllGatheringCard {
    data class Gathering(val summary: GatheringSummary) : AllGatheringCard
    data class Impromptu(val card: ImpromptuCard) : AllGatheringCard
}

data class AllGatheringPage(val items: List<AllGatheringCard>, val next: GatheringDateKey?)

class AllGatheringQueries(
    private val gatherings: GatheringQueryPort,
    private val impromptus: ImpromptuQueryPort,
    private val impromptuQueries: ImpromptuQueries,
    private val approval: MemberApprovalAccessService,
) {
    fun list(user: UserId, now: Instant, asOf: Instant, after: GatheringDateKey?): AllGatheringPage {
        approval.requireApproved(user)
        val gatheringRows = gatherings.listByDate(asOf, after, PAGE_SIZE + 1).map { summary ->
            val date = summary.gathering.definition.recruitmentClosesAt.atZone(SEOUL).toLocalDate()
            Candidate(GatheringDateKey(date, GatheringListKind.GATHERING, summary.gathering.id)) {
                AllGatheringCard.Gathering(summary)
            }
        }
        val impromptuRows = impromptus.listByDate(now.atZone(SEOUL).toLocalDate(), asOf, after, PAGE_SIZE + 1).map { row ->
            Candidate(GatheringDateKey(row.key.startsDate, GatheringListKind.IMPROMPTU, row.key.id)) {
                AllGatheringCard.Impromptu(impromptuQueries.toCard(row))
            }
        }
        val candidates = (gatheringRows + impromptuRows).sortedWith(
            compareByDescending<Candidate> { it.key.date }.thenBy { it.key.kind }.thenBy { it.key.id },
        )
        val page = candidates.take(PAGE_SIZE)
        return AllGatheringPage(page.map { it.toCard() }, if (candidates.size > PAGE_SIZE) page.last().key else null)
    }

    private data class Candidate(val key: GatheringDateKey, val toCard: () -> AllGatheringCard)

    private companion object {
        const val PAGE_SIZE = 20
        val SEOUL: ZoneId = ZoneId.of("Asia/Seoul")
    }
}
