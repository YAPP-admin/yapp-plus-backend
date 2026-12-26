package backend.yappplus.migration

import org.flywaydb.core.Flyway
import org.flywaydb.core.api.MigrationState
import org.flywaydb.core.api.MigrationVersion
import java.sql.Connection

private const val DEV_CASCADE_SCRIPT = "R__dev_test_user_personal_cascade.devsql"
private const val DEV_CASCADE_RESOURCE = "db/migration/$DEV_CASCADE_SCRIPT"
private const val DEV_CASCADE_FLAG = "FLYWAY_DEV_PERSONAL_CASCADE_ENABLED"

fun main() {
    val jdbcUrl = requiredEnvironmentVariable("FLYWAY_JDBC_URL")
    val username = requiredEnvironmentVariable("FLYWAY_USERNAME")
    val password = requiredEnvironmentVariable("FLYWAY_PASSWORD")
    val operation = FlywayOperation.valueOf(requiredEnvironmentVariable("FLYWAY_OPERATION").uppercase())
    val devCascade = devCascadeEnabled(System.getenv("ENVIRONMENT"), System.getenv(DEV_CASCADE_FLAG))
    val operatingHistory = System.getenv("FLYWAY_OPERATING_HISTORY") == "true"
    if (operatingHistory) {
        require(!devCascade && System.getenv("ENVIRONMENT") == "prod" &&
            System.getenv("GITHUB_REF") == "refs/heads/main" &&
            System.getenv("GITHUB_EVENT_NAME") == "workflow_dispatch" &&
            username.endsWith(".qujrioktbgiboetdhyui")
        ) { "The operating history mode requires a manual main release targeting the live database." }
    }
    val recoverDevV62 = System.getenv("FLYWAY_RECOVER_DEV_V62") == "true"
    if (recoverDevV62) {
        require(devCascade && !operatingHistory && operation == FlywayOperation.MIGRATE &&
            System.getenv("GITHUB_REF") == "refs/heads/dev" &&
            System.getenv("GITHUB_EVENT_NAME") == "workflow_dispatch"
        ) { "V62 recovery requires a manual development migration deployment." }
    }
    val standardFlyway = configuredMigrationFlyway(jdbcUrl, username, password, devCascade, operatingHistory)
    val flyway = if (recoverDevV62) {
        verifyDevV62State(standardFlyway, afterRecovery = false)
        configuredMigrationFlyway(jdbcUrl, username, password, devCascade, devV62OutOfOrder = true)
    } else {
        standardFlyway
    }

    executeFlywayOperation(flyway, operation)
    if (recoverDevV62) {
        executeFlywayOperation(standardFlyway, FlywayOperation.CHECK)
        verifyDevV62State(standardFlyway, afterRecovery = true)
    }
    if (devCascade) {
        flyway.configuration.dataSource.connection.use(::verifyDevCascadeActions)
    }

    println("Flyway ${operation.name.lowercase()} completed successfully.")
}

internal fun configuredMigrationFlyway(
    jdbcUrl: String,
    username: String,
    password: String,
    devCascade: Boolean,
    operatingHistory: Boolean = false,
    devV62OutOfOrder: Boolean = false,
): Flyway {
    val flyway = Flyway.configure()
        .dataSource(jdbcUrl, username, password)
        .locations("classpath:db/migration")
        .sqlMigrationSuffixes(*(if (devCascade || operatingHistory) arrayOf(".sql", ".devsql") else arrayOf(".sql")))
        .group(operatingHistory || devV62OutOfOrder)
        .outOfOrder(devV62OutOfOrder)
        .load()

    if (devCascade) {
        check(Thread.currentThread().contextClassLoader.getResource(DEV_CASCADE_RESOURCE) != null) {
            "Dev personal cascade migration resource is missing."
        }
        val devScripts = flyway.info().all().mapNotNull { it.script }.filter { it.endsWith(".devsql") }
        check(devScripts == listOf(DEV_CASCADE_SCRIPT)) {
            "Unexpected dev-only migration scripts."
        }
    }
    if (operatingHistory) {
        val historical = flyway.info().all().filter { it.script?.endsWith(".devsql") == true }
        check(historical.size == 1 && historical.single().let {
            it.script == DEV_CASCADE_SCRIPT && it.state == MigrationState.SUCCESS && it.checksum == 1336557268
        }) { "The operating database must already contain the unchanged historical repeatable migration." }
    }
    return flyway
}

