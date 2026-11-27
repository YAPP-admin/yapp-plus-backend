package backend.yappplus.user.persistence

import backend.yappplus.user.MemberReviewStatus
import backend.yappplus.user.GenerationRosterEntryStatus
import org.springframework.data.domain.PageRequest
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import jakarta.persistence.LockModeType

internal interface MemberJpaRepository : JpaRepository<MemberJpaEntity, Long> {
    @Query("select member.user.id from MemberJpaEntity member where member.id = :id")
    fun findUserId(@Param("id") id: Long): Long?
    fun findByUser_Id(userId: Long): MemberJpaEntity?

    fun findByReviewStatusOrderByCreatedAtAscIdAsc(
        status: MemberReviewStatus,
        pageable: PageRequest,
    ): List<MemberJpaEntity>

    @Query(
        "select member from MemberJpaEntity member join fetch member.user " +
            "where member.reviewStatus in :statuses and member.user.deletedAt is null " +
            "and (:hasCursor = false or member.createdAt > :cursorCreatedAt " +
            "or (member.createdAt = :cursorCreatedAt and member.id > :cursorId)) " +
            "order by member.createdAt asc, member.id asc",
    )
    fun findPending(
        @Param("statuses") statuses: Collection<MemberReviewStatus>,
        @Param("hasCursor") hasCursor: Boolean,
        @Param("cursorCreatedAt") cursorCreatedAt: java.time.Instant,
        @Param("cursorId") cursorId: Long,
        pageable: org.springframework.data.domain.Pageable,
    ): List<MemberJpaEntity>

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select member from MemberJpaEntity member where member.id = :id")
    fun findForUpdate(@Param("id") id: Long): MemberJpaEntity?
}

internal interface MemberReviewHistoryJpaRepository : JpaRepository<MemberReviewHistoryJpaEntity, Long>

internal interface MembershipStatusHistoryJpaRepository : JpaRepository<MembershipStatusHistoryJpaEntity, Long>

internal interface GenerationRosterEntryJpaRepository : JpaRepository<GenerationRosterEntryJpaEntity, Long> {
    fun findByGenerationIdAndNameAndPhoneNumberAndStatus(
        generationId: Long,
        name: String,
        phoneNumber: String,
        status: GenerationRosterEntryStatus,
    ): List<GenerationRosterEntryJpaEntity>

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select entry from GenerationRosterEntryJpaEntity entry where entry.generationId = :generationId and entry.phoneNumber = :phoneNumber and entry.status = :status")
    fun findMatchingPhoneForUpdate(
        @Param("generationId") generationId: Long,
        @Param("phoneNumber") phoneNumber: String,
        @Param("status") status: GenerationRosterEntryStatus,
    ): GenerationRosterEntryJpaEntity?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select entry from GenerationRosterEntryJpaEntity entry where entry.id = :id")
    fun findForUpdate(@Param("id") id: Long): GenerationRosterEntryJpaEntity?
}

internal interface GenerationJpaRepository : JpaRepository<GenerationJpaEntity, Long>

internal interface UserJpaRepository : JpaRepository<UserJpaEntity, Long> {
    fun findByPhoneNumber(phoneNumber: String): UserJpaEntity?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select user from UserJpaEntity user where user.id = :id")
    fun findForUpdate(@Param("id") id: Long): UserJpaEntity?
}

internal interface MembershipJpaRepository : JpaRepository<MembershipJpaEntity, Long> {
    fun findByMember_IdAndGeneration_Id(memberId: Long, generationId: Long): MembershipJpaEntity?

    fun findByUser_IdAndGeneration_Id(userId: Long, generationId: Long): MembershipJpaEntity?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select membership from MembershipJpaEntity membership where membership.user.id = :userId and membership.generation.id = :generationId")
    fun findByUser_IdAndGeneration_IdForUpdate(
        @Param("userId") userId: Long,
        @Param("generationId") generationId: Long,
    ): MembershipJpaEntity?

    fun findByMember_IdOrderByGeneration_IdAsc(memberId: Long): List<MembershipJpaEntity>
}
