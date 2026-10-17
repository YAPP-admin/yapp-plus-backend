package backend.yappplus.session.persistence

import backend.yappplus.session.SessionType
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant

@Entity
@Table(name = "sessions")
internal class SessionJpaEntity(
    @Column(name = "generation_id", nullable = false, updatable = false)
    var generationId: Long,

    @Column(name = "name", nullable = false, length = 100)
    var name: String,

    @Enumerated(EnumType.STRING)
    @Column(name = "session_type", nullable = false, length = 20)
    var sessionType: SessionType,

    @Column(name = "starts_at", nullable = false)
    var startsAt: Instant,

    @Column(name = "ends_at", nullable = false)
    var endsAt: Instant,

    @Column(name = "location_name", nullable = false, length = 200)
    var locationName: String,

    @Column(name = "location_url", length = 2_048)
    var locationUrl: String? = null,

    @Column(name = "deleted_at")
    var deletedAt: Instant? = null,

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
)
