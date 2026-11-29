package cn.swjtu.zhixing.journey;

import java.time.OffsetDateTime;
import java.util.List;

public record LatestDepartureResponse(
        String requestId,
        OffsetDateTime arriveBy,
        int bufferMinutes,
        int stepMinutes,
        int maxSamples,
        OffsetDateTime searchFrom,
        OffsetDateTime latestFeasibleDeparture,
        boolean laterSamplesVerified,
        boolean sampleBudgetExhausted,
        int providerCalls,
        long elapsedMillis,
        List<Sample> samples) {

    public record Sample(OffsetDateTime departureTime, String status, List<JourneyPlan> plans,
                         List<String> warnings) {
    }
}
