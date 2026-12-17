package backend.yappplus.config

import backend.yappplus.gathering.application.GatheringQueries
import backend.yappplus.gathering.application.GatheringQueryPort
import backend.yappplus.user.application.MemberApprovalAccessService
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration(proxyBeanMethods = false)
class GatheringConfiguration {
    @Bean
    fun gatheringQueries(port: GatheringQueryPort, approval: MemberApprovalAccessService): GatheringQueries =
        GatheringQueries(port, approval)
}
