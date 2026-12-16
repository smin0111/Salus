package com.salus.healthytable.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class SecurityConfigTest {

    @Test
    void nonWebApplicationDoesNotLoadServletSecurity() {
        new ApplicationContextRunner()
                .withUserConfiguration(SecurityConfig.class)
                .run(context -> assertThat(context)
                        .hasNotFailed()
                        .doesNotHaveBean(SecurityConfig.class));
    }
}
