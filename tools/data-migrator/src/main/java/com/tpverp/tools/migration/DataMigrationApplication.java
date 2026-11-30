package com.tpverp.tools.migration;

import com.tpverp.tools.migration.config.MigrationConfiguration;
import com.tpverp.tools.migration.config.MigrationProperties;
import org.springframework.boot.Banner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.task.TaskExecutionAutoConfiguration;
import org.springframework.boot.autoconfigure.task.TaskSchedulingAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Import;

@SpringBootConfiguration
@EnableAutoConfiguration(
        excludeName = "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
        exclude = {
        TaskExecutionAutoConfiguration.class,
        TaskSchedulingAutoConfiguration.class
})
@EnableConfigurationProperties(MigrationProperties.class)
@Import(MigrationConfiguration.class)
public class DataMigrationApplication {

    public static void main(String[] args) {
        if (args.length > 0 && "cerrar-sesiones-alta".equals(args[0])) {
            System.exit(OrphanBootstrapSessionCli.run(args, System.getenv(), System.out, System.err));
            return;
        }
        if (args.length == 1 && "escritorio".equals(args[0])) {
            DesktopMigrationStdio.run(System.in, System.out,
                    MigrationProperties.fromEnvironment(System.getenv()));
            return;
        }
        SpringApplication application = new SpringApplication(DataMigrationApplication.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setBannerMode(Banner.Mode.OFF);
        application.setLogStartupInfo(false);
        application.setAddCommandLineProperties(false);
        var context = application.run(args);
        int exitCode = SpringApplication.exit(context);
        System.exit(exitCode);
    }
}
