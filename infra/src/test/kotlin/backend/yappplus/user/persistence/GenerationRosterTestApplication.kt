package backend.yappplus.user.persistence

import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.testcontainers.postgresql.PostgreSQLContainer

@SpringBootConfiguration
@EnableAutoConfiguration
@Import(JdbcGenerationRosterListAdapter::class, JdbcGenerationRosterRegistrationAdapter::class)
internal class GenerationRosterTestApplication {
    @Bean
    @ServiceConnection
    fun postgres(): PostgreSQLContainer = PostgreSQLContainer("postgres:17-alpine")
}
