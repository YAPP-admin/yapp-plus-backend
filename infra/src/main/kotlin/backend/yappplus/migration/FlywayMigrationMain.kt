package backend.yappplus.migration

import org.flywaydb.core.Flyway

fun main() {
    val jdbcUrl = requiredEnvironmentVariable("FLYWAY_JDBC_URL")
    val username = requiredEnvironmentVariable("FLYWAY_USERNAME")
    val password = requiredEnvironmentVariable("FLYWAY_PASSWORD")
    val operation = FlywayOperation.valueOf(requiredEnvironmentVariable("FLYWAY_OPERATION").uppercase())

    val flyway = Flyway.configure()
        .dataSource(jdbcUrl, username, password)
        .locations("classpath:db/migration")
        .load()

    flyway.validate()

    when (operation) {
        FlywayOperation.CHECK -> requireNoPendingMigrations(flyway)
        FlywayOperation.MIGRATE -> {
            flyway.migrate()
            flyway.validate()
            requireNoPendingMigrations(flyway)
        }
    }

    println("Flyway ${operation.name.lowercase()} completed successfully.")
}

private enum class FlywayOperation {
    CHECK,
    MIGRATE,
}

private fun requireNoPendingMigrations(flyway: Flyway) {
    val pendingCount = flyway.info().pending().size
    check(pendingCount == 0) {
        "Pending Flyway migrations detected: $pendingCount. Run the explicitly approved migration deployment."
    }
}

private fun requiredEnvironmentVariable(name: String): String =
    requireNotNull(System.getenv(name)?.takeIf(String::isNotBlank)) {
        "Required environment variable is missing: $name"
    }
