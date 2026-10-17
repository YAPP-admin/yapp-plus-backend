package backend.yappplus.user.persistence

import backend.yappplus.user.MemberReviewStatus
import backend.yappplus.user.CohortRosterEntryStatus
import org.springframework.data.domain.PageRequest
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import jakarta.persistence.LockModeType

internal interface MemberJpaRepository : JpaRepository<MemberJpaEntity, Long> {
    fun findByUser_Id(userId: Long): MemberJpaEntity?

    fun findByReviewStatusOrderByCreatedAtAscIdAsc(
        status: MemberReviewStatus,
        pageable: PageRequest,
    ): List<MemberJpaEntity>

    @Query(
        "select member from MemberJpaEntity member " +
            "where member.reviewStatus = :status and (:cursor is null or member.id > :cursor) " +
            "order by member.createdAt asc, member.id asc",
    )
    fun findPending(
        @Param("status") status: MemberReviewStatus,
        @Param("cursor") cursor: Long?,
        pageable: org.springframework.data.domain.Pageable,
    ): List<MemberJpaEntity>

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select member from MemberJpaEntity member where member.id = :id")
    fun findForUpdate(@Param("id") id: Long): MemberJpaEntity?
}

internal interface MemberReviewHistoryJpaRepository : JpaRepository<MemberReviewHistoryJpaEntity, Long>

internal interface CohortRosterEntryJpaRepository : JpaRepository<CohortRosterEntryJpaEntity, Long> {
    fun findByCohortIdAndNameAndPhoneNumberAndStatus(
        cohortId: Long,
        name: String,
        phoneNumber: String,
        status: CohortRosterEntryStatus,
    ): List<CohortRosterEntryJpaEntity>

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select entry from CohortRosterEntryJpaEntity entry where entry.id = :id")
    fun findForUpdate(@Param("id") id: Long): CohortRosterEntryJpaEntity?
}

internal interface CohortJpaRepository : JpaRepository<CohortJpaEntity, Long>

internal interface UserJpaRepository : JpaRepository<UserJpaEntity, Long> {
    fun findByPhoneNumber(phoneNumber: String): UserJpaEntity?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select user from UserJpaEntity user where user.id = :id")
    fun findForUpdate(@Param("id") id: Long): UserJpaEntity?
}

internal interface MembershipJpaRepository : JpaRepository<MembershipJpaEntity, Long> {
    fun findByMember_IdAndCohort_Id(memberId: Long, cohortId: Long): MembershipJpaEntity?

    fun findByUser_IdAndCohort_Id(userId: Long, cohortId: Long): MembershipJpaEntity?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select membership from MembershipJpaEntity membership where membership.user.id = :userId and membership.cohort.id = :cohortId")
    fun findByUser_IdAndCohort_IdForUpdate(
        @Param("userId") userId: Long,
        @Param("cohortId") cohortId: Long,
    ): MembershipJpaEntity?

    fun findByMember_Id(memberId: Long): List<MembershipJpaEntity>
}
