package backend.yappplus.config

import backend.yappplus.gathering.application.AdminGatheringCertificationDetailPort
import backend.yappplus.gathering.application.AdminGatheringCertificationDetailQuery
import backend.yappplus.gathering.application.GatheringPhotoReadPort
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration(proxyBeanMethods = false)
class AdminGatheringCertificationDetailConfiguration {
    @Bean
    fun adminGatheringCertificationDetailQuery(
        port: AdminGatheringCertificationDetailPort,
        photos: GatheringPhotoReadPort,
    ) = AdminGatheringCertificationDetailQuery(port, photos)
}
