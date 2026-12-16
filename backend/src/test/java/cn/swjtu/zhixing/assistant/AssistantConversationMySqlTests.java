package cn.swjtu.zhixing.assistant;

import static cn.swjtu.zhixing.assistant.AssistantConversation.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.dao.DataAccessException;

/** Requires a migrated, disposable MySQL database supplied through DB_URL, DB_USER and DB_PASSWORD. */
@EnabledIfEnvironmentVariable(named = "ZHIXING_TEST_MYSQL", matches = "true")
class AssistantConversationMySqlTests extends AssistantConversationFlowTests {
    @Test
    void incompleteOrdinaryTurnStillFailsAndRollsBack() {
        Created created = conversations.create();
        var owner = AssistantConversationStore.Owner.from(created.conversationId(), created.ownerToken(), "test");
        var query = new Query("不完整的普通路线", created.conversationId(), UUID.randomUUID(), 0L, null);
        var start = conversations.start(owner, query, "test");
        var incomplete = new Reply(1, "test", Status.NO_ROUTE, "暂无路线", Conditions.EMPTY, List.of(), List.of(),
                null, null, null, created.conversationId(), 1L, null);

        assertThatThrownBy(() -> conversations.accept(owner, query, start,
                new AssistantPlanner.Result(incomplete, query.message(), null, null)))
                .isInstanceOf(DataAccessException.class).hasMessageContaining("chk_turn_ready_conditions");

        Snapshot snapshot = conversations.restore(owner, "test");
        assertThat(snapshot.state()).isEqualTo("COLLECTING");
        assertThat(snapshot.stateVersion()).isZero();
        assertThat(snapshot.messages()).isEmpty();
    }
}
