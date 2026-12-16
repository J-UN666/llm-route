package cn.swjtu.zhixing.campus;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import cn.swjtu.zhixing.TestDataRoot;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/** 使用项目当前的团队确认演示接驳验证 HTTP 200；禁行、关闭与待核实情况由独立夹具覆盖。 */
@SpringBootTest(properties = "spring.datasource.url=")
@AutoConfigureMockMvc
class CampusConnectorControllerTests {

    private static final String LIBRARY = "osm_way_1098786977";
    private static final String DORMITORY = "osm_way_1099340057";
    private static final String EAST = "$.connectors[?(@.gateId == 'campus_gate_east')]";
    private static final String DEPARTURE = "2026-11-15T09:00:00+08:00";

    @DynamicPropertySource
    static void campusDataRoot(DynamicPropertyRegistry registry) {
        registry.add("campus.data-root", () -> TestDataRoot.repoRoot().toString());
    }

    @Autowired
    private MockMvc mockMvc;

    @Test
    void libraryReturnsTeamConfirmedConnector() throws Exception {
        mockMvc.perform(get("/api/campus/connectors")
                        .param("originId", LIBRARY).param("departureTime", DEPARTURE))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dataVersion").value("2026-12-14.1"))
                .andExpect(jsonPath("$.connectors", hasSize(6)))
                .andExpect(jsonPath(EAST + ".id", contains("connector_library_east_gate")))
                .andExpect(jsonPath(EAST + ".verificationStatus", contains("APPLICATION_VERIFIED")))
                .andExpect(jsonPath(EAST + ".verificationMethod", contains(containsString("团队确认"))))
                .andExpect(jsonPath(EAST + ".originPoint.positionRole", contains("building_external_access_point")))
                .andExpect(jsonPath(EAST + ".gateExitPoint.pointId", contains("osm_node_13469658219")))
                .andExpect(jsonPath(EAST + ".walkMeters", contains(879.07)))
                .andExpect(jsonPath(EAST + ".durationSeconds", contains(664)))
                .andExpect(jsonPath(EAST + ".missingEvidence", contains(hasSize(0))));
    }

    @Test
    void dormitoryReturnsTeamConfirmedConnector() throws Exception {
        mockMvc.perform(get("/api/campus/connectors")
                        .param("originId", DORMITORY).param("departureTime", DEPARTURE))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.connectors", hasSize(6)))
                .andExpect(jsonPath(EAST + ".id", contains("connector_dorm1_east_gate")))
                .andExpect(jsonPath(EAST + ".walkMeters", contains(1807.87)))
                .andExpect(jsonPath(EAST + ".durationSeconds", contains(1369)))
                .andExpect(jsonPath(EAST + ".accessRules.pedestrianAccess", contains("PERMITTED")));
    }

    @Test
    void repeatedRequestsReturnIdenticalBodies() throws Exception {
        MvcResult first = mockMvc.perform(get("/api/campus/connectors")
                        .param("originId", LIBRARY)
                        .param("departureTime", DEPARTURE))
                .andExpect(status().isOk()).andReturn();
        MvcResult second = mockMvc.perform(get("/api/campus/connectors")
                        .param("originId", LIBRARY)
                        .param("departureTime", DEPARTURE))
                .andExpect(status().isOk()).andReturn();
        String firstBody = first.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        String secondBody = second.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        org.assertj.core.api.Assertions.assertThat(secondBody).isEqualTo(firstBody);
    }

    @Test
    void unknownPlaceReturns404() throws Exception {
        mockMvc.perform(get("/api/campus/connectors")
                        .param("originId", "unknown_origin_id")
                        .param("departureTime", DEPARTURE))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PLACE_NOT_FOUND"));
    }

    @Test
    void gateOriginReturns422WithExplicitOriginKind() throws Exception {
        mockMvc.perform(get("/api/campus/connectors")
                        .param("originId", "campus_gate_east")
                        .param("departureTime", DEPARTURE))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("NO_APPROVED_CONNECTOR"))
                .andExpect(jsonPath("$.originId").value("campus_gate_east"))
                .andExpect(jsonPath("$.originKind").value("GATE"))
                .andExpect(jsonPath("$.message", containsString("不是校园起点")));
    }

    @Test
    void cityOriginReturns422WithExplicitOriginKind() throws Exception {
        mockMvc.perform(get("/api/campus/connectors")
                        .param("originId", "C01")
                        .param("departureTime", DEPARTURE))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("NO_APPROVED_CONNECTOR"))
                .andExpect(jsonPath("$.originKind").value("CITY"));
    }

    @Test
    void missingOriginIdReturns400() throws Exception {
        mockMvc.perform(get("/api/campus/connectors").param("departureTime", DEPARTURE))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ORIGIN_ID"));
    }

    @Test
    void missingDepartureTimeReturns400() throws Exception {
        mockMvc.perform(get("/api/campus/connectors").param("originId", LIBRARY))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_DEPARTURE_TIME"));
    }

    @Test
    void invalidDepartureTimeReturns400WithFormatHint() throws Exception {
        mockMvc.perform(get("/api/campus/connectors")
                        .param("originId", LIBRARY)
                        .param("departureTime", "2026-11-15 09:00"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_DEPARTURE_TIME"))
                .andExpect(jsonPath("$.message", containsString("%2B")));
    }
}
