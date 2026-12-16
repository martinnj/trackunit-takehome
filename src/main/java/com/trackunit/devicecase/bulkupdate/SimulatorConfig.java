package com.trackunit.devicecase.bulkupdate;

import com.trackunit.devicecase.gateway.DeviceSimulator;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Provides the simulator, which is both our DeviceGateway and our DeviceDirectory. */
@Configuration
class SimulatorConfig {

    @Bean
    DeviceSimulator deviceSimulator(@Value("${simulator.time-scale}") double timeScale) {
        return DeviceSimulator.builder().timeScale(timeScale).build();
    }
}
