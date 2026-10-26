package backend.yappplus.user.persistence

import backend.yappplus.user.OidcProvider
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
@Table(name = "users")
internal class UserJpaEntity(
    @Column(name = "name", length = 100)
    var name: String?,

    @Column(name = "phone_number", length = 20)
    var phoneNumber: String?,

    @Enumerated(EnumType.STRING)
    @Column(name = "oidc_provider", nullable = false, length = 20)
    var oidcProvider: OidcProvider,

    @Column(name = "oidc_subject", length = 255)
    var oidcSubject: String?,

    @Column(name = "oidc_email", length = 320)
    var oidcEmail: String? = null,

    @Column(name = "deleted_at")
    var deletedAt: Instant? = null,

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
)
