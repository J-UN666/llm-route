package cn.swjtu.zhixing.assistant;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:assistant_local_test")
class AssistantConversationH2Tests extends AssistantConversationFlowTests {
    @Test
    void usesTheInitializedEmbeddedStore() {
        assertThat(conversations).isInstanceOf(JdbcAssistantConversationStore.class);
        assertThat(conversations.ready()).isTrue();
    }
}
