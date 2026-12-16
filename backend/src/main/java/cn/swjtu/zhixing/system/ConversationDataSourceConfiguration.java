package cn.swjtu.zhixing.system;

import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.util.StringUtils;

@Configuration(proxyBeanMethods = false)
@Conditional(ConversationDataSourceConfiguration.ConfiguredDatabase.class)
@EnableConfigurationProperties(DataSourceProperties.class)
public class ConversationDataSourceConfiguration {
    @Bean
    @ConfigurationProperties("spring.datasource.hikari")
    HikariDataSource dataSource(DataSourceProperties properties) {
        return properties.initializeDataSourceBuilder().type(HikariDataSource.class).build();
    }

    @Bean
    InitializingBean localConversationSchema(DataSource dataSource, DataSourceProperties properties) {
        return () -> {
            if (usesEmbeddedDatabase(properties)) {
                prepareLocalDatabaseDirectory(properties.getUrl());
                Flyway.configure().dataSource(dataSource).locations("classpath:db/local").load().migrate();
            }
        };
    }

    public static boolean usesEmbeddedDatabase(DataSourceProperties properties) {
        return properties.getUrl().startsWith("jdbc:h2:");
    }

    private static void prepareLocalDatabaseDirectory(String url) throws IOException {
        String filePrefix = "jdbc:h2:file:";
        if (!url.startsWith(filePrefix)) {
            return;
        }
        Path parent = Path.of(url.substring(filePrefix.length()).split(";", 2)[0]).getParent();
        if (parent != null && parent.isAbsolute()
                && parent.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            Files.createDirectories(parent, PosixFilePermissions.asFileAttribute(
                    PosixFilePermissions.fromString("rwx------")));
        }
    }

    public static class ConfiguredDatabase implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return StringUtils.hasText(context.getEnvironment().getProperty("spring.datasource.url"));
        }
    }
}
