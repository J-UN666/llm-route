package cn.swjtu.zhixing.assistant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.jdbc.core.JdbcTemplate;

class AssistantConversationConfigurationTests {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final JdbcAssistantConversationStore database = mysqlStore();
    private final StaticListableBeanFactory beans = new StaticListableBeanFactory(Map.of("database", database));

    @Test
    void usesMySqlWhenTheFirstConnectionTimesOutButTheNextCheckSucceeds() {
        when(jdbc.queryForObject(anyString(), eq(Boolean.class)))
                .thenThrow(new CannotGetJdbcConnectionException("Connection pool still starting"))
                .thenReturn(true);

        assertThat(selectStore()).isSameAs(database);
        verify(jdbc, times(2)).queryForObject(anyString(), eq(Boolean.class));
    }

    @Test
    void usesMemoryWhenTheDatabaseRemainsUnavailable() {
        when(jdbc.queryForObject(anyString(), eq(Boolean.class)))
                .thenThrow(new CannotGetJdbcConnectionException("Database unavailable"));

        assertThat(selectStore()).isInstanceOf(MemoryAssistantConversationStore.class);
        verify(jdbc, times(3)).queryForObject(anyString(), eq(Boolean.class));
    }

    @Test
    void usesMemoryWhenAReachableDatabaseIsMissingTheMigration() {
        when(jdbc.queryForObject(anyString(), eq(Boolean.class))).thenReturn(false);

        assertThat(selectStore()).isInstanceOf(MemoryAssistantConversationStore.class);
        verify(jdbc).queryForObject(anyString(), eq(Boolean.class));
    }

    private AssistantConversationStore selectStore() {
        return new AssistantConversationConfiguration()
                .assistantConversationStore(beans.getBeanProvider(JdbcAssistantConversationStore.class));
    }

    private JdbcAssistantConversationStore mysqlStore() {
        var properties = new DataSourceProperties();
        properties.setUrl("jdbc:mysql://127.0.0.1/llmroute");
        return new JdbcAssistantConversationStore(jdbc, new ObjectMapper(), properties);
    }
}
