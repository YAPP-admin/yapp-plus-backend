package backend.yappplus.appversion.persistence

import backend.yappplus.appversion.AppPlatform
import backend.yappplus.appversion.application.AppVersionPolicyUnavailableException
import backend.yappplus.appversion.application.MinimumBuildVersionPort
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository

@Repository
internal class JdbcMinimumBuildVersionAdapter(private val jdbc: JdbcTemplate) : MinimumBuildVersionPort {
    override fun findMinimumBuild(platform: AppPlatform): Long? = try {
        jdbc.queryForList(
            "SELECT minimum_build_version FROM app_version_policies WHERE platform = ?",
            Long::class.javaObjectType,
            platform.key,
        ).singleOrNull()
    } catch (exception: DataAccessException) {
        throw AppVersionPolicyUnavailableException(exception)
    }
}
