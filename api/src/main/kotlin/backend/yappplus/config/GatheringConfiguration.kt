package backend.yappplus.config

import backend.yappplus.gathering.application.AllGatheringQueries
import backend.yappplus.impromptu.application.ImpromptuQueries
import backend.yappplus.impromptu.application.ImpromptuQueryPort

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
import backend.yappplus.gathering.application.GatheringPhotoUploadPort
import backend.yappplus.gathering.application.GatheringPostCreatePort
import backend.yappplus.gathering.application.GatheringPostCreation
import backend.yappplus.gathering.application.GatheringPostEditPort
import backend.yappplus.gathering.application.GatheringPostEdits
import backend.yappplus.gathering.application.GatheringThumbnailUrls
import backend.yappplus.gathering.application.GatheringThumbnailUploads
import backend.yappplus.user.application.MemberApprovalAccessService
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock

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
    fun allGatheringQueries(
        gatherings: GatheringQueryPort,
        impromptus: ImpromptuQueryPort,
        impromptuQueries: ImpromptuQueries,
        approval: MemberApprovalAccessService,
    ) = AllGatheringQueries(gatherings, impromptus, impromptuQueries, approval)

    @Bean
    fun gatheringThumbnailUploads(photos: GatheringPhotoUploadPort, clock: Clock) = GatheringThumbnailUploads(photos, clock)

    @Bean
    fun gatheringThumbnailUrls(photos: GatheringPhotoReadPort) = GatheringThumbnailUrls(photos)

    @Bean
    fun gatheringActivityQuery(
        port: GatheringActivityQueryPort,
        approval: MemberApprovalAccessService,
        photos: GatheringPhotoReadPort,
    ) = GatheringActivityQuery(port, approval, photos)

    @Bean
    fun gatheringPostEdits(
        port: GatheringPostEditPort,
        approval: MemberApprovalAccessService,
        photos: GatheringPhotoUploadPort,
        clock: Clock,
    ) = GatheringPostEdits(port, approval, photos, clock)

    @Bean
    fun gatheringPostCreation(
        port: GatheringPostCreatePort,
        approval: MemberApprovalAccessService,
        uploads: GatheringPhotoUploadPort,
        reads: GatheringPhotoReadPort,
        clock: Clock,
    ) = GatheringPostCreation(port, approval, uploads, reads, clock)
}
