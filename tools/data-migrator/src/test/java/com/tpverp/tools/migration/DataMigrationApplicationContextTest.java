package com.tpverp.tools.migration;

import static org.assertj.core.api.Assertions.assertThat;

import com.tpverp.tools.migration.cli.MigrationRunner;
import java.util.concurrent.Executor;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.config.TaskManagementConfigUtils;
import org.springframework.util.ClassUtils;

class DataMigrationApplicationContextTest {

    @Test
    void startsAsAnExplicitOfflineOneShotContext() {
        var autoConfiguration = DataMigrationApplication.class
                .getAnnotation(EnableAutoConfiguration.class);
        assertThat(autoConfiguration.excludeName())
                .containsExactly("org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration");

        try (var context = new SpringApplicationBuilder(DataMigrationApplication.class)
                .web(WebApplicationType.NONE)
                .logStartupInfo(false)
                .run()) {
            assertThat(context.getBeansOfType(MigrationRunner.class)).hasSize(1);
            assertThat(context.getBeansOfType(DataSource.class)).isEmpty();
            assertThat(context.getBeansOfType(TaskScheduler.class)).isEmpty();
            assertThat(context.getBeansOfType(Executor.class)).isEmpty();
            assertThat(context.containsBean(
                    TaskManagementConfigUtils.SCHEDULED_ANNOTATION_PROCESSOR_BEAN_NAME)).isFalse();
            assertThat(context.containsBean(
                    TaskManagementConfigUtils.ASYNC_ANNOTATION_PROCESSOR_BEAN_NAME)).isFalse();
            ClassLoader loader = context.getClassLoader();
            assertThat(ClassUtils.isPresent("org.springframework.web.servlet.DispatcherServlet", loader))
                    .isFalse();
            assertThat(ClassUtils.isPresent("org.springframework.security.core.Authentication", loader))
                    .isFalse();
            assertThat(ClassUtils.isPresent("jakarta.persistence.Entity", loader)).isFalse();
        }
    }
}
