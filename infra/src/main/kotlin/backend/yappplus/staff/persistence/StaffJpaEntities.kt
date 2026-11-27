package backend.yappplus.staff.persistence

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "staff_sessions")
internal class StaffSessionJpaEntity(
    @Id
    @Column(name = "session_id", nullable = false, updatable = false)
    val sessionId: UUID,

    @Column(name = "staff_id", nullable = false, updatable = false)
    val staffId: Long,

    @Column(name = "access_token_hash", nullable = false, unique = true, updatable = false, length = 64)
    val accessTokenHash: String,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,
)
