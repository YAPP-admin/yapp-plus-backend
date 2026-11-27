package backend.yappplus.user

@JvmInline
value class UserId(val value: Long) {
    init {
        require(value > 0) { "User id must be positive." }
    }
}

data class User(
    val id: UserId? = null,
    val name: String,
    val phoneNumber: PhoneNumber,
    val oidcProvider: OidcProvider,
    val oidcSubject: OidcSubject,
    val oidcEmail: OidcEmail?,
) {
    init {
        UserName(name)
    }
}

@JvmInline
value class UserName(val value: String) {
    init {
        require(value.isNotBlank()) { "User name must not be blank." }
        require(value.length <= MAX_LENGTH) { "User name must be $MAX_LENGTH characters or fewer." }
    }

    companion object {
        const val MAX_LENGTH = 100
    }
}

enum class OidcProvider {
    KAKAO,
    APPLE,
    GOOGLE,
}

@JvmInline
value class OidcSubject(val value: String) {
    init {
        require(value.isNotBlank()) { "OIDC subject must not be blank." }
        require(value.length <= MAX_LENGTH) { "OIDC subject must be $MAX_LENGTH characters or fewer." }
    }

    private companion object {
        const val MAX_LENGTH = 255
    }
}

@JvmInline
value class OidcEmail(val value: String) {
    init {
        require(value.length <= MAX_LENGTH) { "OIDC email must be $MAX_LENGTH characters or fewer." }
        require(EMAIL_PATTERN.matches(value)) { "OIDC email must be a valid email address." }
    }

    private companion object {
        const val MAX_LENGTH = 320
        val EMAIL_PATTERN = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")
    }
}

@JvmInline
value class PhoneNumber(val value: String) {
    init {
        require(E164_PATTERN.matches(value)) { "Phone number must use E.164 format." }
    }

    private companion object {
        val E164_PATTERN = Regex("^\\+[1-9]\\d{7,14}$")
    }
}
