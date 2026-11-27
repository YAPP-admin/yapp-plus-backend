package backend.yappplus.staff.persistence

import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

internal interface StaffSessionJpaRepository : JpaRepository<StaffSessionJpaEntity, UUID> {
    fun findByAccessTokenHash(accessTokenHash: String): StaffSessionJpaEntity?
    fun deleteByAccessTokenHash(accessTokenHash: String): Long
}
