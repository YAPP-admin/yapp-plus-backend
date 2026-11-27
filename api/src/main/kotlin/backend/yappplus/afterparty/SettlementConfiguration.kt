package backend.yappplus.afterparty

import backend.yappplus.afterparty.application.*
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock

@Configuration(proxyBeanMethods=false)
class SettlementConfiguration {
    @Bean fun settlementPhotoService(port:SettlementPhotoPort,storage:SettlementImageStoragePort,clock:Clock)=SettlementPhotoService(port,storage,clock)
    @Bean fun settlementService(port:SettlementPort,cipher:SettlementAccountCipherPort,photos:SettlementPhotoService)=SettlementService(port,cipher,photos)
}
