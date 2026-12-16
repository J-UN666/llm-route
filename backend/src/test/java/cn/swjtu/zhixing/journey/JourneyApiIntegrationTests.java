package cn.swjtu.zhixing.journey;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.doReturn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import cn.swjtu.zhixing.TestDataRoot;
import cn.swjtu.zhixing.assistant.AssistantProperties;
import cn.swjtu.zhixing.assistant.ModelToolCall;
import cn.swjtu.zhixing.assistant.ToolCallingClient;
import cn.swjtu.zhixing.assistant.ToolCallingResponse;
import cn.swjtu.zhixing.transit.AmapRoadProvider;
import cn.swjtu.zhixing.transit.TransitGeometry;
import cn.swjtu.zhixing.transit.CoordinateConverter;
import cn.swjtu.zhixing.transit.TransitLine;
import cn.swjtu.zhixing.transit.TransitPlan;
import cn.swjtu.zhixing.transit.TransitPoint;
import cn.swjtu.zhixing.transit.TransitPreference;
import cn.swjtu.zhixing.transit.TransitProvider;
import cn.swjtu.zhixing.transit.TransitSearchResult;
import cn.swjtu.zhixing.transit.TransitSegment;
import cn.swjtu.zhixing.transit.TransitStatus;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * 端到端组合验收（W1-08 验收 D 的离线部分）：真实审核 JSON（W1-04 地点 + W1-05 接驳）作为输入，
 * 高德城市段用桩 provider 注入 W1-06 真实调用记录中的方案数值（4256 秒 / 2248 米 / 换乘 1 次 / 5 元），
 * 核对同门衔接、端点、时间推进与总量合计。
 *
 * <p>真实高德调用需要 {@code AMAP_WEB_SERVICE_KEY}；本测试使用本地供应方桩，不代表真实高德验收。</p>
 */
@SpringBootTest(properties = "spring.datasource.url=")
@AutoConfigureMockMvc
class JourneyApiIntegrationTests {

    private static final String LIBRARY = "osm_way_1098786977";
    private static final String TIENS = "C01";
    private static final String DEPARTURE = "2026-11-16T09:00:00+08:00";
    private static final int GATE_COUNT = 6;
    private static final String EXIT_POINT = "osm_node_13469658219";
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");
    private static final String MUSEUM = "amap:B001C8SBG2";
    private static final String POI = """
            {"id":"B001C8SBG2","name":"成都博物馆","cityname":"成都市","adname":"青羊区",
             "address":"小河街1号","location":"104.063749,30.657297","navi":{"entr_location":"104.06428,30.656979"}}
            """;
    private static HttpServer placeServer;
    private static final AtomicBoolean RATE_LIMIT_NEXT_MALL_SEARCH = new AtomicBoolean();
    private static final AtomicBoolean FAIL_NEXT_STATION_SEARCH = new AtomicBoolean();

    @DynamicPropertySource
    static void services(DynamicPropertyRegistry registry) throws IOException {
        placeServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        placeServer.createContext("/v5/place/text", JourneyApiIntegrationTests::mockPlace);
        placeServer.createContext("/v5/place/detail", JourneyApiIntegrationTests::mockPlace);
        placeServer.createContext("/v5/place/around", JourneyApiIntegrationTests::mockMeetingPlaces);
        placeServer.start();
        registry.add("amap.place-base-url", () -> "http://127.0.0.1:" + placeServer.getAddress().getPort());
        registry.add("amap.web-service-key", () -> "integration-key");
        registry.add("campus.data-root", () -> TestDataRoot.repoRoot().toString());
    }

    @AfterAll
    static void stopPlaceServer() {
        if (placeServer != null) {
            placeServer.stop(0);
        }
    }

