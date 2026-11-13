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
import java.math.BigDecimal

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

    @Column(name = "location_name", length = 200)
    var locationName: String?,

    @Column(name = "location_url", length = 2_048)
    var locationUrl: String? = null,

    @Column(name = "location_road_address", length = 255)
    var locationRoadAddress: String? = null,

    @Column(name = "location_latitude", precision = 10, scale = 7)
    var locationLatitude: BigDecimal? = null,

    @Column(name = "location_longitude", precision = 11, scale = 7)
    var locationLongitude: BigDecimal? = null,

    @Column(name = "location_detail_address", length = 255)
    var locationDetailAddress: String? = null,

    @Column(name = "deleted_at")
    var deletedAt: Instant? = null,

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
)
