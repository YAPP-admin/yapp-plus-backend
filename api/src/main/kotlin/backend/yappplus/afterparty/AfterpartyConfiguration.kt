package backend.yappplus.afterparty

import backend.yappplus.afterparty.application.AfterpartyPort
import backend.yappplus.afterparty.application.AfterpartyService
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration(proxyBeanMethods = false)
class AfterpartyConfiguration {
    @Bean fun afterpartyService(port: AfterpartyPort) = AfterpartyService(port)
}
