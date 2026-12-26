package backend.yappplus.config

import backend.yappplus.attendance.application.TeamPhotoStoragePort
import backend.yappplus.attendance.application.WeeklyTeamPhotoFeedPort
import backend.yappplus.attendance.application.WeeklyTeamPhotoFeedService
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock

@Configuration(proxyBeanMethods = false)
internal class WeeklyTeamPhotoFeedConfiguration {
    @Bean
    fun weeklyTeamPhotoFeed(port: WeeklyTeamPhotoFeedPort, storage: TeamPhotoStoragePort, clock: Clock) =
        WeeklyTeamPhotoFeedService(port, storage, clock)
}
