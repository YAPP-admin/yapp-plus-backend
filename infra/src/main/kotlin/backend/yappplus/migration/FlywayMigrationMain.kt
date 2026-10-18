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

    executeFlywayOperation(flyway, operation)

    println("Flyway ${operation.name.lowercase()} completed successfully.")
}

internal fun executeFlywayOperation(flyway: Flyway, operation: FlywayOperation) {
    when (operation) {
        FlywayOperation.CHECK -> {
            flyway.validate()
            requireNoPendingMigrations(flyway)
        }
        FlywayOperation.MIGRATE -> {
            flyway.migrate()
            flyway.validate()
            requireNoPendingMigrations(flyway)
        }
    }
}

internal enum class FlywayOperation {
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
