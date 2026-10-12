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
import jakarta.persistence.UniqueConstraint

@Entity
@Table(
    name = "users",
    uniqueConstraints = [
        UniqueConstraint(
            name = "uk_users_oidc_provider_subject",
            columnNames = ["oidc_provider", "oidc_subject"],
        ),
    ],
)
internal class UserJpaEntity(
    @Column(name = "name", nullable = false, length = 100)
    var name: String,

    @Column(name = "phone_number", nullable = false, unique = true, length = 20)
    var phoneNumber: String,

    @Enumerated(EnumType.STRING)
    @Column(name = "oidc_provider", nullable = false, length = 20)
    var oidcProvider: OidcProvider,

    @Column(name = "oidc_subject", nullable = false, length = 255)
    var oidcSubject: String,

    @Column(name = "oidc_email", length = 320)
    var oidcEmail: String? = null,

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
)
