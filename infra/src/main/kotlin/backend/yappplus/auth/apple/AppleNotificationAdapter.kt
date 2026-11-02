package backend.yappplus.auth.apple

import backend.yappplus.auth.application.AppleNotificationInvalidException
import backend.yappplus.auth.application.AppleNotificationPort
import backend.yappplus.auth.application.AppleNotificationUnavailableException

internal class AppleNotificationAdapter(
    private val verifier: AppleNotificationVerifier,
    private val events: AppleAccountEventPersistence,
) : AppleNotificationPort {
    override fun process(signedPayload: String) {
        val event = try { verifier.verify(signedPayload) }
            catch (_: InvalidAppleNotificationException) { throw AppleNotificationInvalidException() }
            catch (_: ApplePublicKeysUnavailableException) { throw AppleNotificationUnavailableException() }
        events.process(event)
    }
}
