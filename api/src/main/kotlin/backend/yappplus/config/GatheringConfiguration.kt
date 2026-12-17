package backend.yappplus.config

import backend.yappplus.gathering.application.AdminGatheringList
import backend.yappplus.gathering.application.AdminGatheringListPort
import backend.yappplus.gathering.application.CreateGatheringComment
import backend.yappplus.gathering.application.GatheringActivityQuery
import backend.yappplus.gathering.application.GatheringActivityQueryPort
import backend.yappplus.gathering.application.GatheringCommentCreatePort
import backend.yappplus.gathering.application.GatheringCommentQuery
import backend.yappplus.gathering.application.GatheringCommentQueryPort
import backend.yappplus.gathering.application.GatheringPhotoReadPort
import backend.yappplus.gathering.application.GatheringQueries
import backend.yappplus.gathering.application.GatheringQueryPort
import backend.yappplus.user.application.MemberApprovalAccessService
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration(proxyBeanMethods = false)
class GatheringConfiguration {
    @Bean
    fun adminGatheringList(port: AdminGatheringListPort) = AdminGatheringList(port)

    @Bean
    fun createGatheringComment(port: GatheringCommentCreatePort, approval: MemberApprovalAccessService) =
        CreateGatheringComment(port, approval)

    @Bean
    fun gatheringCommentQuery(port: GatheringCommentQueryPort, approval: MemberApprovalAccessService) =
        GatheringCommentQuery(port, approval)

    @Bean
    fun gatheringQueries(port: GatheringQueryPort, approval: MemberApprovalAccessService): GatheringQueries =
        GatheringQueries(port, approval)

    @Bean
    fun gatheringActivityQuery(
        port: GatheringActivityQueryPort,
        approval: MemberApprovalAccessService,
        photos: GatheringPhotoReadPort,
    ) = GatheringActivityQuery(port, approval, photos)
}
