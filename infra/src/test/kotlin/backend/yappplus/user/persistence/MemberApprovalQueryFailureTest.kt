package backend.yappplus.user.persistence

import backend.yappplus.member.application.MemberApprovalQueryUnavailableException
import backend.yappplus.user.MemberReviewStatus
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.data.domain.PageRequest
import java.time.Instant

internal class MemberApprovalQueryFailureTest : FunSpec({
    test("목록과 기존 cursor anchor 저장소 오류를 application 조회 실패로 변환한다") {
        val members = mock(MemberJpaRepository::class.java)
        val adapter = MemberApprovalPersistenceAdapter(
            members,
            mock(MemberReviewHistoryJpaRepository::class.java),
            mock(UserJpaRepository::class.java),
            mock(GenerationJpaRepository::class.java),
            mock(GenerationRosterEntryJpaRepository::class.java),
            mock(MembershipJpaRepository::class.java),
            mock(MembershipStatusHistoryJpaRepository::class.java),
        )
        `when`(members.findPending(
            listOf(MemberReviewStatus.PENDING, MemberReviewStatus.REJECTED), false, Instant.EPOCH, 0L, PageRequest.of(0, 51),
        )).thenThrow(DataAccessResourceFailureException("synthetic failure"))
        `when`(members.findById(7L)).thenThrow(DataAccessResourceFailureException("synthetic failure"))

        shouldThrow<MemberApprovalQueryUnavailableException> { adapter.findPending(50, null, null) }
        shouldThrow<MemberApprovalQueryUnavailableException> { adapter.findCursorAnchor(7L) }
    }
})
