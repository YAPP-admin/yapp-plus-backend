package backend.yappplus.migration

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.flywaydb.core.Flyway
import org.flywaydb.core.api.MigrationVersion
import org.testcontainers.postgresql.PostgreSQLContainer

internal class FlywayMigrationMainIntegrationTest : FunSpec({
    val postgres = PostgreSQLContainer("postgres:17-alpine")

    beforeSpec {
        postgres.start()
    }

    afterSpec {
        postgres.stop()
    }

    test("MIGRATE 작업은 V5 데이터베이스의 pending migration을 V24까지 적용하고 검증한다") {
        Flyway.configure()
            .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
            .locations("classpath:db/migration")
            .target(MigrationVersion.fromVersion("5"))
            .load()
            .migrate()

        val flyway = Flyway.configure()
            .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
            .locations("classpath:db/migration")
            .load()

        executeFlywayOperation(flyway, FlywayOperation.MIGRATE)

        flyway.info().current()?.version?.version shouldBe "24"
        flyway.info().pending().size shouldBe 0
    }
})
