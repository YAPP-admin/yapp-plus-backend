package backend.yappplus.migration

import org.flywaydb.core.Flyway

fun main() {
    val jdbcUrl = requiredEnvironmentVariable("FLYWAY_JDBC_URL")
    val username = requiredEnvironmentVariable("FLYWAY_USERNAME")
    val password = requiredEnvironmentVariable("FLYWAY_PASSWORD")

    Flyway.configure()
        .dataSource(jdbcUrl, username, password)
        .locations("classpath:db/migration")
        .load()
        .migrate()

    println("Flyway migration completed successfully.")
}

private fun requiredEnvironmentVariable(name: String): String =
    requireNotNull(System.getenv(name)?.takeIf(String::isNotBlank)) {
        "Required environment variable is missing: $name"
    }
