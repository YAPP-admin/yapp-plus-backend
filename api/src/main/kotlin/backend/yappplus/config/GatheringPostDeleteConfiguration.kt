package backend.yappplus.config

import backend.yappplus.gathering.application.DeleteGatheringPost
import backend.yappplus.gathering.application.DeleteGatheringPostPort
import backend.yappplus.user.application.MemberApprovalAccessService
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration(proxyBeanMethods = false)
class GatheringPostDeleteConfiguration {
    @Bean
    fun deleteGatheringPost(port: DeleteGatheringPostPort, approval: MemberApprovalAccessService) =
        DeleteGatheringPost(port, approval)
}
