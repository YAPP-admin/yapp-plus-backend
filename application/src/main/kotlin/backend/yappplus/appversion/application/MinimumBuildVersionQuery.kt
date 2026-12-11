package backend.yappplus.appversion.application

import backend.yappplus.appversion.AppPlatform

fun interface MinimumBuildVersionPort {
    fun findMinimumBuild(platform: AppPlatform): Long?
}

class AppVersionPolicyUnavailableException(cause: Throwable? = null) :
    RuntimeException("App version policy is unavailable.", cause)

class MinimumBuildVersionQuery(private val port: MinimumBuildVersionPort) {
    fun get(platform: AppPlatform): Long =
        port.findMinimumBuild(platform) ?: throw AppVersionPolicyUnavailableException()
}
