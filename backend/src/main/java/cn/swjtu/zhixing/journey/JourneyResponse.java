package cn.swjtu.zhixing.journey;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * POST /api/journeys 成功响应（无方案时也是 HTTP 200 + {@link JourneyStatus#NO_ROUTE}）。
 *
 * <p>{@code warnings} 记录部分查询失败或影响结果的缺失数据；全部查询失败返回对应 HTTP 错误。
 * {@code campusDataVersion} 同时标识地点数据与接驳数据版本，
 * 格式为 {@code places=<版本>;connectors=<版本>}。</p>
 */
public record JourneyResponse(
        String requestId,
        JourneyStatus status,
        List<JourneyPlan> plans,
        OffsetDateTime queriedAt,
        String campusDataVersion,
        String provider,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> warnings) {

    public static final String METRO_FALLBACK = "未查到纯地铁方案，已显示其他交通方案。";

    public JourneyResponse {
        plans = plans == null ? List.of() : List.copyOf(plans);
        warnings = withoutLegacyGateNotices(warnings);
    }

    static List<String> withoutLegacyGateNotices(List<String> warnings) {
        if (warnings == null) {
            return List.of();
        }
        // 历史会话的 JSON 快照仍可能含有旧版校门提示。
        return warnings.stream()
                .filter(message -> !message.contains("按项目试用规则视为开放"))
                .filter(message -> !message.startsWith("西南门的历史地图数据曾标记门锁"))
                .toList();
    }
}
