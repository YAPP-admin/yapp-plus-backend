package backend.yappplus.config

import backend.yappplus.gathering.application.DeleteGatheringComment
import backend.yappplus.gathering.application.GatheringCommentDeletePort
import backend.yappplus.user.application.MemberApprovalAccessService
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration(proxyBeanMethods = false)
internal class GatheringCommentDeleteConfiguration {
    @Bean
    fun deleteGatheringComment(comments: GatheringCommentDeletePort, approval: MemberApprovalAccessService) =
        DeleteGatheringComment(comments, approval)
}
