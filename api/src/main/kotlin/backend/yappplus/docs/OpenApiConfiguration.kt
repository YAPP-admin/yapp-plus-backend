package backend.yappplus.docs

import io.swagger.v3.oas.annotations.OpenAPIDefinition
import io.swagger.v3.oas.annotations.info.Info
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.context.annotation.Configuration
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType
import io.swagger.v3.oas.annotations.security.SecurityScheme

@Configuration(proxyBeanMethods = false)
@OpenAPIDefinition(
    info = Info(
        title = "YAPP Plus API",
        version = "v1",
        description = "YAPP Plus 클라이언트와 어드민이 사용하는 HTTP API 계약",
    ),
    tags = [
        Tag(
            name = "Authentication",
            description = "Kakao/Apple OIDC 로그인, User 가입과 세션 관리",
        ),
    ],
)
@SecurityScheme(
    name = "userBearerAuth",
    type = SecuritySchemeType.HTTP,
    scheme = "bearer",
    bearerFormat = "opaque access token",
    description = "YAPP Plus authenticated user API access token",
)
@SecurityScheme(
    name = "staffBearerAuth",
    type = SecuritySchemeType.HTTP,
    scheme = "bearer",
    bearerFormat = "opaque staff access token",
    description = "독립 Staff 계정이 /api/admin/**에서 사용하는 access token",
)
class OpenApiConfiguration
