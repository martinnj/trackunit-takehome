package com.trackunit.devicecase.bulkupdate;

import com.trackunit.devicecase.gateway.DeviceSimulator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Provides the simulator, which is both our DeviceGateway and our DeviceDirectory. */
@Configuration
class SimulatorConfig {

    @Bean
    DeviceSimulator deviceSimulator() {
        return DeviceSimulator.builder().build();
    }
}
