package backend.yappplus.post

import backend.yappplus.post.application.AdminPostService
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

@EnableScheduling
@Component
@ConditionalOnBean(AdminPostService::class)
internal class PostImageCleanupScheduler(private val service: AdminPostService) {
    @Scheduled(cron = "\${yappplus.post.image-cleanup-cron:0 20 * * * *}")
    fun cleanup() {
        service.cleanupImages()
    }
}
