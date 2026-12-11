package com.tpverp.backend.security.api;

import com.tpverp.backend.catalog.ProductEditAuthorizationService;
import com.tpverp.backend.connectivity.StartupTimeController;
import com.tpverp.backend.installation.InstallationStatusService;
import com.tpverp.backend.security.application.AuthenticationService;
import com.tpverp.backend.security.domain.UserSessionRepository;
import com.tpverp.backend.shared.access.OperationalMode;
import com.tpverp.backend.terminal.TerminalRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.*;
import org.springframework.mock.web.MockServletContext;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class StartupTimeSecurityTest {
    @Test void timeIsFreshPublicReadOnlyAndAvailableBeforeLoginEvenWithExpiredLicense() throws Exception {
        try (var context = new AnnotationConfigWebApplicationContext()) {
            context.setServletContext(new MockServletContext());
            context.register(TestConfiguration.class);
            context.refresh();
            var mvc = MockMvcBuilders.webAppContextSetup(context)
                    .addFilters(context.getBean(FilterChainProxy.class)).build();
            mvc.perform(get("/api/v1/startup/time"))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Cache-Control", "no-store"))
                    .andExpect(content().json("{\"serverEpochMillis\":1796731200000}"));
            // Restricted installations reject writes before authorization is evaluated.
            mvc.perform(post("/api/v1/startup/time")).andExpect(status().isLocked());
            mvc.perform(get("/api/v1/startup/time/private")).andExpect(status().isForbidden());
            when(context.getBean(InstallationStatusService.class).status()).thenReturn(
                    new InstallationStatusService.InstallationStatus(
                            null, null, null, null, OperationalMode.DEVELOPMENT, null, false));
            mvc.perform(post("/api/v1/startup/time")).andExpect(status().isForbidden());
            verifyNoInteractions(context.getBean(AuthenticationService.class), context.getBean(UserSessionRepository.class));
        }
    }

    @Configuration(proxyBeanMethods = false) @EnableWebMvc @EnableWebSecurity
    @Import({SecurityConfiguration.class, StartupTimeController.class})
    static class TestConfiguration {
        @Bean UserSessionRepository sessions() { return mock(UserSessionRepository.class); }
        @Bean AuthenticationService authentication() { return mock(AuthenticationService.class); }
        @Bean ProductEditAuthorizationService products() { return mock(ProductEditAuthorizationService.class); }
        @Bean TerminalRepository terminals() { return mock(TerminalRepository.class); }
        @Bean Clock clock() { return Clock.fixed(Instant.parse("2026-12-08T12:00:00Z"), ZoneOffset.UTC); }
        @Bean InstallationStatusService installation() {
            var service = mock(InstallationStatusService.class);
            when(service.status()).thenReturn(new InstallationStatusService.InstallationStatus(
                    null, null, null, null, OperationalMode.RESTRICTED, null, false));
            return service;
        }
    }
}
