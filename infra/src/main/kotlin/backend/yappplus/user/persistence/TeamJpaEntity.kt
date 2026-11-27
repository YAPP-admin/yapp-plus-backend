package backend.yappplus.user.persistence

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.Version
import java.time.Instant

@Entity
@Table(name = "teams")
internal class TeamJpaEntity(
    @Column(name = "generation_id", nullable = false, updatable = false)
    var generationId: Long,
    @Column(name = "name", nullable = false, columnDefinition = "TEXT")
    var name: String,
    @Column(name = "service_name", columnDefinition = "TEXT")
    var serviceName: String? = null,
    @Column(name = "deleted_at")
    var deletedAt: Instant? = null,
    @Column(name = "created_at", nullable = false, updatable = false)
    var createdAt: Instant = Instant.now(),
    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = createdAt,
    @Version
    @Column(name = "version", nullable = false)
    var version: Long = 0,
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
)
