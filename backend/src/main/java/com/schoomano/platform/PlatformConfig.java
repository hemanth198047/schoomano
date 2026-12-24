package com.schoomano.platform;

import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@EnableScheduling
public class PlatformConfig {
    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    /** Lets every file through. A deployment with a real scanner defines its own FileScanner bean and this one steps aside. */
    @Bean
    @ConditionalOnMissingBean(FileScanner.class)
    FileScanner passThroughFileScanner() {
        return (bytes, contentType) -> java.util.Optional.empty();
    }

    /** No model connected. A deployment with a real provider defines its own AiProvider bean marked primary. */
    @Bean
    @ConditionalOnMissingBean(AiProvider.class)
    AiProvider noAiProvider() {
        return new AiProvider() {
            @Override
            public boolean configured() {
                return false;
            }

            @Override
            public java.util.Optional<String> complete(String instruction, String text) {
                return java.util.Optional.empty();
            }
        };
    }
}
