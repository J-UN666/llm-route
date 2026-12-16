package cn.swjtu.zhixing.journey;

import cn.swjtu.zhixing.campus.CampusConnector;
import cn.swjtu.zhixing.campus.GeoPosition;
import cn.swjtu.zhixing.campus.OnlinePlaceException;
import cn.swjtu.zhixing.campus.PlaceCandidate;
import cn.swjtu.zhixing.campus.PlaceService;
import cn.swjtu.zhixing.journey.JourneyService.JourneyPair;
import cn.swjtu.zhixing.journey.JourneyService.MeetingOrigins;
import cn.swjtu.zhixing.serviceconfig.PersonalServices.Credentials;
import cn.swjtu.zhixing.transit.CoordinateConverter;
import cn.swjtu.zhixing.transit.TransitPoint;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** 从两人起点出发，搜索地铁站周边可会合的地点。 */
@Service
public class MeetingRestaurantService {
    private static final Logger log = LoggerFactory.getLogger(MeetingRestaurantService.class);
    private static final List<Double> SEARCH_FRACTIONS = List.of(0.50, 0.35, 0.65);
    private static final int STATION_RADIUS_METERS = 1_800;
    private static final int RESTAURANT_RADIUS_METERS = 800;
    private static final int MAX_CAMPUS_GATES = 2;
    private static final int MAX_RESTAURANT_CANDIDATES = 6;
    private static final int MAX_RECOMMENDATIONS = 3;
    private static final int TARGET_GAP_SECONDS = 10 * 60;
    private static final int RESTAURANT_CONCURRENCY = 3;
    private static final int ROUTE_CONCURRENCY = 5;
    private static final int PLACE_CONCURRENCY = 3;
    private static final int PLACE_STAGE_SECONDS = 7;
    private static final int ROUTE_BUDGET_SECONDS = 22;
    private static final int REQUEST_BUDGET_SECONDS = 48;
    private static final int PLACE_RETRY_DELAY_MILLIS = 1_100;

    private static final Comparator<Recommendation> ARRIVAL_ORDER = Comparator
            .comparingInt(Recommendation::latestArrivalSeconds)
            .thenComparingInt(Recommendation::durationDifferenceSeconds)
            .thenComparing(item -> item.restaurant().id());
    private static final Comparator<Recommendation> GAP_ORDER = Comparator
            .comparingInt(Recommendation::durationDifferenceSeconds)
            .thenComparing(ARRIVAL_ORDER);

    private final JourneyService journeys;
    private final PlaceService places;

    MeetingRestaurantService(JourneyService journeys, PlaceService places) {
        this.journeys = journeys;
        this.places = places;
    }

    public Reply recommend(Request request, Credentials credentials) {
        String requestId = JourneyIds.requestId();
        if (request == null || request.campusOriginId() == null || request.campusOriginId().isBlank()
                || request.cityOriginId() == null || request.cityOriginId().isBlank()) {
            throw new JourneyApiException(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER",
                    "请提供校园起点和城市起点", false, requestId);
        }
        OffsetDateTime departure = request.departureTime() == null || request.departureTime().isBlank()
                ? journeys.now().truncatedTo(ChronoUnit.SECONDS)
                : JourneyService.parseDeparture(request.departureTime(), requestId);
        Category category = request.category() == null ? Category.HOT_POT : request.category();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(REQUEST_BUDGET_SECONDS);
        var executor = Executors.newVirtualThreadPerTaskExecutor();
        try {
            return executor.submit(() -> recommend(request, category, departure, credentials, requestId, deadline))
                    .get(REQUEST_BUDGET_SECONDS, TimeUnit.SECONDS);
        } catch (TimeoutException ex) {
            throw new JourneyApiException(HttpStatus.GATEWAY_TIMEOUT, "PROVIDER_TIMEOUT",
                    "会合地点查询超时，请重试", true, requestId);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new JourneyApiException(HttpStatus.GATEWAY_TIMEOUT, "PROVIDER_TIMEOUT",
                    "会合地点查询中断", true, requestId);
        } catch (ExecutionException ex) {
            if (ex.getCause() instanceof RuntimeException failure) {
                throw failure;
            }
            throw new IllegalStateException("会合地点查询失败", ex.getCause());
        } finally {
            executor.shutdownNow();
        }
    }

