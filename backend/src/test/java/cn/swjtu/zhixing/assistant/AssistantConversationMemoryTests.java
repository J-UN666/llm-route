package cn.swjtu.zhixing.assistant;

import static org.assertj.core.api.Assertions.assertThat;

import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(properties = "spring.datasource.url=")
class AssistantConversationMemoryTests extends AssistantConversationFlowTests {
    @Autowired private ObjectProvider<DataSource> dataSources;

    @Test
    void leavesMySqlUnconfiguredAndUsesTemporarySessions() {
        assertThat(dataSources.getIfAvailable()).isNull();
        assertThat(conversations).isInstanceOf(MemoryAssistantConversationStore.class);
    }
}
