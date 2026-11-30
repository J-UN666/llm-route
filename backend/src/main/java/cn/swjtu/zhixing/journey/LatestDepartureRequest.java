package cn.swjtu.zhixing.journey;

public record LatestDepartureRequest(
        String originId,
        String destinationId,
        String preference,
        String arriveBy,
        String searchFrom,
        Integer bufferMinutes,
        Integer stepMinutes,
        Integer maxSamples) {
}