    private Reply recommend(Request request, Category category, OffsetDateTime departure,
                            Credentials credentials, String requestId, long deadline) {
        long started = System.nanoTime();
        MeetingOrigins origins = journeys.prepareMeetingOrigins(request.campusOriginId().strip(),
                request.cityOriginId().strip(), departure, credentials, requestId);
        log.debug("meeting requestId={} stage=reference elapsedMs={}", requestId, elapsedMillis(started));
        List<CampusConnector> gates = selectCampusGates(origins);
        var warnings = new LinkedHashSet<>(origins.reference().warnings());
        long discoveryStarted = System.nanoTime();
        List<PlaceCandidate> restaurants = discoverPlaces(origins, category, credentials, requestId, deadline, warnings);
        log.debug("meeting requestId={} stage=places elapsedMs={} candidates={}",
                requestId, elapsedMillis(discoveryStarted), restaurants.size());
        if (restaurants.isEmpty()) {
            warnings.add("候选地铁站附近未搜到可算路的" + category.label());
            return new Reply(requestId, departure, Status.NO_CANDIDATES, TARGET_GAP_SECONDS,
                    List.of(), List.copyOf(warnings), category);
        }

        long evaluationStarted = System.nanoTime();
        List<Recommendation> evaluated = evaluate(restaurants, origins, gates, departure, credentials, requestId,
                deadline, warnings);
        log.debug("meeting requestId={} stage=routes elapsedMs={} evaluated={}",
                requestId, elapsedMillis(evaluationStarted), evaluated.size());
        List<Recommendation> balanced = evaluated.stream().filter(Recommendation::withinTarget)
                .sorted(ARRIVAL_ORDER).limit(MAX_RECOMMENDATIONS).toList();
        if (!balanced.isEmpty()) {
            return new Reply(requestId, departure, Status.SUCCEEDED, TARGET_GAP_SECONDS,
                    balanced, List.copyOf(warnings), category);
        }
        List<Recommendation> closest = evaluated.stream().min(GAP_ORDER).stream().toList();
        Status status = closest.isEmpty() ? Status.NO_ROUTES : Status.BEST_EFFORT;
        warnings.add(closest.isEmpty() ? "候选地点中未查到双方都可达的地铁加步行方案"
                : "本次已比较的地点中，双方耗时差均超过 10 分钟");
        return new Reply(requestId, departure, status, TARGET_GAP_SECONDS, closest, List.copyOf(warnings), category);
    }

