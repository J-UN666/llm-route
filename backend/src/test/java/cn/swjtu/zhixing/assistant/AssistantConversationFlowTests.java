package cn.swjtu.zhixing.assistant;

import static cn.swjtu.zhixing.assistant.AssistantConversation.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import cn.swjtu.zhixing.campus.GeoPosition;
import cn.swjtu.zhixing.campus.PlaceCandidate;
import cn.swjtu.zhixing.campus.PlaceKind;
import cn.swjtu.zhixing.campus.PlaceService;
import cn.swjtu.zhixing.journey.JourneyPlan;
import cn.swjtu.zhixing.journey.MeetingRestaurantService;
import cn.swjtu.zhixing.journey.MeetingRestaurantService.Category;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = {"assistant.llm.base-url=http://127.0.0.1:1", "assistant.llm.api-key=test",
        "assistant.llm.model=test"})
@AutoConfigureMockMvc
abstract class AssistantConversationFlowTests {
    private static final String CONVERSATIONS = "/api/assistant/conversations";
    private static final String OWNER_HEADER = "X-Conversation-Token";
    private static final String LIBRARY = "osm_way_1098786977";
    private static final String CHUNXI = "C02";

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @Autowired AssistantConversationStore conversations;
    @MockitoBean private ToolCallingClient model;
    @MockitoBean private PlaceService places;
    @MockitoBean private MeetingRestaurantService meetings;

    @Test
    void acceptsMeetingConfirmationAndReplaysAndRestoresTheSameRecommendation() throws Exception {
        var city = place(CHUNXI, "春熙路", PlaceKind.CITY);
        when(places.searchForRouting("图书馆", PlaceKind.CAMPUS, null))
                .thenReturn(List.of(place(LIBRARY, "图书馆", PlaceKind.CAMPUS)));
        when(places.searchForRouting("春熙路", PlaceKind.CITY, null))
                .thenReturn(List.of(city, place("amap:CHUNXI2", "春熙路地铁站", PlaceKind.CITY)));
        when(places.getById(CHUNXI, null)).thenReturn(city);
        when(places.getById(LIBRARY, null)).thenReturn(place(LIBRARY, "图书馆", PlaceKind.CAMPUS));
        when(model.complete(any())).thenReturn(new ToolCallingResponse(null, List.of(new ModelToolCall(
                "meeting", "recommend_meeting", """
                {"campusOrigin":"图书馆","cityOrigin":"春熙路","category":"COFFEE"}
                """))));
        when(meetings.recommend(any(), isNull())).thenAnswer(invocation -> {
            MeetingRestaurantService.Request request = invocation.getArgument(0);
            assertThat(request.cityOriginId()).isEqualTo(CHUNXI);
            assertThat(request.category()).isEqualTo(Category.COFFEE);
            OffsetDateTime departure = OffsetDateTime.parse(request.departureTime());
            var restaurant = place("amap:COFFEE", "测试咖啡馆", PlaceKind.CITY);
            var option = new MeetingRestaurantService.Recommendation(restaurant,
                    route(LIBRARY, 1920, departure), route(CHUNXI, 1800, departure), 120, 1920, true);
            return new MeetingRestaurantService.Reply("jr-meeting-test", departure,
                    MeetingRestaurantService.Status.SUCCEEDED, 600, List.of(option), List.of(), Category.COFFEE);
        });

        var created = mapper.readValue(mvc.perform(post(CONVERSATIONS)).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString(), Created.class);
        var first = send(created, new Query("我从图书馆出发，朋友从春熙路出发，找个咖啡馆会合",
                created.conversationId(), UUID.randomUUID(), 0L, null));
        assertThat(first.path("status").asText()).isEqualTo("NEEDS_CLARIFICATION");
        var choice = first.path("clarifications").get(0);
        assertThat(choice.path("field").asText()).isEqualTo("MEETING_CITY_ORIGIN");
        var confirmation = new Query(null, created.conversationId(), UUID.randomUUID(), 1L,
                new Confirmation(UUID.fromString(choice.path("confirmationId").asText()), CHUNXI));

        JsonNode accepted = send(created, confirmation);
        assertThat(accepted.path("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(accepted.path("stateVersion").asLong()).isEqualTo(2);
        assertThat(accepted.path("meeting").path("restaurants")).hasSize(1);
        assertThat(send(created, confirmation)).isEqualTo(accepted);
        verify(meetings, times(1)).recommend(any(), isNull());

        var restored = mapper.readTree(mvc.perform(get(CONVERSATIONS + "/" + created.conversationId())
                        .header(OWNER_HEADER, created.ownerToken())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertThat(restored.path("state").asText()).isEqualTo("READY");
        assertThat(restored.path("stateVersion").asLong()).isEqualTo(2);
        assertThat(restored.path("conditions").path("meeting").path("cityOriginId").asText()).isEqualTo(CHUNXI);
        assertThat(restored.path("messages")).hasSize(4);
        assertThat(restored.path("latest")).isEqualTo(accepted);
    }

    private JsonNode send(Created conversation, Query query) throws Exception {
        ObjectNode body = mapper.valueToTree(query);
        body.remove(query.message() == null ? "message" : "confirmation");
        return mapper.readTree(mvc.perform(post("/api/assistant/query")
                        .header(OWNER_HEADER, conversation.ownerToken()).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsBytes(body)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    private static PlaceCandidate place(String id, String name, PlaceKind kind) {
        var position = new GeoPosition("point-" + id, 104.08, 30.65, "GCJ-02", "routing");
        return new PlaceCandidate(id, name, kind, "test", List.of(), true, null, "TEST", position, position,
                "test", List.of());
    }

    private static JourneyPlan route(String origin, int seconds, OffsetDateTime departure) {
        return new JourneyPlan("fixture-" + origin, origin, "amap:COFFEE", null, null, departure, departure,
                departure, 0, departure.plusSeconds(seconds), seconds, null, 0, null, List.of(), List.of(),
                departure, "test", null);
    }
}
