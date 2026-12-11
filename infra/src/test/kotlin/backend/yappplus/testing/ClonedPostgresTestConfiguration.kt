package backend.yappplus.testing

import org.flywaydb.core.Flyway
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.test.context.DynamicPropertyRegistrar
import org.testcontainers.postgresql.PostgreSQLContainer
import java.sql.DriverManager
import java.util.concurrent.atomic.AtomicInteger

@TestConfiguration(proxyBeanMethods = false)
internal class ClonedPostgresTestConfiguration {
    @Bean
    fun clonedPostgresProperties(): DynamicPropertyRegistrar {
        val database = MigratedPostgresTestInstance.newDatabase()
        return DynamicPropertyRegistrar { properties ->
            properties.add("spring.datasource.url") { database.url }
            properties.add("spring.datasource.username") { database.username }
            properties.add("spring.datasource.password") { database.password }
            properties.add("spring.datasource.hikari.minimum-idle") { 0 }
            properties.add("spring.flyway.url") { database.url }
            properties.add("spring.flyway.user") { database.username }
            properties.add("spring.flyway.password") { database.password }
        }
    }
}

internal object MigratedPostgresTestInstance {
    private const val TEMPLATE_DATABASE = "yapp_migrated_test_template"
    private val nextDatabaseId = AtomicInteger()

    // Owned by the test JVM; Testcontainers removes it after all contexts finish.
    private val postgres by lazy {
        PostgreSQLContainer("postgres:17-alpine").withDatabaseName(TEMPLATE_DATABASE).apply {
            start()
            Flyway.configure()
                .dataSource(jdbcUrl, username, password)
                .locations("classpath:db/migration")
                .load()
                .migrate()
            DriverManager.getConnection(jdbcUrl.replace("/$TEMPLATE_DATABASE", "/postgres"), username, password).use { connection ->
                connection.createStatement().use { statement ->
                    statement.execute("ALTER DATABASE $TEMPLATE_DATABASE ALLOW_CONNECTIONS false")
                }
            }
        }
    }

    fun newDatabase(): TestDatabase {
        val server = postgres
        val database = "yapp_test_${nextDatabaseId.incrementAndGet()}"
        val adminUrl = server.jdbcUrl.replace("/$TEMPLATE_DATABASE", "/postgres")
        DriverManager.getConnection(adminUrl, server.username, server.password).use { connection ->
            connection.createStatement().use { statement ->
                statement.execute("CREATE DATABASE $database TEMPLATE $TEMPLATE_DATABASE")
            }
        }
        return TestDatabase(server.jdbcUrl.replace("/$TEMPLATE_DATABASE", "/$database"), server.username, server.password)
    }
}

internal class TestDatabase(val url: String, val username: String, val password: String)
