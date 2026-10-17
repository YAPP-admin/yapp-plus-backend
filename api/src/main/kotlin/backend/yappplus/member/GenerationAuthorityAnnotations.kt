package backend.yappplus.member

import backend.yappplus.user.GenerationAuthorityCode

@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class RequiresGenerationAuthority(
    val authority: GenerationAuthorityCode,
    val targetGenerationVariable: String = "generationId",
)

@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class RequiresGlobalAuthority(
    val authority: GenerationAuthorityCode,
)