internal fun verifyDevV62State(flyway: Flyway, afterRecovery: Boolean) {
    val info = flyway.info()
    val states = info.all().filter { it.version?.version in setOf("62", "63", "64") }
        .associate { it.version.version to it.state }
    val schemaVersion = info.current()?.version
    flyway.configuration.dataSource.connection.use { connection ->
        connection.isReadOnly = true
        connection.createStatement().use { statement ->
            statement.executeQuery(
                """
                SELECT to_regclass('public.gathering_target_generations') IS NOT NULL,
                       to_regclass('public.gathering_target_member_categories') IS NOT NULL
                """.trimIndent(),
            ).use { rows ->
                check(rows.next())
                val tables = listOf(rows.getBoolean(1), rows.getBoolean(2))
                val stage = if (afterRecovery) "after" else "before"
                println("Development Flyway $stage V62 recovery: current=$schemaVersion, states=$states, " +
                    "target table existence (V62, V64)=$tables.")
                if (afterRecovery) {
                    check(states["62"] == MigrationState.OUT_OF_ORDER && states["63"] == MigrationState.SUCCESS &&
                        states["64"] == MigrationState.SUCCESS && schemaVersion != null &&
                        schemaVersion >= MigrationVersion.fromVersion("64") && tables.all { it }
                    ) { "V62/V64 recovery did not produce the expected development schema." }
                } else {
                    check(states["62"] == MigrationState.IGNORED && states["63"] == MigrationState.SUCCESS &&
                        states["64"] == MigrationState.PENDING && schemaVersion == MigrationVersion.fromVersion("63") && tables.none { it } &&
                        info.all().filter { it.version != null && it.state == MigrationState.IGNORED }
                            .all { it.version.version == "62" }
                    ) { "Development schema differs from the expected V63 state with only V62 missing out of order." }
                }
            }
        }
    }
}

internal fun devCascadeEnabled(environment: String?, flag: String?): Boolean {
    require(flag == null || flag == "true" || flag == "false") {
        "$DEV_CASCADE_FLAG must be true or false."
    }
    if (flag == "true") {
        require(environment == "dev") { "Dev personal cascade is available only in the dev environment." }
    }
    return flag == "true"
}

internal fun verifyDevCascadeActions(connection: Connection) {
    check(expectedDevPersonalFks.size == 36 && expectedDevProtectedFks.size == 13)
    val expected = expectedDevPersonalFks + expectedDevProtectedFks
    check(expected.map { it.childTable to it.name }.toSet().size == 49)
    connection.createStatement().use { it.execute("SET search_path TO public, pg_catalog") }
    connection.prepareStatement(
        """
        SELECT c.contype, c.confdeltype::text, c.convalidated, c.condeferrable,
               c.condeferred, c.confmatchtype::text, c.confupdtype::text,
               pg_get_constraintdef(c.oid)
          FROM pg_constraint c
         WHERE c.conrelid = to_regclass(format('public.%I', ?))
           AND c.conname = ?
        """.trimIndent(),
    ).use { statement ->
        for (fk in expected) {
            statement.setString(1, fk.childTable)
            statement.setString(2, fk.name)
            statement.executeQuery().use { result ->
                check(result.next()) { "Missing dev FK: ${fk.childTable}.${fk.name}" }
                check(result.getString(1) == "f" && result.getString(2) == fk.deleteAction &&
                    result.getBoolean(3) && !result.getBoolean(4) && !result.getBoolean(5) &&
                    result.getString(6) == "s" && result.getString(7) == "a" &&
                    result.getString(8) == fk.definition && !result.next()) {
                    "Unexpected dev FK definition: ${fk.childTable}.${fk.name}"
                }
            }
        }
    }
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
