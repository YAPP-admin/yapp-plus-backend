package backend.yappplus.post.storage

import backend.yappplus.post.application.PostImageKeyGenerator
import org.springframework.stereotype.Component
import java.util.UUID

@Component
internal class UuidPostImageKeyGenerator : PostImageKeyGenerator {
    override fun generate(generationId: Long, originalFilename: String): String {
        val extension = originalFilename.substringAfterLast('.', "").lowercase().takeIf { it in setOf("jpg", "jpeg", "png") }
            ?: throw IllegalArgumentException("Image filename must use a JPG, JPEG, or PNG extension.")
        return "posts/$generationId/${UUID.randomUUID()}.$extension"
    }
}