    private static long elapsedMillis(long started) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
    }

    private List<PlaceCandidate> discoverPlaces(MeetingOrigins origins, Category category,
                                                Credentials credentials, String requestId, long deadline,
                                                LinkedHashSet<String> warnings) {
        var stations = new LinkedHashMap<String, PlaceCandidate>();
        List<Callable<List<PlaceCandidate>>> stationSearches = SEARCH_FRACTIONS.stream()
                .<Callable<List<PlaceCandidate>>>map(fraction -> () ->
                        searchAround(approximatePoint(origins, fraction), "地铁站", "150500",
                                STATION_RADIUS_METERS, credentials, requestId))
                .toList();
        for (var nearby : searchPlaces(stationSearches, "候选地铁站", requestId, deadline, warnings)) {
            nearby.stream().filter(PlaceCandidate::routingReady)
                    .filter(place -> place.category().contains("地铁站") && !place.category().contains("出入口"))
                    .filter(place -> !stations.containsKey(place.id()))
                    .findFirst().ifPresent(place -> stations.put(place.id(), place));
        }
        List<Callable<List<PlaceCandidate>>> restaurantSearches = stations.values().stream()
                .<Callable<List<PlaceCandidate>>>map(station -> () -> searchAround(point(station.routingPosition()),
                        category.keyword, category.types, RESTAURANT_RADIUS_METERS, credentials, requestId).stream()
                        .filter(PlaceCandidate::routingReady).filter(category::matches).toList())
                .toList();
        var nearStations = searchPlaces(restaurantSearches, category.label(), requestId, deadline, warnings);

        // 轮流从各站取店，保持搜索范围多样，并按高德 POI ID 去重。
        var restaurants = new LinkedHashMap<String, PlaceCandidate>();
        int largestCount = nearStations.stream().mapToInt(List::size).max().orElse(0);
        for (int index = 0; index < largestCount; index++) {
            for (List<PlaceCandidate> nearby : nearStations) {
                if (index < nearby.size()) {
                    PlaceCandidate restaurant = nearby.get(index);
                    restaurants.putIfAbsent(restaurant.id(), restaurant);
                }
                if (restaurants.size() == MAX_RESTAURANT_CANDIDATES) {
                    return List.copyOf(restaurants.values());
                }
            }
        }
        return List.copyOf(restaurants.values());
    }

    private List<List<PlaceCandidate>> searchPlaces(List<Callable<List<PlaceCandidate>>> searches, String label,
                                                    String requestId, long deadline, LinkedHashSet<String> warnings) {
        if (searches.isEmpty()) return List.of();
        var executor = Executors.newFixedThreadPool(PLACE_CONCURRENCY, Thread.ofVirtual().factory());
        List<List<PlaceCandidate>> results = new ArrayList<>();
        JourneyApiException firstFailure = null;
        try {
            for (var future : executor.invokeAll(searches, remainingNanos(deadline, PLACE_STAGE_SECONDS),
                    TimeUnit.NANOSECONDS)) {
                if (future.isCancelled()) {
                    if (firstFailure == null) {
                        firstFailure = new JourneyApiException(HttpStatus.GATEWAY_TIMEOUT, "PLACE_SEARCH_TIMEOUT",
                                "高德地点服务响应超时，请重试", true, requestId);
                    }
                    continue;
                }
                try {
                    results.add(future.get());
                } catch (ExecutionException ex) {
                    if (!(ex.getCause() instanceof OnlinePlaceException failure)) {
                        if (ex.getCause() instanceof RuntimeException runtime) throw runtime;
                        throw new IllegalStateException("会合地点搜索失败", ex.getCause());
                    }
                    if (!failure.retryable()) throw placeFailure(failure, requestId);
                    if (firstFailure == null) firstFailure = placeFailure(failure, requestId);
                }
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new JourneyApiException(HttpStatus.GATEWAY_TIMEOUT, "PROVIDER_TIMEOUT", "会合地点查询中断", true, requestId);
        } finally {
            executor.shutdownNow();
        }
        if (results.isEmpty() && firstFailure != null) throw firstFailure;
        if (firstFailure != null) warnings.add("部分" + label + "搜索未完成，已使用可用候选");
        return results;
    }

    private static JourneyApiException placeFailure(OnlinePlaceException failure, String requestId) {
        return new JourneyApiException(failure.status(), failure.code(), failure.getMessage(),
                failure.retryable(), requestId);
    }

    private static long remainingNanos(long deadline, int stageSeconds) {
        // 给组装部分结果和取消未完成任务留出时间。
        return Math.max(0, Math.min(TimeUnit.SECONDS.toNanos(stageSeconds),
                deadline - System.nanoTime() - TimeUnit.SECONDS.toNanos(1)));
    }

    private List<PlaceCandidate> searchAround(TransitPoint center, String keyword, String types, int radius,
                                              Credentials credentials, String requestId) {
        long started = System.nanoTime();
        try {
            return places.searchAround(center, keyword, types, radius, credentials);
        } catch (OnlinePlaceException ex) {
            if (!"PLACE_SEARCH_RATE_LIMITED".equals(ex.code())) {
                throw ex;
            }
            try {
                Thread.sleep(PLACE_RETRY_DELAY_MILLIS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new JourneyApiException(HttpStatus.GATEWAY_TIMEOUT, "PROVIDER_TIMEOUT",
                        "会合地点查询中断", true, requestId);
            }
            return places.searchAround(center, keyword, types, radius, credentials);
        } finally {
            log.debug("meeting requestId={} stage=around types={} elapsedMs={}",
                    requestId, types, elapsedMillis(started));
        }
    }

    private List<Recommendation> evaluate(List<PlaceCandidate> restaurants, MeetingOrigins origins,
                                          List<CampusConnector> gates, OffsetDateTime departure, Credentials credentials,
                                          String requestId, long deadline, LinkedHashSet<String> warnings) {
        var routes = Executors.newFixedThreadPool(ROUTE_CONCURRENCY, Thread.ofVirtual().factory());
        List<Callable<JourneyPair>> tasks = restaurants.stream()
                .<Callable<JourneyPair>>map(restaurant -> () ->
                        journeys.planMetroPair(origins, restaurant, gates, departure, credentials, requestId, routes))
                .toList();
        List<Recommendation> recommendations = new ArrayList<>();
        JourneyApiException firstFailure = null;
        var executor = Executors.newFixedThreadPool(RESTAURANT_CONCURRENCY, Thread.ofVirtual().factory());
        try {
            var searches = executor.invokeAll(tasks, remainingNanos(deadline, ROUTE_BUDGET_SECONDS), TimeUnit.NANOSECONDS);
            for (int index = 0; index < searches.size(); index++) {
                var search = searches.get(index);
                PlaceCandidate restaurant = restaurants.get(index);
                if (search.isCancelled()) {
                    if (firstFailure == null) {
                        firstFailure = new JourneyApiException(HttpStatus.GATEWAY_TIMEOUT, "PROVIDER_TIMEOUT",
                                "餐厅候选算路超时", true, requestId);
                    }
                    warnings.add(restaurant.name() + "的路线查询超时");
                    continue;
                }
                try {
                    JourneyPair pair = search.get();
                    warnings.addAll(pair.campus().warnings());
                    warnings.addAll(pair.city().warnings());
                    if (pair.campus().plans().isEmpty() || pair.city().plans().isEmpty()) {
                        continue;
                    }
                    JourneyPlan campus = pair.campus().plans().getFirst();
                    JourneyPlan city = pair.city().plans().getFirst();
                    int gap = Math.abs(campus.totalDurationSeconds() - city.totalDurationSeconds());
                    int latest = Math.max(campus.totalDurationSeconds(), city.totalDurationSeconds());
                    recommendations.add(new Recommendation(restaurant, campus, city, gap, latest, gap <= TARGET_GAP_SECONDS));
                } catch (ExecutionException ex) {
                    if (!(ex.getCause() instanceof JourneyApiException routeFailure)) {
                        throw new IllegalStateException("餐厅候选算路失败", ex.getCause());
                    }
                    if (firstFailure == null) {
                        firstFailure = routeFailure;
                    }
                    warnings.add(restaurant.name() + "的路线查询失败（" + routeFailure.code() + "）");
                }
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new JourneyApiException(HttpStatus.GATEWAY_TIMEOUT, "PROVIDER_TIMEOUT", "路线查询中断", true, requestId);
        } finally {
            executor.shutdownNow();
            routes.shutdownNow();
        }
        if (recommendations.isEmpty() && firstFailure != null) {
            throw firstFailure;
        }
        return recommendations;
    }

    private static List<CampusConnector> selectCampusGates(MeetingOrigins origins) {
        // 同一参考进站站点选到站步行最短的校门，餐厅评估复用这些校园接驳段。
        var bestByStation = new LinkedHashMap<String, JourneyPlan>();
        for (JourneyPlan plan : origins.reference().plans()) {
            String station = plan.segments().stream().filter(segment -> "METRO".equals(segment.mode()))
                    .map(JourneySegment::boardingStation).filter(name -> name != null && !name.isBlank())
                    .findFirst().orElse(plan.gateId());
            bestByStation.merge(station, plan, (first, second) ->
                    accessSeconds(first) <= accessSeconds(second) ? first : second);
        }
        List<String> selectedGateIds = bestByStation.values().stream()
                .sorted(Comparator.comparingInt(MeetingRestaurantService::accessSeconds))
                .map(JourneyPlan::gateId).distinct().limit(MAX_CAMPUS_GATES).toList();
        if (selectedGateIds.isEmpty()) {
            return List.of(origins.connectors().getFirst());
        }
        return origins.connectors().stream().filter(connector -> selectedGateIds.contains(connector.gateId())).toList();
    }

    private static int accessSeconds(JourneyPlan plan) {
        return plan.segments().stream().takeWhile(segment -> !"METRO".equals(segment.mode()))
                .map(JourneySegment::durationSeconds).filter(seconds -> seconds != null)
                .mapToInt(Integer::intValue).sum();
    }

    private static TransitPoint approximatePoint(MeetingOrigins origins, double fraction) {
        List<JourneyPlan> reference = origins.reference().plans();
        if (!reference.isEmpty()) {
            List<JourneySegment> legs = reference.getFirst().segments().stream()
                    .filter(segment -> segment.geometry() != null && segment.geometry().coordinates().size() >= 2)
                    .toList();
            if (legs.stream().anyMatch(segment -> "METRO".equals(segment.mode()))) {
                double remaining = fraction * legs.stream().mapToDouble(MeetingRestaurantService::estimatedSeconds).sum();
                for (JourneySegment leg : legs) {
                    double seconds = estimatedSeconds(leg);
                    if (seconds > 0 && remaining <= seconds) {
                        return along(leg.geometry(), remaining / seconds);
                    }
                    remaining -= seconds;
                }
            }
        }
        TransitPoint campus = CoordinateConverter.toGcj02(point(origins.campus().routingPosition()));
        TransitPoint city = CoordinateConverter.toGcj02(point(origins.city().routingPosition()));
        return interpolate(List.of(campus.longitude(), campus.latitude()), List.of(city.longitude(), city.latitude()),
                "GCJ-02", fraction);
    }

    private static double estimatedSeconds(JourneySegment segment) {
        Integer seconds = segment.durationSeconds();
        if (seconds != null && seconds > 0) {
            return seconds;
        }
        // 仅用于定位搜索区间，推荐结果的耗时由实际双人路线给出。
        double speedMetersPerSecond = "METRO".equals(segment.mode()) ? 9.0 : 1.3;
        return length(segment.geometry().coordinates()) / speedMetersPerSecond;
    }

    private static TransitPoint along(JourneyGeometry geometry, double fraction) {
        List<List<Double>> points = geometry.coordinates();
        double remaining = length(points) * fraction;
        for (int index = 1; index < points.size(); index++) {
            List<Double> from = points.get(index - 1);
            List<Double> to = points.get(index);
            double distance = distance(from, to);
            if (distance > 0 && remaining <= distance) {
                return interpolate(from, to, geometry.coordinateSystem(), remaining / distance);
            }
            remaining -= distance;
        }
        return interpolate(points.getLast(), points.getLast(), geometry.coordinateSystem(), 0);
    }

    private static double length(List<List<Double>> points) {
        double meters = 0;
        for (int index = 1; index < points.size(); index++) {
            meters += distance(points.get(index - 1), points.get(index));
        }
        return meters;
    }

    private static double distance(List<Double> from, List<Double> to) {
        double latitudeRadians = Math.toRadians((from.get(1) + to.get(1)) / 2);
        return 111_195 * Math.hypot((to.get(0) - from.get(0)) * Math.cos(latitudeRadians), to.get(1) - from.get(1));
    }

    private static TransitPoint interpolate(List<Double> from, List<Double> to, String coordinateSystem, double fraction) {
        return new TransitPoint("meeting-search", from.get(0) + (to.get(0) - from.get(0)) * fraction,
                from.get(1) + (to.get(1) - from.get(1)) * fraction, coordinateSystem);
    }

    private static TransitPoint point(GeoPosition position) {
        return new TransitPoint(position.pointId(), position.longitude(), position.latitude(), position.coordinateSystem());
    }

    public enum Category {
        HOT_POT("火锅店", "火锅", "050000"),
        COFFEE("咖啡馆", "", "050500"),
        MALL("商场", "", "060100");

        private final String label;
        private final String keyword;
        private final String types;

        Category(String label, String keyword, String types) {
            this.label = label;
            this.keyword = keyword;
            this.types = types;
        }

        public String label() {
            return label;
        }

        private boolean matches(PlaceCandidate place) {
            String type = place.category();
            return switch (this) {
                case HOT_POT -> type.startsWith("餐饮服务") && (place.name().contains("火锅") || type.contains("火锅"));
                case COFFEE -> type.startsWith("餐饮服务") && (type.contains("咖啡厅") || type.contains("咖啡馆"));
                case MALL -> type.startsWith("购物服务") && (type.contains("商场") || type.contains("购物中心"));
            };
        }
    }

    public record Request(String campusOriginId, String cityOriginId, String departureTime, Category category) {}

    public enum Status { SUCCEEDED, BEST_EFFORT, NO_CANDIDATES, NO_ROUTES }

    public record Recommendation(PlaceCandidate restaurant, JourneyPlan campusPlan, JourneyPlan cityPlan,
                                 int durationDifferenceSeconds, int latestArrivalSeconds, boolean withinTarget) {}

    public record Reply(String requestId, OffsetDateTime departureTime, Status status, int targetDifferenceSeconds,
                        List<Recommendation> restaurants, List<String> warnings, Category category) {
        public Reply {
            warnings = JourneyResponse.withoutLegacyGateNotices(warnings);
        }
    }
}
