package com.clocksmith;

import com.clocksmith.schedule.SchedulerProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties(SchedulerProperties.class)
public class ClocksmithApplication {

    public static void main(String[] args) {
        SpringApplication.run(ClocksmithApplication.class, args);
    }
}
