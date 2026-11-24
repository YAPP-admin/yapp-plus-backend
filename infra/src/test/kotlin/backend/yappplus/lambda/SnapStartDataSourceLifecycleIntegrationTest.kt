package backend.yappplus.lambda

import com.zaxxer.hikari.HikariDataSource
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.FunSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.jdbc.HikariCheckpointRestoreLifecycle
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Bean
import org.testcontainers.postgresql.PostgreSQLContainer
import javax.sql.DataSource

@SpringBootTest(classes = [SnapStartDataSourceTestApplication::class], properties = [
    "spring.autoconfigure.exclude=org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration,org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration,org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration",
    "spring.datasource.hikari.minimum-idle=0",
    "spring.datasource.hikari.maximum-pool-size=1",
    "spring.datasource.hikari.allow-pool-suspension=true",
])
@ApplyExtension(SpringExtension::class)
internal class SnapStartDataSourceLifecycleIntegrationTest @Autowired constructor(
    private val dataSource: DataSource,
    private val context: ConfigurableApplicationContext,
) : FunSpec({
    test("기본 체크포인트 수명주기 하나가 연결을 비우고 복원 후 새 PostgreSQL 연결을 사용한다") {
        val lifecycles = context.getBeansOfType(HikariCheckpointRestoreLifecycle::class.java)
        lifecycles.size shouldBe 1
        val lifecycle = lifecycles.values.single()
        val pool = dataSource as HikariDataSource
        pool.isAllowPoolSuspension shouldBe true
        fun backendPid(): Int = pool.connection.use { connection ->
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT pg_backend_pid()").use { result -> result.next(); result.getInt(1) }
            }
        }
        val before = backendPid()
        try {
            lifecycle.stop()
            pool.hikariPoolMXBean.totalConnections shouldBe 0
            lifecycle.start()
            // Restore resumes an empty pool; it must not reconnect inside the 10s restore hook.
            pool.hikariPoolMXBean.totalConnections shouldBe 0
            (backendPid() != before) shouldBe true
        } finally {
            lifecycle.start()
        }
    }
})

@SpringBootConfiguration
@EnableAutoConfiguration
internal class SnapStartDataSourceTestApplication {
    @Bean @ServiceConnection fun postgres() = PostgreSQLContainer("postgres:17-alpine")
}
