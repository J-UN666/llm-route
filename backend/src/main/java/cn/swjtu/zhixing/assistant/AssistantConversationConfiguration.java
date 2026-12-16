package cn.swjtu.zhixing.assistant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

@Configuration(proxyBeanMethods = false)
class AssistantConversationConfiguration {
    private static final Logger log = LoggerFactory.getLogger(AssistantConversationConfiguration.class);

    @Bean
    @Primary
    AssistantConversationStore assistantConversationStore(ObjectProvider<JdbcAssistantConversationStore> configuredDatabase) {
        JdbcAssistantConversationStore database = configuredDatabase.getIfAvailable();
        if (database != null && database.readyAtStartup()) {
            log.info("会话使用{}", database.embedded() ? "本地 H2 数据库" : "已配置的 MySQL 数据库");
            return database;
        }
        if (database != null && database.embedded()) {
            throw new IllegalStateException("本地会话数据库未就绪");
        }
        if (database != null) {
            log.warn("会话数据库不可用或尚未迁移，当前进程使用临时会话");
        } else {
            log.info("会话使用进程内存");
        }
        return new MemoryAssistantConversationStore();
    }

    @Bean
    HealthIndicator conversationSchema(AssistantConversationStore store) {
        return () -> store.ready() ? Health.up().build() : Health.down().build();
    }
}
