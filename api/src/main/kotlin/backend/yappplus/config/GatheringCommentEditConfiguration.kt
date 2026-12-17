package backend.yappplus.config

import backend.yappplus.gathering.application.EditGatheringComment
import backend.yappplus.gathering.application.GatheringCommentEditPort
import backend.yappplus.user.application.MemberApprovalAccessService
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration(proxyBeanMethods = false)
internal class GatheringCommentEditConfiguration {
    @Bean
    fun editGatheringComment(comments: GatheringCommentEditPort, approval: MemberApprovalAccessService) =
        EditGatheringComment(comments, approval)
}
