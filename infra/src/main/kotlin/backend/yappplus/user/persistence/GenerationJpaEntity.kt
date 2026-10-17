package backend.yappplus.user.persistence

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.LocalDate

@Entity
@Table(name = "generations")
internal class GenerationJpaEntity(
    @Column(name = "number", nullable = false, unique = true)
    var number: Int,

    @Column(name = "name", nullable = false, length = 50)
    var name: String,

    @Column(name = "activity_started_at", nullable = false)
    var activityStartedAt: LocalDate,

    @Column(name = "activity_ended_at", nullable = false)
    var activityEndedAt: LocalDate,

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
)