    private static void mockPlace(HttpExchange exchange) throws IOException {
        try (exchange) {
            Map<String, String> params = Arrays.stream(exchange.getRequestURI().getRawQuery().split("&"))
                    .map(param -> param.split("=", 2))
                    .collect(Collectors.toMap(pair -> pair[0], pair -> URLDecoder.decode(pair[1], StandardCharsets.UTF_8)));
            boolean validKey = "integration-key".equals(params.get("key"));
            boolean validSearch = "成都博物馆".equals(params.get("keywords")) && "成都市".equals(params.get("region"))
                    && "true".equals(params.get("city_limit"));
            boolean validDetail = "B001C8SBG2".equals(params.get("id"));
            boolean unrelatedRecommendation = "不存在的地名".equals(params.get("keywords"));
            String body = !validKey ? """
                    {"status":"0","infocode":"10001"}
                    """ : "测试限流".equals(params.get("keywords")) ? """
                    {"status":"0","infocode":"10021"}
                    """ : "{\"status\":\"1\",\"pois\":["
                            + (validSearch || validDetail || unrelatedRecommendation ? POI : "") + "]}";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    private static void mockMeetingPlaces(HttpExchange exchange) throws IOException {
        try (exchange) {
            String query = URLDecoder.decode(exchange.getRequestURI().getRawQuery(), StandardCharsets.UTF_8);
            if (query.contains("types=150500") && FAIL_NEXT_STATION_SEARCH.getAndSet(false)) {
                exchange.sendResponseHeaders(504, -1);
                return;
            }
            if (query.contains("types=060100") && RATE_LIMIT_NEXT_MALL_SEARCH.getAndSet(false)) {
                byte[] bytes = "{\"status\":\"0\",\"infocode\":\"10021\"}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
                return;
            }
            String pois = query.contains("types=050500") ? meetingPoi("COFFEE", "咖啡厅", "餐饮服务;咖啡厅;咖啡厅")
                    : query.contains("types=060100") ? meetingPoi("MALL", "购物中心", "购物服务;商场;购物中心")
                    : query.contains("keywords=火锅") ? """
                    {"id":"HOTPOTA","name":"甲火锅","cityname":"成都市","type":"餐饮服务;中餐厅;火锅店","location":"104.040,30.700"},
                    {"id":"HOTPOTB","name":"乙火锅","cityname":"成都市","type":"餐饮服务;中餐厅;火锅店","location":"104.041,30.700"},
                    {"id":"HOTPOTC","name":"丙火锅","cityname":"成都市","type":"餐饮服务;中餐厅;火锅店","location":"104.042,30.700"},
                    {"id":"HOTPOTD","name":"丁火锅","cityname":"成都市","type":"餐饮服务;中餐厅;火锅店","location":"104.043,30.700"}
                    """ : """
                    {"id":"METROA","name":"测试地铁站","cityname":"成都市","type":"交通设施服务;地铁站;地铁站","location":"104.041,30.700"}
                    """;
            byte[] bytes = ("{\"status\":\"1\",\"pois\":[" + pois + "]}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    private static String meetingPoi(String id, String name, String type) {
        return """
                {"id":"%sA","name":"甲%s","cityname":"成都市","type":"%s","location":"104.040,30.700"},
                {"id":"%sB","name":"乙%s","cityname":"成都市","type":"%s","location":"104.041,30.700"},
                {"id":"%sC","name":"丙%s","cityname":"成都市","type":"%s","location":"104.042,30.700"},
                {"id":"%sD","name":"丁%s","cityname":"成都市","type":"%s","location":"104.043,30.700"},
                {"id":"OTHER","name":"非目标类别","cityname":"成都市","type":"生活服务;其他","location":"104.044,30.700"}
                """.formatted(id, name, type, id, name, type, id, name, type, id, name, type);
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private TransitProvider transitProvider;

    @MockitoBean
    private AmapRoadProvider roadProvider;

    @MockitoBean
    private ToolCallingClient assistantModel;

    @MockitoSpyBean
    private AssistantProperties assistantProperties;

    @BeforeEach
    void stubProviderWithRecordedAmapPlan() {
        stubProviderPlans(List.of(recordedPlan()));
    }

    /** 用给定城市方案答复 provider，并保留出发时刻取整到下一分钟的等待秒数。 */
    private void stubProviderPlans(List<TransitPlan> plans) {
        stubProviderPlansByGate(point -> EXIT_POINT.equals(point.pointId()) ? plans : List.of());
    }

    private void stubProviderPlansByGate(java.util.function.Function<TransitPoint, List<TransitPlan>> byGate) {
        when(transitProvider.search(any(TransitPoint.class), any(TransitPoint.class),
                any(OffsetDateTime.class), any(TransitPreference.class)))
                .thenAnswer(invocation -> {
                    OffsetDateTime requested = invocation.getArgument(2);
                    OffsetDateTime local = requested.atZoneSameInstant(BUSINESS_ZONE)
                            .toOffsetDateTime();
                    OffsetDateTime rounded = local.truncatedTo(ChronoUnit.MINUTES).plusMinutes(1);
                    int roundingWait = (int) (rounded.toEpochSecond() - local.toEpochSecond());
                    List<TransitPlan> plans = byGate.apply(invocation.getArgument(0));
                    return new TransitSearchResult("AMAP",
                            OffsetDateTime.parse("2026-11-16T01:20:00Z"), requested, rounded, roundingWait,
                            plans.isEmpty() ? TransitStatus.NO_ROUTE : TransitStatus.OK, plans);
                });
    }

    @Test
    void latestDepartureAcceptsBusRoutesAndFiltersLateArrivals() throws Exception {
        stubProviderPlans(List.of(
                cityPlan("准时公交", "BUS", 900, 250, 0),
                meetingCandidate("较慢地铁", "地铁线路", 3_600, 12_000)));
        OffsetDateTime start = OffsetDateTime.now(BUSINESS_ZONE).plusDays(1).truncatedTo(ChronoUnit.MINUTES);

        MvcResult result = mockMvc.perform(post("/api/journeys/latest-departure")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("originId", LIBRARY, "destinationId", TIENS,
                                "searchFrom", start.toString(), "arriveBy", start.plusMinutes(40).toString(),
                                "preference", "RECOMMENDED", "bufferMinutes", 2, "maxSamples", 1))))
                .andExpect(status().isOk()).andReturn();

        JsonNode reply = objectMapper.readTree(result.getResponse().getContentAsString());
        assertThat(OffsetDateTime.parse(reply.path("latestFeasibleDeparture").asText())).isEqualTo(start);
        assertThat(reply.path("providerCalls").asInt()).isEqualTo(GATE_COUNT);
        JsonNode sample = reply.path("samples").get(0);
        assertThat(sample.path("status").asText()).isEqualTo("FEASIBLE");
        assertThat(sample.path("plans").valueStream().toList()).hasSize(1);
        assertThat(sample.path("plans").toString()).contains("准时公交").doesNotContain("较慢地铁");
    }

    @Test
    void modeQueryReturnsOnlyTheFastestAvailableRoutePerMode() throws Exception {
        stubProviderPlans(List.of(meetingCandidate("较慢地铁", "地铁线路", 900, 12_000),
                meetingCandidate("较快地铁", "地铁线路", 800, 10_000)));
        when(roadProvider.search(any(), any(), any(), any(), any())).thenAnswer(invocation -> {
            AmapRoadProvider.Mode mode = invocation.getArgument(0);
            OffsetDateTime departure = invocation.getArgument(3);
            List<TransitPlan> plans = java.util.stream.Stream.of(900, 800).map(seconds -> {
                var segment = new TransitSegment(mode.name(), seconds, 100, null,
                        null, List.of(), null, "TEST_AMAP");
                return new TransitPlan(seconds, 100, 0, null, List.of(segment), "TEST_AMAP");
            }).toList();
            return new TransitSearchResult("AMAP", departure, departure, departure,
                    0, TransitStatus.OK, plans);
        });

        MvcResult result = mockMvc.perform(post("/api/journeys/by-mode")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("originId", LIBRARY, "destinationId", TIENS,
                                "gateId", "campus_gate_east", "departureTime", DEPARTURE))))
                .andExpect(status().isOk()).andReturn();

        JsonNode reply = objectMapper.readTree(result.getResponse().getContentAsString());
        assertThat(reply.path("status").asText()).isEqualTo("SUCCEEDED");
        List<JsonNode> plans = reply.path("plans").valueStream().toList();
        assertThat(plans).extracting(plan -> plan.path("mode").asText()).containsExactly("TAXI", "METRO", "WALK");
        assertThat(plans.get(1).path("route").toString()).contains("较快地铁").doesNotContain("较慢地铁");
        for (int index : List.of(0, 2)) {
            JsonNode road = plans.get(index).path("route").path("segments").get(1);
            assertThat(road.path("durationSeconds").asInt()).isEqualTo(800);
        }
    }

    @Test
    void modeQueryRejectsRemovedSouthwestGate() throws Exception {
        mockMvc.perform(post("/api/journeys/by-mode")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("originId", LIBRARY, "destinationId", TIENS,
                                "gateId", "osm_node_9893305424", "departureTime", DEPARTURE))))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("CAMPUS_CONNECTOR_UNAVAILABLE"));
    }

    @Test
    void onlineSearchAndJourneyUseTheSameVerifiedEntrance() throws Exception {
        mockMvc.perform(get("/api/places").param("scope", "CITY").param("keyword", "成都博物馆"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(MUSEUM))
                .andExpect(jsonPath("$.items[0].address").value("青羊区 小河街1号"))
                .andExpect(jsonPath("$.items[0].displayPosition.longitude").value(104.063749))
                .andExpect(jsonPath("$.items[0].routingPosition.longitude").value(104.06428));

        JsonNode body = postJourney(requestBody(LIBRARY, MUSEUM, DEPARTURE, "LESS_WALKING"));
        assertThat(body.path("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(body.path("plans").get(0).path("destinationPoint").path("name").asText()).isEqualTo("成都博物馆");
        assertThat(body.path("plans").get(0).path("destinationPoint").path("longitude").asDouble())
                .isEqualTo(104.06428);
        verify(transitProvider, times(GATE_COUNT)).search(any(),
                eq(new TransitPoint("amap:B001C8SBG2:amap_poi_entrance", 104.06428, 30.656979, "GCJ-02")),
                any(), eq(TransitPreference.LESS_WALKING));
    }

    @Test
    void onlineRateLimitIsDistinctFromAnEmptySearch() throws Exception {
        mockMvc.perform(get("/api/places").param("scope", "CITY").param("keyword", "测试限流"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("PLACE_SEARCH_RATE_LIMITED"))
                .andExpect(jsonPath("$.retryable").value(true));
        mockMvc.perform(get("/api/places").param("scope", "CITY").param("keyword", "不存在的地名"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty());
    }

    @Test
    void realCampusDataAndProviderPlanComposeOneFullJourney() throws Exception {
        JsonNode body = postJourney(requestBody(LIBRARY, TIENS, DEPARTURE, "RECOMMENDED"));

        org.assertj.core.api.Assertions.assertThat(body.path("status").asText()).isEqualTo("SUCCEEDED");
        org.assertj.core.api.Assertions.assertThat(body.path("plans").size()).isEqualTo(1);
        org.assertj.core.api.Assertions.assertThat(body.path("campusDataVersion").asText())
                .isEqualTo("places=2026-12-14.1;connectors=2026-12-14.1");
        org.assertj.core.api.Assertions.assertThat(body.path("provider").asText()).isEqualTo("AMAP");
        JsonNode plan = body.path("plans").get(0);
        org.assertj.core.api.Assertions.assertThat(plan.path("gateId").asText()).isEqualTo("campus_gate_east");
        org.assertj.core.api.Assertions.assertThat(plan.path("gateExitPoint").path("pointId").asText())
                .isEqualTo(EXIT_POINT);
        org.assertj.core.api.Assertions.assertThat(plan.path("departureTime").asText())
                .isEqualTo("2026-11-16T09:00:00+08:00");
        // 664 秒接驳后为 09:11:04，provider 取整到下一分钟 09:12:00，等待 56 秒。
        org.assertj.core.api.Assertions.assertThat(plan.path("cityDepartureTime").asText())
                .isEqualTo("2026-11-16T09:11:04+08:00");
        org.assertj.core.api.Assertions.assertThat(plan.path("providerDepartureTime").asText())
                .isEqualTo("2026-11-16T09:12:00+08:00");
        org.assertj.core.api.Assertions.assertThat(plan.path("roundingWaitSeconds").asInt()).isEqualTo(56);
        org.assertj.core.api.Assertions.assertThat(plan.path("arrivalTime").asText())
                .isEqualTo("2026-11-16T10:22:56+08:00");
        org.assertj.core.api.Assertions.assertThat(plan.path("totalDurationSeconds").asInt()).isEqualTo(4976);
        org.assertj.core.api.Assertions.assertThat(plan.path("totalWalkingMeters").asDouble())
                .isEqualTo(3127.07);
        org.assertj.core.api.Assertions.assertThat(plan.path("transferCount").asInt()).isEqualTo(1);
        org.assertj.core.api.Assertions.assertThat(plan.path("costYuan").asDouble()).isEqualTo(5.0);

        JsonNode campusSegment = plan.path("segments").get(0);
        org.assertj.core.api.Assertions.assertThat(campusSegment.path("sequence").asInt()).isEqualTo(1);
        org.assertj.core.api.Assertions.assertThat(campusSegment.path("mode").asText())
                .isEqualTo("CAMPUS_WALK");
        org.assertj.core.api.Assertions.assertThat(campusSegment.path("distanceMeters").asDouble())
                .isEqualTo(879.07);
        org.assertj.core.api.Assertions.assertThat(campusSegment.path("durationSeconds").asInt())
                .isEqualTo(664);
        org.assertj.core.api.Assertions.assertThat(campusSegment.path("coordinateSystem").asText())
                .isEqualTo("WGS84");
        org.assertj.core.api.Assertions.assertThat(campusSegment.path("fromPoint").path("pointId").asText())
                .isEqualTo("osm_node_5167087319");
        org.assertj.core.api.Assertions.assertThat(campusSegment.path("toPoint").path("pointId").asText())
                .isEqualTo(EXIT_POINT);
        org.assertj.core.api.Assertions.assertThat(campusSegment.path("geometry").path("type").asText())
                .isEqualTo("LineString");
        org.assertj.core.api.Assertions.assertThat(
                campusSegment.path("geometry").path("coordinates").size() > 2).isTrue();

        org.assertj.core.api.Assertions.assertThat(plan.path("segments").get(1).path("mode").asText())
                .isEqualTo("WALK");
        assertThat(plan.path("segments").get(1).path("geometry").path("coordinates").size()).isEqualTo(2);
        JsonNode metro = plan.path("segments").get(2);
        org.assertj.core.api.Assertions.assertThat(metro.path("mode").asText()).isEqualTo("METRO");
        org.assertj.core.api.Assertions.assertThat(metro.path("lineName").asText())
                .isEqualTo("地铁2号线");
        org.assertj.core.api.Assertions.assertThat(metro.path("coordinateSystem").asText())
                .isEqualTo("GCJ-02");

        // 同一查询重复执行 planId 稳定；不同查询（改终点）planId 不同。
        JsonNode second = postJourney(requestBody(LIBRARY, TIENS, DEPARTURE, "RECOMMENDED"));
        org.assertj.core.api.Assertions.assertThat(second.path("plans").get(0).path("planId").asText())
                .isEqualTo(plan.path("planId").asText());
        org.assertj.core.api.Assertions.assertThat(plan.path("planId").asText())
                .matches("plan_[0-9a-f]{16}");
    }

    @Test
    void eastGateLinkJoinsKnownAmapStartWithoutChangingReportedTotals() throws Exception {
        stubProviderPlans(List.of(recordedPlan(List.of(103.993263, 30.769054))));
        JsonNode plan = postJourney(requestBody(LIBRARY, TIENS, DEPARTURE, "RECOMMENDED"))
                .path("plans").get(0);
        JsonNode exit = plan.path("gateExitPoint");
        JsonNode cityWalk = plan.path("segments").get(1);
        assertThat(cityWalk.path("fromPoint")).isEqualTo(exit);
        var gcj = CoordinateConverter.toGcj02(new TransitPoint(EXIT_POINT, exit.path("longitude").asDouble(),
                exit.path("latitude").asDouble(), exit.path("coordinateSystem").asText()));
        JsonNode coordinates = cityWalk.path("geometry").path("coordinates");
        assertThat(coordinates).isEqualTo(objectMapper.valueToTree(List.of(
                List.of(gcj.longitude(), gcj.latitude()),
                List.of(103.993268, 30.769058),
                List.of(103.993264, 30.769058),
                List.of(103.993263, 30.769054),
                List.of(103.9945, 30.7561))));
        assertThat(plan.path("sources").toString()).contains(EastGateWalkLink.SOURCE);
        assertThat(cityWalk.path("distanceMeters").asDouble()).isEqualTo(250);
        assertThat(cityWalk.path("durationSeconds").asInt()).isEqualTo(180);
        assertThat(plan.path("totalWalkingMeters").asDouble()).isEqualTo(3127.07);
        assertThat(plan.path("totalDurationSeconds").asInt()).isEqualTo(4976);
    }

    @Test
    void preferencesRankRealCampusCandidatesAndReturnAtMostThree() throws Exception {
        // 同一校门（固定返回东门方案）下的四条城市方案，乘车序列互不相同。
        stubProviderPlans(List.of(
                cityPlan("line_7", "SUBWAY", 3300, 2400, 2),
                cityPlan("line_2", "SUBWAY", 3500, 2000, 1),
                cityPlan("line_6", "SUBWAY", 3900, 1800, 1),
                cityPlan("bus_311", "BUS", 3700, 2100, 0)));

        // 总耗时 = 接驳 664 秒 + 取整等待 56 秒 + 城市段；总步行 = 879.07 米 + 城市步行。
        JsonNode recommended = postJourney(requestBody(LIBRARY, TIENS, DEPARTURE, "RECOMMENDED"))
                .path("plans");
        org.assertj.core.api.Assertions.assertThat(recommended.size()).isEqualTo(3);
        org.assertj.core.api.Assertions.assertThat(durations(recommended))
                .containsExactly(4020, 4220, 4420);
        org.assertj.core.api.Assertions.assertThat(walking(recommended))
                .containsExactly(3279.07, 2879.07, 2979.07);
        org.assertj.core.api.Assertions.assertThat(lineIds(recommended))
                .containsExactly(List.of("line_7"), List.of("line_2"), List.of("bus_311"));

        JsonNode lessWalking = postJourney(requestBody(LIBRARY, TIENS, DEPARTURE, "LESS_WALKING"))
                .path("plans");
        org.assertj.core.api.Assertions.assertThat(lessWalking.size()).isEqualTo(3);
        org.assertj.core.api.Assertions.assertThat(durations(lessWalking))
                .containsExactly(4620, 4220, 4420);
        org.assertj.core.api.Assertions.assertThat(walking(lessWalking))
                .containsExactly(2679.07, 2879.07, 2979.07);
        org.assertj.core.api.Assertions.assertThat(lineIds(lessWalking))
                .containsExactly(List.of("line_6"), List.of("line_2"), List.of("bus_311"));

        JsonNode fewerTransfers =
                postJourney(requestBody(LIBRARY, TIENS, DEPARTURE, "FEWER_TRANSFERS")).path("plans");
        org.assertj.core.api.Assertions.assertThat(fewerTransfers.size()).isEqualTo(3);
        org.assertj.core.api.Assertions.assertThat(durations(fewerTransfers))
                .containsExactly(4420, 4620, 4220);
        org.assertj.core.api.Assertions.assertThat(walking(fewerTransfers))
                .containsExactly(2979.07, 2679.07, 2879.07);
        org.assertj.core.api.Assertions.assertThat(lineIds(fewerTransfers))
                .containsExactly(List.of("bus_311"), List.of("line_6"), List.of("line_2"));

        // 排序入口把请求偏好透传给提供方，比较基于本次实际获得的候选。
        verify(transitProvider, times(GATE_COUNT)).search(any(TransitPoint.class), any(TransitPoint.class),
                any(OffsetDateTime.class), eq(TransitPreference.RECOMMENDED));
        verify(transitProvider, times(GATE_COUNT)).search(any(TransitPoint.class), any(TransitPoint.class),
                any(OffsetDateTime.class), eq(TransitPreference.LESS_WALKING));
        verify(transitProvider, times(GATE_COUNT)).search(any(TransitPoint.class), any(TransitPoint.class),
                any(OffsetDateTime.class), eq(TransitPreference.FEWER_TRANSFERS));
    }

    @Test
    void duplicateRideSequencesAreMergedBeforeTheThreePlanLimit() throws Exception {
        // 5 条城市方案中有 2 条乘车序列相同（line_2 同向同站），去重后剩 4 条再取前三条。
        stubProviderPlans(List.of(
                cityPlan("line_2", "SUBWAY", 3500, 2000, 1),
                cityPlan("line_2", "SUBWAY", 3400, 2300, 1),
                cityPlan("line_6", "SUBWAY", 3900, 1800, 1),
                cityPlan("line_7", "SUBWAY", 3300, 2400, 2),
                cityPlan("bus_311", "BUS", 3700, 2100, 0)));

        JsonNode recommended = postJourney(requestBody(LIBRARY, TIENS, DEPARTURE, "RECOMMENDED"))
                .path("plans");
        org.assertj.core.api.Assertions.assertThat(recommended.size()).isEqualTo(3);
        org.assertj.core.api.Assertions.assertThat(durations(recommended))
                .containsExactly(4020, 4120, 4420);
        org.assertj.core.api.Assertions.assertThat(walking(recommended))
                .containsExactly(3279.07, 3179.07, 2979.07);
        org.assertj.core.api.Assertions.assertThat(lineIds(recommended))
                .containsExactly(List.of("line_7"), List.of("line_2"), List.of("bus_311"));

        // 重复查询的 planId 与顺序稳定。
        JsonNode repeated = postJourney(requestBody(LIBRARY, TIENS, DEPARTURE, "RECOMMENDED"))
                .path("plans");
        org.assertj.core.api.Assertions.assertThat(planIds(repeated))
                .isEqualTo(planIds(recommended));

        JsonNode lessWalking = postJourney(requestBody(LIBRARY, TIENS, DEPARTURE, "LESS_WALKING"))
                .path("plans");
        org.assertj.core.api.Assertions.assertThat(lessWalking.size()).isEqualTo(3);
        org.assertj.core.api.Assertions.assertThat(durations(lessWalking))
                .containsExactly(4620, 4220, 4420);
        org.assertj.core.api.Assertions.assertThat(walking(lessWalking))
                .containsExactly(2679.07, 2879.07, 2979.07);
        org.assertj.core.api.Assertions.assertThat(lineIds(lessWalking))
                .containsExactly(List.of("line_6"), List.of("line_2"), List.of("bus_311"));
    }

    @Test
    void shuffledProviderOrderKeepsPlanIdsAndTopThreeStable() throws Exception {
        // 四条指标完全相同的路线：上游仅交换返回顺序时，planId 与前三名集合不得漂移。
        List<TransitPlan> candidates = List.of(
                cityPlan("line_2", "SUBWAY", 3500, 2000, 1),
                cityPlan("line_6", "SUBWAY", 3500, 2000, 1),
                cityPlan("line_7", "SUBWAY", 3500, 2000, 1),
                cityPlan("bus_311", "BUS", 3500, 2000, 1));
        stubProviderPlans(candidates);
        JsonNode forward = postJourney(requestBody(LIBRARY, TIENS, DEPARTURE, "RECOMMENDED"))
                .path("plans");

        stubProviderPlans(candidates.reversed());
        JsonNode reversed = postJourney(requestBody(LIBRARY, TIENS, DEPARTURE, "RECOMMENDED"))
                .path("plans");

        org.assertj.core.api.Assertions.assertThat(forward.size()).isEqualTo(3);
        org.assertj.core.api.Assertions.assertThat(planIds(reversed)).isEqualTo(planIds(forward));
        org.assertj.core.api.Assertions.assertThat(lineIds(reversed)).isEqualTo(lineIds(forward));
    }

    @Test
    void providerEmptyRouteReturns200NoRoute() throws Exception {
        when(transitProvider.search(any(TransitPoint.class), any(TransitPoint.class),
                any(OffsetDateTime.class), any(TransitPreference.class)))
                .thenReturn(new TransitSearchResult("AMAP",
                        OffsetDateTime.parse("2026-11-16T01:20:00Z"),
                        OffsetDateTime.parse(DEPARTURE), OffsetDateTime.parse(DEPARTURE), 0,
                        TransitStatus.NO_ROUTE, List.of()));

        JsonNode body = postJourney(requestBody(LIBRARY, TIENS, DEPARTURE, "RECOMMENDED"));

        org.assertj.core.api.Assertions.assertThat(body.path("status").asText()).isEqualTo("NO_ROUTE");
        org.assertj.core.api.Assertions.assertThat(body.path("plans").size()).isZero();
    }

    @Test
    void unknownDestinationReturns404WithErrorBody() throws Exception {
        mockMvc.perform(post("/api/journeys")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody(LIBRARY, "C99", DEPARTURE, "RECOMMENDED")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PLACE_NOT_FOUND"))
                .andExpect(jsonPath("$.requestId").isNotEmpty())
                .andExpect(jsonPath("$.retryable").value(false));
    }

    @Test
    void cityPlaceAsOriginReturns422() throws Exception {
        mockMvc.perform(post("/api/journeys")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody(TIENS, TIENS, DEPARTURE, "RECOMMENDED")))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("CAMPUS_CONNECTOR_UNAVAILABLE"));
    }

    @Test
    void campusPlaceAsDestinationReturns422() throws Exception {
        mockMvc.perform(post("/api/journeys")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody(LIBRARY, LIBRARY, DEPARTURE, "RECOMMENDED")))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("PLACE_UNAVAILABLE"));
    }

    @Test
    void pendingCampusPlaceReturns422NotRoutable() throws Exception {
        mockMvc.perform(post("/api/journeys")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody("swjtu_org_342", TIENS, DEPARTURE, "RECOMMENDED")))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("PLACE_NOT_ROUTABLE"));
    }

    @Test
    void invalidDepartureTimeReturns400WithDistinctCode() throws Exception {
        mockMvc.perform(post("/api/journeys")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody(LIBRARY, TIENS, "2026-11-16 09:00", "RECOMMENDED")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("DEPARTURE_TIME_INVALID"));
    }

    @Test
    void invalidPreferenceReturns400() throws Exception {
        mockMvc.perform(post("/api/journeys")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody(LIBRARY, TIENS, DEPARTURE, "FASTEST")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PREFERENCE"));
    }

    @Test
    void providerIsCalledWithGateExitPointAndCityDeparture() throws Exception {
        postJourney(requestBody(LIBRARY, TIENS, DEPARTURE, "RECOMMENDED"));

        org.mockito.ArgumentCaptor<TransitPoint> origin =
                org.mockito.ArgumentCaptor.forClass(TransitPoint.class);
        org.mockito.ArgumentCaptor<OffsetDateTime> departure =
                org.mockito.ArgumentCaptor.forClass(OffsetDateTime.class);
        verify(transitProvider, times(GATE_COUNT)).search(origin.capture(), any(TransitPoint.class),
                departure.capture(), any(TransitPreference.class));
        List<String> points = origin.getAllValues().stream().map(TransitPoint::pointId).toList();
        assertThat(points).containsExactlyInAnyOrder(EXIT_POINT, "osm_node_11668769188", "osm_node_2178309445",
                "osm_node_2178323767", "osm_node_8386702126", "osm_node_10058069707");
        assertThat(origin.getAllValues()).extracting(TransitPoint::coordinateSystem).containsOnly("WGS84");
        assertThat(departure.getAllValues().get(points.indexOf(EXIT_POINT)))
                .isEqualTo(OffsetDateTime.parse("2026-11-16T09:11:04+08:00"));
    }

    @Test
    void westGateCanWinWhenItHasTheShortestFullJourney() throws Exception {
        stubProviderPlansByGate(point -> List.of(point.pointId().equals("osm_node_11668769188")
                ? cityPlan("west-metro", "SUBWAY", 1200, 450, 0)
                : cityPlan("other-metro", "SUBWAY", 3600, 1000, 1)));
        JsonNode result = postJourney(requestBody(LIBRARY, TIENS, DEPARTURE, "RECOMMENDED"));
        JsonNode best = result.path("plans").get(0);
        assertThat(best.path("gateId").asText()).isEqualTo("campus_gate_west");
        assertThat(best.path("segments").get(0).path("toPoint")).isEqualTo(best.path("gateExitPoint"));
        assertThat(result.has("warnings")).isFalse();
    }

    @Test
    void restoredResultsKeepQueryFailuresAndDropLegacyGateNotices() throws Exception {
        String snapshot = """
                {"warnings":[
                  "西门、西南门按项目试用规则视为开放，实际通行以现场为准。",
                  "西门的城市段查询失败（PROVIDER_ERROR）",
                  "西南门的历史地图数据曾标记门锁，现场锁闭时请改走其他校门。"
                ]}
                """;
        assertThat(objectMapper.readValue(snapshot, JourneyResponse.class).warnings())
                .containsExactly("西门的城市段查询失败（PROVIDER_ERROR）");
        assertThat(objectMapper.readValue(snapshot, MeetingRestaurantService.Reply.class).warnings())
                .containsExactly("西门的城市段查询失败（PROVIDER_ERROR）");
    }

    @Test
    void meetingFiltersBothSidesBeforeChoosingTheFastestMetroRoutes() throws Exception {
        TransitPlan bus = cityPlan("bus", "BUS", 400, 200, 0);
        TransitPlan shuttle = meetingCandidate("地铁接驳线", "普通公交线路", 500, 4_000);
        TransitPlan secondBus = cityPlan("another-bus", "BUS", 600, 300, 0);
        TransitPlan campusMetro = meetingCandidate("地铁2号线", "地铁线路", 2_100, 19_000);
        TransitPlan cityMetro = meetingCandidate("地铁2号线", "地铁线路", 1_500, 12_000);
        stubProviderPlansByGate(point -> {
            if (EXIT_POINT.equals(point.pointId())) {
                return List.of(bus, shuttle, secondBus, campusMetro);
            }
            return "osm_node_5616916019".equals(point.pointId())
                    ? List.of(bus, shuttle, secondBus, cityMetro) : List.of();
        });

        JsonNode reply = postMeeting();
        assertThat(reply.path("status").asText()).isEqualTo("SUCCEEDED");
        JsonNode campusPlan = reply.path("campusPlan");
        JsonNode cityPlan = reply.path("cityPlan");
        assertThat(campusPlan.path("gateId").asText()).isEqualTo("campus_gate_east");
        assertThat(campusPlan.path("segments").get(0).path("mode").asText()).isEqualTo("CAMPUS_WALK");
        assertThat(lineIds(List.of(campusPlan, cityPlan))).containsExactly(
                List.of("地铁2号线"), List.of("地铁2号线"));
        assertThat(campusPlan.path("totalDurationSeconds").asInt()).isEqualTo(2_815);
        assertThat(cityPlan.path("totalDurationSeconds").asInt()).isEqualTo(1_555);
        assertThat(reply.path("durationDifferenceSeconds").asInt()).isEqualTo(1_260);
        assertThat(reply.path("distanceDifferenceMeters").decimalValue()).isEqualByComparingTo("7879.07");

        JsonNode normalJourney = postJourney(requestBody(LIBRARY, "C02", DEPARTURE, "RECOMMENDED"));
        assertThat(lineIds(normalJourney.path("plans")).getFirst()).containsExactly("bus");
    }

    @Test
    void meetingOmitsDifferencesWhenOnlyOneSideHasATimedMetroRoute() throws Exception {
        TransitPlan timed = meetingCandidate("地铁2号线", "地铁线路", 1_500, 12_000);
        TransitPlan untimed = meetingCandidate("地铁6号线", "地铁线路", null, 9_000);
        TransitPlan bus = cityPlan("bus", "BUS", 600, 300, 0);
        stubProviderPlansByGate(point -> "osm_node_5616916019".equals(point.pointId())
                ? List.of(timed) : List.of(bus, untimed));

        JsonNode reply = postMeeting();
        assertThat(reply.path("status").asText()).isEqualTo("PARTIAL");
        assertThat(reply.path("campusPlan").isNull()).isTrue();
        assertThat(reply.path("cityPlan").path("totalDurationSeconds").asInt()).isEqualTo(1_555);
        assertThat(reply.path("durationDifferenceSeconds").isNull()).isTrue();
        assertThat(reply.path("distanceDifferenceMeters").isNull()).isTrue();
        assertThat(reply.path("warnings").toString()).contains("校园起点");

        stubProviderPlansByGate(point -> List.of(bus, untimed));
        JsonNode noRoute = postMeeting();
        assertThat(noRoute.path("status").asText()).isEqualTo("NO_ROUTE");
        assertThat(noRoute.path("warnings").toString()).contains("校园起点", "城市起点");
    }

    @Test
    void recommendsBalancedRestaurantsInArrivalOrderAndReusesTheCampusGate() throws Exception {
        stubRestaurantRoutes(false);
        JsonNode reply = postRestaurantRecommendations();
        assertThat(reply.path("status").asText()).isEqualTo("SUCCEEDED");
        List<JsonNode> recommendations = reply.path("restaurants").valueStream().toList();
        assertThat(recommendations).extracting(item -> item.path("restaurant").path("id").asText())
                .containsExactly("amap:HOTPOTA", "amap:HOTPOTB");
        assertThat(recommendations).extracting(item -> item.path("durationDifferenceSeconds").asInt())
                .containsExactly(120, 110);
        assertThat(recommendations).extracting(item -> item.path("campusPlan").path("gateId").asText())
                .containsOnly("campus_gate_east");
        assertThat(recommendations).allSatisfy(item -> {
            assertThat(item.path("withinTarget").asBoolean()).isTrue();
            assertThat(item.path("cityPlan").path("departureTime"))
                    .isEqualTo(item.path("campusPlan").path("departureTime"));
            assertThat(item.path("cityPlan").path("destinationId"))
                    .isEqualTo(item.path("campusPlan").path("destinationId"));
        });
        verify(transitProvider, times(GATE_COUNT + 8)).search(any(), any(), any(), any());
    }

    @Test
    void coffeeRecommendationKeepsBothRoutesWhenOneStationSearchFails() throws Exception {
        stubRestaurantRoutes(false);
        FAIL_NEXT_STATION_SEARCH.set(true);
        mockMvc.perform(post("/api/decision-making/recommend").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "campusOriginId", LIBRARY, "cityOriginId", "C03",
                                "departureTime", DEPARTURE, "category", "COFFEE"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.restaurants[0].campusPlan.destinationId").value("amap:COFFEEA"))
                .andExpect(jsonPath("$.restaurants[0].cityPlan.destinationId").value("amap:COFFEEA"))
                .andExpect(jsonPath("$.warnings[0]").value("部分候选地铁站搜索未完成，已使用可用候选"));
    }

    @Test
    void recommendsClosestGapWhenNoRestaurantMeetsTheTarget() throws Exception {
        stubRestaurantRoutes(true);
        JsonNode reply = postRestaurantRecommendations();
        assertThat(reply.path("status").asText()).isEqualTo("BEST_EFFORT");
        assertThat(reply.path("restaurants").size()).isEqualTo(1);
        assertThat(reply.path("restaurants").get(0).path("restaurant").path("id").asText())
                .isEqualTo("amap:HOTPOTC");
        assertThat(reply.path("restaurants").get(0).path("withinTarget").asBoolean()).isFalse();
    }

    @ParameterizedTest
    @CsvSource({"COFFEE,咖啡厅,咖啡馆", "MALL,购物中心,商场"})
    void assistantReturnsThreeBalancedPlacesInTheRequestedCategory(String category, String name, String keyword)
            throws Exception {
        stubRestaurantRoutes(false);
        if ("MALL".equals(category)) {
            RATE_LIMIT_NEXT_MALL_SEARCH.set(true);
        }
        doReturn(true).when(assistantProperties).isConfigured();
        when(assistantModel.complete(any())).thenReturn(new ToolCallingResponse(null, List.of(
                new ModelToolCall("meeting-1", "recommend_meeting", """
                        {"campusOrigin":"图书馆","cityOrigin":"成都东客站","category":"%s"}
                        """.formatted(category)))));
        String message = "我在图书馆，对方从成都东客站出发，找个" + keyword + "见面，路上时间差不多";
        MvcResult result = mockMvc.perform(post("/api/assistant/query")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("message", message))))
                .andExpect(status().isOk()).andReturn();
        JsonNode reply = objectMapper.readTree(result.getResponse().getContentAsString());
        assertThat(reply.path("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(reply.path("answer").asText()).contains("甲" + name, "乙" + name, "丙" + name)
                .doesNotContain("丁" + name, "非目标类别");
        assertThat(reply.path("meeting").path("category").asText()).isEqualTo(category);
        assertThat(reply.path("meeting").path("restaurants").valueStream().toList()).allSatisfy(item -> {
            assertThat(item.path("durationDifferenceSeconds").asInt()).isLessThanOrEqualTo(600);
            assertThat(item.path("campusPlan").path("segments").toString()).contains("\"mode\":\"METRO\"");
            assertThat(item.path("cityPlan").path("segments").toString()).contains("\"mode\":\"METRO\"");
        }).hasSize(3);
    }

    @Test
    void assistantSearchesBeforeUsingAnUnconfirmedDestination() throws Exception {
        doReturn(true).when(assistantProperties).isConfigured();
        when(assistantModel.complete(any())).thenReturn(
                new ToolCallingResponse(null, List.of(
                        new ModelToolCall("unconfirmed", "plan_journey", "{\"destinationId\":\"C01\"}"))),
                new ToolCallingResponse(null, List.of(
                        new ModelToolCall("library", "search_places", "{\"keyword\":\"图书馆\",\"scope\":\"CAMPUS\"}"),
                        new ModelToolCall("chunxi", "search_places", "{\"keyword\":\"春熙路\",\"scope\":\"CITY\"}"),
                        new ModelToolCall("route", "plan_journey", "{}"))));

        mockMvc.perform(post("/api/assistant/query").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("message", "从图书馆去春熙路"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.toolCalls[0].status").value("PLACE_LOOKUP_REQUIRED"))
                .andExpect(jsonPath("$.conditions.destinationId").value("C02"))
                .andExpect(jsonPath("$.journey.plans[0].destinationId").value("C02"));
        verify(transitProvider, times(GATE_COUNT)).search(any(), any(), any(), any());
    }

    private void stubRestaurantRoutes(boolean longGap) {
        when(transitProvider.search(any(TransitPoint.class), any(TransitPoint.class),
                any(OffsetDateTime.class), any(TransitPreference.class))).thenAnswer(invocation -> {
            TransitPoint origin = invocation.getArgument(0);
            TransitPoint destination = invocation.getArgument(1);
            OffsetDateTime departure = invocation.getArgument(2);
            OffsetDateTime rounded = departure.truncatedTo(ChronoUnit.MINUTES).plusMinutes(1);
            int wait = (int) (rounded.toEpochSecond() - departure.toEpochSecond());
            boolean campusGate = EXIT_POINT.equals(origin.pointId());
            List<TransitPlan> plans = List.of();
            String target = destination.pointId();
            if (campusGate || ("osm_node_5616916019".equals(origin.pointId()) && !target.contains("HOTPOTD"))) {
                int duration;
                if (target.contains("COFFEE") || target.contains("MALL")) {
                    duration = (campusGate ? 1_000 : 1_550) + 20 * (target.charAt(target.length() - 1) - 'A');
                } else if (target.contains("OTHER")) {
                    duration = campusGate ? 500 : 1_100;
                } else {
                    duration = target.contains("HOTPOTA") ? (campusGate ? 600 : longGap ? 20 : 1_140)
                            : target.contains("HOTPOTB") ? (campusGate ? 800 : longGap ? 20 : 1_350)
                            : target.contains("HOTPOTC") ? (campusGate ? 400 : 200)
                            : target.contains("HOTPOTD") ? 620 : 3_600;
                }
                plans = List.of(meetingCandidate("地铁2号线", "地铁线路", duration, 10_000));
            }
            return new TransitSearchResult("AMAP", departure, departure, rounded, wait,
                    plans.isEmpty() ? TransitStatus.NO_ROUTE : TransitStatus.OK, plans);
        });
    }

    private JsonNode postRestaurantRecommendations() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/decision-making/recommend")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"campusOriginId":"%s","cityOriginId":"C03","departureTime":"%s"}
                                """.formatted(LIBRARY, DEPARTURE)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private static TransitPlan meetingCandidate(String lineName, String lineType, Integer duration, int distance) {
        TransitLine line = new TransitLine(lineName, lineName, lineType, null, "上车站",
                "下车站", null, null, null, "TEST_AMAP");
        TransitSegment walk = new TransitSegment("WALK", 120, 180, null, null, List.of(), null, "TEST_AMAP");
        TransitSegment ride = new TransitSegment("SUBWAY", null, null, "上车站", "下车站",
                List.of(line), null, "TEST_AMAP");
        return new TransitPlan(duration, 180, 0, null, List.of(walk, ride), "TEST_AMAP", distance);
    }

    private JsonNode postMeeting() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/decision-making/compare")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"campusOriginId":"%s","cityOriginId":"C03","destinationId":"C02",
                                 "departureTime":"2026-11-16T09:00:05+08:00"}
                                """.formatted(LIBRARY)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    /**
     * W1-13 验收 C：模型配置缺失时 assistant 接口返回 MODEL_NOT_CONFIGURED，
     * 普通行程查询仍按原链路独立工作，不受模型失败影响。
     */
    @Test
    void modelFailureDoesNotAffectJourneyQuery() throws Exception {
        mockMvc.perform(post("/api/assistant/tool-check")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"请调用工具查看当前服务信息\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("MODEL_NOT_CONFIGURED"));

        JsonNode body = postJourney(requestBody(LIBRARY, TIENS, DEPARTURE, "RECOMMENDED"));

        org.assertj.core.api.Assertions.assertThat(body.path("status").asText())
                .isEqualTo("SUCCEEDED");
        org.assertj.core.api.Assertions.assertThat(body.path("plans").size()).isEqualTo(1);
        JsonNode segments = body.path("plans").get(0).path("segments");
        org.assertj.core.api.Assertions.assertThat(segments.size()).isEqualTo(3);
        org.assertj.core.api.Assertions.assertThat(segments.get(0).path("mode").asText())
                .isEqualTo("CAMPUS_WALK");
        org.assertj.core.api.Assertions.assertThat(segments.get(2).path("mode").asText())
                .isEqualTo("METRO");
    }

    private JsonNode postJourney(String requestJson) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/journeys")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestJson))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private static List<Integer> durations(JsonNode plans) {
        List<Integer> result = new ArrayList<>();
        for (JsonNode plan : plans) {
            result.add(plan.path("totalDurationSeconds").asInt());
        }
        return result;
    }

    private static List<Double> walking(JsonNode plans) {
        List<Double> result = new ArrayList<>();
        for (JsonNode plan : plans) {
            result.add(plan.path("totalWalkingMeters").asDouble());
        }
        return result;
    }

    private static List<String> planIds(JsonNode plans) {
        List<String> result = new ArrayList<>();
        for (JsonNode plan : plans) {
            result.add(plan.path("planId").asText());
        }
        return result;
    }

    /** 每条方案按分段顺序列出实际乘车线路 ID，用于区分不同乘车序列。 */
    private static List<List<String>> lineIds(Iterable<JsonNode> plans) {
        List<List<String>> result = new ArrayList<>();
        for (JsonNode plan : plans) {
            List<String> ids = new ArrayList<>();
            for (JsonNode segment : plan.path("segments")) {
                if (segment.hasNonNull("lineId")) {
                    ids.add(segment.path("lineId").asText());
                }
            }
            result.add(ids);
        }
        return result;
    }

    /** 构造一条城市方案：步行段 + 单线路乘车段；时长与步行米数用于验证排序维度。 */
    private static TransitPlan cityPlan(String lineId, String type, int durationSeconds,
                                       int walkingMeters, int transferCount) {
        TransitSegment walk = new TransitSegment("WALK", 180, 250, null, null, List.of(), null,
                "AMAP_V3_TRANSIT_INTEGRATED");
        TransitLine line = new TransitLine(lineId + "线", lineId, type, "往测试方向", "测试上车站",
                "测试下车站", durationSeconds, 8, null, "AMAP_V3_TRANSIT_INTEGRATED");
        TransitSegment ride = new TransitSegment(type, durationSeconds, null, "测试上车站",
                "测试下车站", List.of(line), null, "AMAP_V3_TRANSIT_INTEGRATED");
        return new TransitPlan(durationSeconds, walkingMeters, transferCount,
                new BigDecimal("5.00"), List.of(walk, ride), "AMAP_V3_TRANSIT_INTEGRATED");
    }

    private static String requestBody(String originId, String destinationId, String departureTime,
                                      String preference) {
        return "{\"originId\":\"" + originId + "\",\"destinationId\":\"" + destinationId
                + "\",\"departureTime\":\"" + departureTime + "\",\"preference\":\""
                + preference + "\"}";
    }

    /** W1-06 真实高德调用记录中的第一方案：4256 秒 / 2248 米 / 换乘 1 次 / 5 元。 */
    private static TransitPlan recordedPlan() {
        return recordedPlan(List.of(103.9931, 30.7558));
    }

    private static TransitPlan recordedPlan(List<Double> walkStart) {
        TransitGeometry walkGeometry = new TransitGeometry("GCJ-02", List.of(
                walkStart, List.of(103.9945, 30.7561)));
        TransitSegment walk = new TransitSegment("WALK", 180, 250, null, null, List.of(),
                walkGeometry, "AMAP_V3_TRANSIT_INTEGRATED");
        TransitGeometry metroGeometry = new TransitGeometry("GCJ-02", List.of(
                List.of(103.9945, 30.7561), List.of(104.0633, 30.6598)));
        TransitLine line = new TransitLine("地铁2号线", "line_2", "SUBWAY", "往龙泉驿方向",
                "犀浦", "天府广场", 3800, 8, metroGeometry, "AMAP_V3_TRANSIT_INTEGRATED");
        TransitSegment subway = new TransitSegment("SUBWAY", 3800, null, "犀浦", "天府广场",
                List.of(line), metroGeometry, "AMAP_V3_TRANSIT_INTEGRATED");
        return new TransitPlan(4256, 2248, 1, new BigDecimal("5.00"), List.of(walk, subway),
                "AMAP_V3_TRANSIT_INTEGRATED");
    }
}
