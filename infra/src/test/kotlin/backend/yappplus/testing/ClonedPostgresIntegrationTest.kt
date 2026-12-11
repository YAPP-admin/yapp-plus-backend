package backend.yappplus.testing

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.sql.DriverManager

class ClonedPostgresIntegrationTest : FunSpec({
    test("복제한 DB는 같은 Flyway 이력을 가지며 다른 DB의 fixture를 볼 수 없다") {
        val first = MigratedPostgresTestInstance.newDatabase()
        val second = MigratedPostgresTestInstance.newDatabase()
        (first.url == second.url) shouldBe false

        val appliedMigrations = "SELECT COUNT(*) FROM flyway_schema_history WHERE success"
        val appliedCount = DriverManager.getConnection(first.url, first.username, first.password).use { connection ->
            connection.createStatement().use { statement ->
                statement.execute("CREATE TABLE clone_isolation_probe (id INTEGER PRIMARY KEY)")
                statement.execute("INSERT INTO clone_isolation_probe VALUES (1)")
                statement.executeQuery(appliedMigrations).use { rows ->
                    rows.next()
                    rows.getInt(1)
                }
            }
        }
        (appliedCount > 0) shouldBe true

        DriverManager.getConnection(second.url, second.username, second.password).use { connection ->
            connection.createStatement().use { statement ->
                statement.executeQuery(appliedMigrations).use { rows ->
                    rows.next()
                    rows.getInt(1) shouldBe appliedCount
                }
                statement.executeQuery("SELECT to_regclass('public.clone_isolation_probe')").use { rows ->
                    rows.next()
                    rows.getString(1) shouldBe null
                }
            }
        }
    }
})
