package backend.yappplus.config

import backend.yappplus.gathering.application.GatheringPostLikePort
import backend.yappplus.gathering.application.GatheringPostLikes
import backend.yappplus.user.application.MemberApprovalAccessService
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration(proxyBeanMethods = false)
internal class GatheringPostLikeConfiguration {
    @Bean
    fun gatheringPostLikes(port: GatheringPostLikePort, approval: MemberApprovalAccessService) =
        GatheringPostLikes(port, approval)
}
