package backend.yappplus.auth.application

/** Validates and commits an Apple account-change notification as one operation. */
fun interface AppleNotificationPort {
    fun process(signedPayload: String)
}

class AppleNotificationInvalidException : RuntimeException("Apple account notification is invalid.")
class AppleNotificationUnavailableException : RuntimeException("Apple account notification validation is unavailable.")
