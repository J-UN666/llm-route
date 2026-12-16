package cn.swjtu.zhixing.journey;

import cn.swjtu.zhixing.serviceconfig.PersonalServices.Credentials;
import cn.swjtu.zhixing.transit.TransitSearchRequest;
import cn.swjtu.zhixing.campus.CampusConnector;
import cn.swjtu.zhixing.campus.CampusConnectorDataLoadException;
import cn.swjtu.zhixing.campus.CampusConnectorGeometry;
import cn.swjtu.zhixing.campus.CampusConnectorPoint;
import cn.swjtu.zhixing.campus.CampusConnectorSegment;
import cn.swjtu.zhixing.campus.CampusConnectorService;
import cn.swjtu.zhixing.campus.GeoPosition;
import cn.swjtu.zhixing.campus.OnlinePlaceException;
import cn.swjtu.zhixing.campus.PlaceCandidate;
import cn.swjtu.zhixing.campus.PlaceDataLoadException;
import cn.swjtu.zhixing.campus.PlaceKind;
import cn.swjtu.zhixing.campus.PlaceNotFoundException;
import cn.swjtu.zhixing.campus.PlaceService;
import cn.swjtu.zhixing.transit.AmapRoadProvider;
import cn.swjtu.zhixing.transit.TransitErrorCode;
import cn.swjtu.zhixing.transit.TransitGeometry;
import cn.swjtu.zhixing.transit.TransitLine;
import cn.swjtu.zhixing.transit.TransitPlan;
import cn.swjtu.zhixing.transit.TransitPoint;
import cn.swjtu.zhixing.transit.TransitPreference;
import cn.swjtu.zhixing.transit.TransitProvider;
import cn.swjtu.zhixing.transit.TransitSearchResult;
import cn.swjtu.zhixing.transit.TransitSegment;
import cn.swjtu.zhixing.transit.TransitStatus;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * 普通行程组合服务：校园步行接驳 + 城市公共交通段 → {@link JourneyPlan}。
 *
 * <p>表单（W1-07）与后续模型（W1-11+）共用 {@link #plan(JourneyRequest)} 这一个入口，
 * 输入校验、请求标识、错误映射都放在这里，控制器只负责 HTTP 边界。</p>
 *
 * <p>组合口径（见 docs/api.md 与 W1-08 任务卡）：</p>
 * <ul>
 *   <li>城市段起点固定为接驳的实际出校点 {@code gateExitPoint}，与校园步行段终点同一点；</li>
 *   <li>{@code cityDepartureTime = 请求出发时刻 + 接驳 durationSeconds}；</li>
 *   <li>{@code providerDepartureTime} 使用城市提供方取整后的出发时刻，{@code roundingWaitSeconds}
 *       取其等待秒数；城市段耗时已包含到站步行，组合时只累加一次；</li>
 *   <li>{@code arrivalTime = providerDepartureTime + 城市段 durationSeconds}，
 *       {@code totalDurationSeconds = arrivalTime - departureTime}；</li>
 *   <li>费用未知、步行距离未知、几何缺失均保留 {@code null}（不填 0、不猜值）；</li>
 *   <li>多出校点部分城市段查询失败时只展示成功候选并写入 {@code warnings}，
 *       全部失败才返回对应错误状态。</li>
 *   <li>成功候选统一交给 {@link JourneyPlanRanking} 处理（W1-09）：按实际出校点与乘车段
 *       序列去重、按请求偏好排序（未知指标排在已知值之后）、最多返回三条；比较只针对
 *       本次查询实际获得的候选，不足三条时如实返回实际数量。</li>
 * </ul>
 */
@Service
public class JourneyService {

    private static final Logger log = LoggerFactory.getLogger(JourneyService.class);

    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");
    private static final String CAMPUS_WALK = "CAMPUS_WALK";
    private static final String CAMPUS_COORDINATE_SYSTEM = "WGS84";
    private static final int CAMPUS_TRANSIT_CONCURRENCY = 3;
    private static final Duration CAMPUS_TRANSIT_BUDGET = Duration.ofSeconds(20);
    private static final Duration MEETING_REFERENCE_BUDGET = Duration.ofSeconds(14);
    private static final int MODE_CONCURRENCY = 3;
    private static final int MODE_DEADLINE_SECONDS = 40;
    private static final Set<String> SUPPORTED_COORDINATE_SYSTEMS =
            Set.of("WGS84", "WGS-84", "GCJ-02", "GCJ02");

    private final PlaceService placeService;
    private final CampusConnectorService connectorService;
    private final TransitProvider transitProvider;
    private final Clock clock;
    private final long campusTransitBudgetNanos;

    /**
     * 候选整理策略：{@code LEGACY} 为原字典序，{@code PARETO} 为多准则前沿。
     * 默认保持 {@code LEGACY}，避免改变既有接口行为；用
     * {@code JOURNEY_RANKING_MODE=PARETO} 或 {@code journey.ranking.mode=PARETO} 切换。
     */
    @Value("${journey.ranking.mode:LEGACY}")
    private String rankingMode = "LEGACY";

    /** Spring 使用的构造器。 */
    @Autowired
    public JourneyService(PlaceService placeService,
                          CampusConnectorService connectorService,
                          TransitProvider transitProvider) {
        this(placeService, connectorService, transitProvider, Clock.systemUTC());
    }

    /** 可控时钟的测试构造器。 */
    public JourneyService(PlaceService placeService,
                          CampusConnectorService connectorService,
                          TransitProvider transitProvider,
                          Clock clock) {
        this(placeService, connectorService, transitProvider, clock, CAMPUS_TRANSIT_BUDGET);
    }

    JourneyService(PlaceService placeService, CampusConnectorService connectorService,
                   TransitProvider transitProvider, Clock clock, Duration campusTransitBudget) {
        this.placeService = placeService;
        this.connectorService = connectorService;
        this.transitProvider = transitProvider;
        this.clock = clock == null ? Clock.systemUTC() : clock;
        this.campusTransitBudgetNanos = campusTransitBudget.toNanos();
    }

    /**
     * 查询一次普通行程。校验失败抛 {@link JourneyApiException}（由控制器异常处理器转 HTTP 错误），
     * 有效但无候选返回 HTTP 200 语义的 {@link JourneyStatus#NO_ROUTE} 空方案列表。
     */
    public JourneyResponse plan(JourneyRequest request) {
        return plan(request, (Credentials) null);
    }

    public JourneyResponse plan(JourneyRequest request, Credentials credentials) {
        return plan(request, credentials, PlaceKind.CAMPUS);
    }

    /** 为会合推荐查询城市内路线，例如从成都东站到一家餐厅。 */
    public JourneyResponse planCity(JourneyRequest request, Credentials credentials) {
        return plan(request, credentials, PlaceKind.CITY);
    }

    private JourneyResponse plan(JourneyRequest request, Credentials credentials, PlaceKind originKind) {
        String requestId = JourneyIds.requestId();
        long startedAt = System.nanoTime();
        try {
            requireAmapCredentials(credentials, requestId);
            JourneyResponse response = plan(request, requestId, credentials, originKind, null, null);
            log.info("journey requestId={} status={} provider={} elapsedMs={} warnings={}", requestId,
                    response.status(), response.provider(), TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt),
                    response.warnings().size());
            return response;
        } catch (JourneyApiException ex) {
            log.info("journey requestId={} status=FAILED code={} elapsedMs={}", requestId, ex.causeCode(),
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt));
            throw ex;
        }
    }

    JourneyPair planMetroPair(String campusOriginId, String cityOriginId, String destinationId,
                              OffsetDateTime departure, Credentials credentials, String requestId) {
        requireAmapCredentials(credentials, requestId);
        OffsetDateTime queriedAt = now();
        // 只解析一次共同终点。先校验双方起点和终点，再向高德请求路线。
        PlaceCandidate destination = loadPlace(destinationId, "终点", requestId, credentials);
        RoutePlaces campus = validatePlaces(loadPlace(campusOriginId, "校园起点", requestId, credentials),
                destination, PlaceKind.CAMPUS, requestId);
        RoutePlaces city = validatePlaces(loadPlace(cityOriginId, "城市起点", requestId, credentials),
                destination, PlaceKind.CITY, requestId);
        var selection = new TransitSelection(TransitPreference.RECOMMENDED, true, null);
        return new JourneyPair(
                planRoute(campusOriginId, campus, departure, selection, credentials, requestId, queriedAt, null, null),
                planRoute(cityOriginId, city, departure, selection, credentials, requestId, queriedAt, null, null));
    }

    MeetingOrigins prepareMeetingOrigins(String campusOriginId, String cityOriginId, OffsetDateTime departure,
                                         Credentials credentials, String requestId) {
        requireAmapCredentials(credentials, requestId);
        PlaceCandidate campus = loadPlace(campusOriginId, "校园起点", requestId, credentials);
        PlaceCandidate city = loadPlace(cityOriginId, "城市起点", requestId, credentials);
        RoutePlaces reference = validatePlaces(campus, city, PlaceKind.CAMPUS, requestId);
        List<CampusConnector> connectors = campusConnectors(campusOriginId, campus.name(), departure, requestId, false);
        var pacer = new TransitPacer();
        var referenceSelection = new TransitSelection(TransitPreference.RECOMMENDED, true, pacer,
                System.nanoTime() + MEETING_REFERENCE_BUDGET.toNanos());
        JourneyResponse route;
        try {
            route = planCampusRoute(reference, connectors, departure, referenceSelection, credentials,
                    requestId, now(), null, null);
        } catch (JourneyApiException failure) {
            if (!failure.retryable() || Thread.currentThread().isInterrupted()) throw failure;
            // 参考路线只用于缩小搜索范围；候选地点仍须取得双方的真实路线。
            route = new JourneyResponse(requestId, JourneyStatus.NO_ROUTE, List.of(), now(),
                    campusDataVersion(requestId), null, List.of("参考路线暂不可用，按两处起点之间的范围搜索会合地点"));
        }
        var selection = new TransitSelection(TransitPreference.RECOMMENDED, true, pacer);
        return new MeetingOrigins(campus, city, connectors, route, selection);
    }

    JourneyPair planMetroPair(MeetingOrigins origins, PlaceCandidate restaurant, List<CampusConnector> connectors,
                              OffsetDateTime departure, Credentials credentials, String requestId,
                              ExecutorService executor) {
        RoutePlaces campus = validatePlaces(origins.campus(), restaurant, PlaceKind.CAMPUS, requestId);
        RoutePlaces city = validatePlaces(origins.city(), restaurant, PlaceKind.CITY, requestId);
        TransitSelection selection = origins.selection();
        OffsetDateTime queriedAt = now();
        Future<JourneyResponse> cityRoute = executor.submit(() -> planCityRoute(city.origin(), city.destination(),
                city.cityOriginPoint(), city.destinationPoint(), departure, selection, credentials, requestId, queriedAt));
        try {
            JourneyResponse campusRoute = planCampusRoute(campus, connectors, departure, selection, credentials,
                    requestId, queriedAt, null, executor);
            return new JourneyPair(campusRoute, cityRoute.get());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new JourneyApiException(HttpStatus.GATEWAY_TIMEOUT, "PROVIDER_TIMEOUT", "会合路线查询中断", true, requestId);
        } catch (ExecutionException ex) {
            if (ex.getCause() instanceof RuntimeException failure) throw failure;
            throw new IllegalStateException("城市出发方路线查询失败", ex.getCause());
        } finally {
            cityRoute.cancel(true);
        }
    }

    JourneyModes.Reply planModes(JourneyModes.Request request, Credentials credentials, AmapRoadProvider roadProvider) {
        String requestId = JourneyIds.requestId();
        requireAmapCredentials(credentials, requestId);
        if (request == null) {
            throw new JourneyApiException(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER", "请求体不能为空", false, requestId);
        }
        String originId = requireText(request.originId(), "起点 originId", requestId);
        String destinationId = requireText(request.destinationId(), "终点 destinationId", requestId);
        OffsetDateTime departure = parseDeparture(request.departureTime(), requestId);
        OffsetDateTime queriedAt = now();
        RoutePlaces places = validatePlaces(loadPlace(originId, "起点", requestId, credentials),
                loadPlace(destinationId, "终点", requestId, credentials), PlaceKind.CAMPUS, requestId);
        var resolution = resolveConnectors(originId, departure, requestId, true);
        List<CampusConnector> gates = modeGates(resolution, request.gateId(), requestId);
        String dataVersion = campusDataVersion(requestId);
        List<String> warnings = new ArrayList<>();
        List<ProviderFailure> failures = new ArrayList<>();
        var bestByMode = new EnumMap<JourneyModes.Mode, JourneyPlan>(JourneyModes.Mode.class);
        String provider = null;
        var order = JourneyPlanRanking.orderFor(TransitPreference.RECOMMENDED);

        List<ModeLookup> lookups = new ArrayList<>();
        for (CampusConnector gate : gates) {
            validateConnector(gate, requestId);
            TransitPoint from = toTransitPoint(gate.gateExitPoint(), "实际出校点", requestId);
            OffsetDateTime exitTime = departure.plusSeconds(gate.durationSeconds());
            for (JourneyModes.Mode mode : JourneyModes.Mode.values()) {
                lookups.add(new ModeLookup(gate, mode, from, exitTime));
            }
        }
        List<Future<TransitSearchResult>> searches = queryModes(lookups, places.destinationPoint(),
                credentials, roadProvider, requestId);
        for (int index = 0; index < lookups.size(); index++) {
            ModeLookup lookup = lookups.get(index);
            Future<TransitSearchResult> search = searches.get(index);
            TransitSearchResult result = search.state() == Future.State.SUCCESS ? search.resultNow() : null;
            if (result == null || (result.errorCode() != null && result.errorCode() != TransitErrorCode.NO_ROUTE)) {
                TransitErrorCode code = result != null ? result.errorCode() : search.isCancelled()
                        ? TransitErrorCode.NETWORK_TIMEOUT : TransitErrorCode.PROVIDER_ERROR;
                String detail = result == null ? "未完成高德路线查询" : result.errorMessage();
                failures.add(new ProviderFailure(lookup.gate().gateId(), code, detail));
                warnings.add(lookup.gate().gateName() + "的" + lookup.mode().label + "路线查询失败（" + code + "）");
                continue;
            }
            if (result.status() != TransitStatus.OK) {
                continue;
            }
            for (TransitPlan cityPlan : result.plans()) {
                if (cityPlan.durationSeconds() == null
                        || (lookup.mode() == JourneyModes.Mode.METRO && !metroOnly(cityPlan))) {
                    continue;
                }
                JourneyPlan candidate = buildPlan(places.origin(), places.destination(), lookup.gate(), result,
                        cityPlan, departure, queriedAt, dataVersion);
                JourneyPlan current = bestByMode.get(lookup.mode());
                if (current == null || order.compare(candidate, current) < 0) {
                    bestByMode.put(lookup.mode(), candidate);
                    provider = result.provider();
                }
            }
        }
        if (bestByMode.isEmpty() && !failures.isEmpty()) {
            throw mapAllFailures(failures, requestId, credentials != null);
        }
        // 每类独立取全程最快的结果，缺少某类时仍可展示其他可用路线。
        List<JourneyModes.Plan> plans = new ArrayList<>();
        for (JourneyModes.Mode mode : JourneyModes.Mode.values()) {
            JourneyPlan plan = bestByMode.get(mode);
            if (plan != null) {
                plans.add(new JourneyModes.Plan(mode, plan));
            } else {
                warnings.add(mode == JourneyModes.Mode.METRO
                        ? "高德候选中暂无可用的地铁加步行方案" : "暂无可用的" + mode.label + "方案");
            }
        }
        JourneyModes.Status status = plans.isEmpty() ? JourneyModes.Status.NO_ROUTE
                : plans.size() == JourneyModes.Mode.values().length ? JourneyModes.Status.SUCCEEDED
                : JourneyModes.Status.PARTIAL;
        return new JourneyModes.Reply(requestId, status, provider, List.copyOf(plans), List.copyOf(warnings));
    }

    private List<Future<TransitSearchResult>> queryModes(List<ModeLookup> lookups, TransitPoint destination,
                                                        Credentials credentials, AmapRoadProvider roads,
                                                        String requestId) {
        String key = credentials == null ? null : credentials.amapKey();
        List<Callable<TransitSearchResult>> tasks = lookups.stream()
                .<Callable<TransitSearchResult>>map(lookup -> () -> switch (lookup.mode()) {
                    case TAXI -> roads.search(AmapRoadProvider.Mode.TAXI, lookup.from(), destination, lookup.exitTime(), key);
                    case METRO -> searchTransit(lookup.from(), destination, lookup.exitTime(),
                            TransitPreference.RECOMMENDED, credentials);
                    case WALK -> roads.search(AmapRoadProvider.Mode.WALK, lookup.from(), destination, lookup.exitTime(), key);
                }).toList();
        // 三类交替查询并设总时限，让单类高德服务故障时还能返回已完成的路线。
        return queryTransitWithBudget(tasks, MODE_CONCURRENCY, TimeUnit.SECONDS.toNanos(MODE_DEADLINE_SECONDS),
                requestId);
    }

    private List<Future<TransitSearchResult>> queryTransitWithBudget(List<Callable<TransitSearchResult>> tasks,
                                                                    int concurrency, long remainingNanos,
                                                                    String requestId) {
        var executor = Executors.newFixedThreadPool(concurrency, Thread.ofVirtual().factory());
        try {
            return executor.invokeAll(tasks, Math.max(0, remainingNanos), TimeUnit.NANOSECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new JourneyApiException(HttpStatus.GATEWAY_TIMEOUT, "PROVIDER_TIMEOUT", "路线查询中断", true, requestId);
        } finally {
            executor.shutdownNow();
        }
    }

    private List<CampusConnector> modeGates(CampusConnectorService.Resolution resolution, String requestedGate,
                                          String requestId) {
        String gateId = requestedGate == null ? "" : requestedGate.trim();
        if (gateId.isEmpty() && !resolution.available().isEmpty()) {
            return resolution.available();
        }
        List<CampusConnector> matches = resolution.available().stream()
                .filter(gate -> gateId.equals(gate.gateId())).toList();
        if (!matches.isEmpty()) {
            return matches;
        }
        String reason = gateId.isEmpty() ? unavailableSummary(resolution) : resolution.unavailable().stream()
                .filter(gate -> gateId.equals(gate.gateId()))
                .map(gate -> gate.reason())
                .findFirst().orElse("该起点没有通往指定校门的可用步行路线");
        throw new JourneyApiException(HttpStatus.UNPROCESSABLE_ENTITY, "CAMPUS_CONNECTOR_UNAVAILABLE",
                reason, false, requestId);
    }

    /** 地铁方案只接受含地铁的路线，城市步行以外的其他分段会使该候选退出比较。 */
    private boolean metroOnly(TransitPlan plan) {
        boolean hasMetro = false;
        for (TransitSegment segment : plan.segments()) {
            String mode = normalizeMode(segment.mode());
            if ("WALK".equals(mode)) {
                continue;
            }
            // 用高德线路类型判定，避免把名称中带“地铁”的公交接驳线算成地铁。
            if (!"METRO".equals(mode) || segment.lines().isEmpty()
                    || segment.lines().stream().anyMatch(line -> !"地铁线路".equals(line.type())
                            && !"地铁".equals(line.type()) && !"METRO".equals(line.type())
                            && !"SUBWAY".equals(line.type()))) {
                return false;
            }
            hasMetro = true;
        }
        return hasMetro;
    }

    private static void requireAmapCredentials(Credentials credentials, String requestId) {
        if (credentials != null && credentials.amapKey() == null) {
            throw new JourneyApiException(HttpStatus.UNPROCESSABLE_ENTITY, "PERSONAL_AMAP_REQUIRED",
                    "请先验证个人高德 Web 服务 Key，或在设置中选择默认服务", false, requestId);
        }
    }

    public LatestDepartureResponse latestDeparture(LatestDepartureRequest request, Credentials credentials) {
        String requestId = JourneyIds.requestId();
        long started = System.nanoTime();
        if (request == null || request.arriveBy() == null || request.arriveBy().isBlank()) {
            throw new JourneyApiException(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER",
                    "arriveBy is required", false, requestId);
        }
        if (credentials != null && credentials.amapKey() == null) {
            throw new JourneyApiException(HttpStatus.UNPROCESSABLE_ENTITY, "PERSONAL_AMAP_REQUIRED",
                    "A personal Amap key is required", false, requestId);
        }
        OffsetDateTime arriveBy = parseDeparture(request.arriveBy(), requestId);
        int buffer = request.bufferMinutes() == null ? 0 : request.bufferMinutes();
        int step = request.stepMinutes() == null ? 5 : request.stepMinutes();
        int limit = request.maxSamples() == null ? 10 : request.maxSamples();
        if (buffer < 0 || buffer > 1440 || step < 1 || step > 60 || limit < 1 || limit > 10) {
            throw new JourneyApiException(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER",
                    "Expected bufferMinutes 0–1440, stepMinutes 1–60 and maxSamples 1–10",
                    false, requestId);
        }
        OffsetDateTime cutoff = arriveBy.minusMinutes(buffer);
        OffsetDateTime start = request.searchFrom() == null ? cutoff : parseDeparture(request.searchFrom(), requestId);
        OffsetDateTime earliest = now();
        if (start.isAfter(cutoff)) {
            start = cutoff;
        }
        if (start.isBefore(earliest)) {
            throw new JourneyApiException(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER",
                    "Search start must leave time for a future departure", false, requestId);
        }
        List<LatestDepartureResponse.Sample> samples = new ArrayList<>();
        OffsetDateTime latest = null;
        int followingSamples = 0;
        int providerCalls = 0;
        try (ExecutorService executor = Executors.newFixedThreadPool(3)) {
            for (int i = 0; i < limit && followingSamples < 3; i++) {
                OffsetDateTime departure = start.minusMinutes((long) i * step);
                if (departure.isBefore(earliest)) {
                    break;
                }
                if (latest != null) {
                    followingSamples++;
                }
                int[] calls = {0};
                JourneyRequest forward = new JourneyRequest(request.originId(), request.destinationId(),
                        departure.toString(), request.preference());
                try {
                    JourneyResponse response = plan(forward, requestId, credentials, PlaceKind.CAMPUS, cutoff, executor, calls);
                    boolean feasible = !response.plans().isEmpty();
                    boolean partial = !response.warnings().isEmpty() && !feasible;
                    if (feasible && latest == null) {
                        latest = departure;
                    }
                    samples.add(new LatestDepartureResponse.Sample(departure,
                            feasible ? "FEASIBLE" : partial ? "UNVERIFIED" : "NO_ON_TIME_ROUTE",
                            response.plans(), response.warnings()));
                } catch (JourneyApiException ex) {
                    if (calls[0] == 0 || ex.status() != HttpStatus.BAD_GATEWAY
                            && ex.status() != HttpStatus.GATEWAY_TIMEOUT) {
                        throw ex;
                    }
                    samples.add(new LatestDepartureResponse.Sample(departure, "UNVERIFIED",
                            List.of(), List.of(ex.getMessage())));
                }
                providerCalls += calls[0];
            }
        }
        OffsetDateTime selected = latest;
        boolean laterSamplesVerified = samples.stream()
                .noneMatch(sample -> "UNVERIFIED".equals(sample.status())
                        && (selected == null || sample.departureTime().isAfter(selected)));
        return new LatestDepartureResponse(requestId, arriveBy, buffer, step, limit, start, latest,
                laterSamplesVerified, samples.size() == limit, providerCalls,
                Duration.ofNanos(System.nanoTime() - started).toMillis(), List.copyOf(samples));
    }

    private JourneyResponse plan(JourneyRequest request, String requestId, Credentials credentials,
                                 PlaceKind originKind, OffsetDateTime cutoff, ExecutorService executor, int... calls) {
        Long transitDeadline = originKind == PlaceKind.CAMPUS && cutoff == null
                ? System.nanoTime() + campusTransitBudgetNanos : null;
        OffsetDateTime queriedAt = now();
        if (request == null) {
            throw new JourneyApiException(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER",
                    "请求体不能为空", false, requestId);
        }
        String originId = requireText(request.originId(), "起点 originId", requestId);
        String destinationId = requireText(request.destinationId(), "终点 destinationId", requestId);
        OffsetDateTime departure = parseDeparture(request.departureTime(), requestId);
        TransitPreference preference = parsePreference(request.preference(), requestId);

        PlaceCandidate origin = loadPlace(originId, "起点", requestId, credentials);
        PlaceCandidate destination = loadPlace(destinationId, "终点", requestId, credentials);
        RoutePlaces places = validatePlaces(origin, destination, originKind, requestId);
        return planRoute(originId, places, departure, new TransitSelection(preference,
                preference == TransitPreference.METRO_ONLY, null, transitDeadline, request.ranking()),
                credentials, requestId, queriedAt, cutoff, executor, calls);
    }

    private RoutePlaces validatePlaces(PlaceCandidate origin, PlaceCandidate destination, PlaceKind originKind,
                                       String requestId) {
        if (origin.kind() != originKind) {
            if (originKind == PlaceKind.CITY) {
                throw new JourneyApiException(HttpStatus.UNPROCESSABLE_ENTITY, "PLACE_UNAVAILABLE",
                        "起点“" + origin.name() + "”不是城市地点", false, requestId);
            }
            throw new JourneyApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "CAMPUS_CONNECTOR_UNAVAILABLE",
                    "起点“" + origin.name() + "”不是校园内部地点（kind=" + origin.kind()
                            + "），普通行程只支持从校园内部出发",
                    false, requestId);
        }
        if (destination.kind() != PlaceKind.CITY) {
            throw new JourneyApiException(HttpStatus.UNPROCESSABLE_ENTITY, "PLACE_UNAVAILABLE",
                    "终点“" + destination.name() + "”不是城市目的地（kind=" + destination.kind()
                            + "），终点必须为城市地点",
                    false, requestId);
        }
        GeoPosition originRouting = requireRoutingPosition(origin, "起点", requestId);
        GeoPosition destinationRouting = requireRoutingPosition(destination, "终点", requestId);
        validateCoordinateSystem(originRouting.coordinateSystem(), "起点算路位置", requestId);
        validateCoordinateSystem(destinationRouting.coordinateSystem(), "终点算路位置", requestId);
        TransitPoint destinationPoint = toTransitPoint(destinationRouting, "终点算路位置", requestId);
        TransitPoint cityOriginPoint = originKind == PlaceKind.CITY
                ? toTransitPoint(originRouting, "起点算路位置", requestId) : null;
        return new RoutePlaces(origin, destination, cityOriginPoint, destinationPoint);
    }

    private JourneyResponse planRoute(String originId, RoutePlaces places, OffsetDateTime departure,
                                      TransitSelection selection, Credentials credentials, String requestId,
                                      OffsetDateTime queriedAt, OffsetDateTime cutoff,
                                      ExecutorService executor, int... calls) {
        if (places.cityOriginPoint() != null) {
            return planCityRoute(places.origin(), places.destination(), places.cityOriginPoint(),
                    places.destinationPoint(), departure, selection, credentials, requestId, queriedAt);
        }
        List<CampusConnector> connectors = campusConnectors(originId, places.origin().name(), departure, requestId,
                cutoff != null);
        return planCampusRoute(places, connectors, departure, selection, credentials, requestId, queriedAt,
                cutoff, executor, calls);
    }

    private List<CampusConnector> campusConnectors(String originId, String originName, OffsetDateTime departure,
                                                  String requestId, boolean allowUnavailable) {
        CampusConnectorService.Resolution resolution = resolveConnectors(originId, departure, requestId);
        if (resolution.available().isEmpty() && !allowUnavailable) {
            throw new JourneyApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "CAMPUS_CONNECTOR_UNAVAILABLE",
                    "起点“" + originName + "”当前时刻没有可用校园接驳："
                            + unavailableSummary(resolution),
                    false, requestId);
        }
        return resolution.available();
    }

    private JourneyResponse planCampusRoute(RoutePlaces places, List<CampusConnector> connectors,
                                            OffsetDateTime departure, TransitSelection selection,
                                            Credentials credentials, String requestId, OffsetDateTime queriedAt,
                                            OffsetDateTime cutoff, ExecutorService executor, int... calls) {
        String campusDataVersion = campusDataVersion(requestId);
        List<JourneyPlan> candidates = new ArrayList<>();
        List<JourneyPlan> metroCandidates = new ArrayList<>();
        List<ProviderFailure> failures = new ArrayList<>();
        boolean anySearchCompleted = false;
        boolean searchBudgetExpired = false;
        String providerName = null;

        List<TransitSearchRequest> transitRequests = new ArrayList<>();
        for (CampusConnector connector : connectors) {
            validateConnector(connector, requestId);
            OffsetDateTime cityDeparture = departure.plusSeconds(connector.durationSeconds());
            TransitPoint gateExit = toTransitPoint(connector.gateExitPoint(),
                    "接驳“" + connector.id() + "”的出校点", requestId);

            transitRequests.add(new TransitSearchRequest(gateExit, places.destinationPoint(), cityDeparture, selection.preference()));
        }
        List<Future<TransitSearchResult>> pending = List.of();
        if (selection.campusDeadlineNanos() != null) {
            List<Callable<TransitSearchResult>> tasks = transitRequests.stream()
                    .<Callable<TransitSearchResult>>map(query -> () -> {
                        selection.awaitTransitSlot(requestId);
                        return searchTransit(query, credentials);
                    }).toList();
            pending = queryTransitWithBudget(tasks, CAMPUS_TRANSIT_CONCURRENCY,
                    selection.campusDeadlineNanos() - System.nanoTime(), requestId);
        } else if (executor != null) {
            pending = transitRequests.stream()
                    .map(query -> executor.submit(() -> {
                        selection.awaitTransitSlot(requestId);
                        return searchTransit(query, credentials);
                    })).toList();
        }
        if (calls.length > 0) {
            calls[0] = transitRequests.size();
        }
        boolean unknownArrival = false;
        for (int i = 0; i < transitRequests.size(); i++) {
            CampusConnector connector = connectors.get(i);
            if (pending.isEmpty()) {
                selection.awaitTransitSlot(requestId);
            }
            TransitSearchResult result;
            try {
                result = pending.isEmpty() ? searchTransit(transitRequests.get(i), credentials) : pending.get(i).get();
            } catch (CancellationException ex) {
                searchBudgetExpired = true;
                failures.add(new ProviderFailure(connector.gateId(), TransitErrorCode.NETWORK_TIMEOUT,
                        "校门城市段未在行程查询时限内返回"));
                continue;
            } catch (InterruptedException ex) {
                pending.forEach(search -> search.cancel(true));
                Thread.currentThread().interrupt();
                throw new JourneyApiException(HttpStatus.GATEWAY_TIMEOUT, "PROVIDER_TIMEOUT", "路线查询中断", true, requestId);
            } catch (ExecutionException | RuntimeException ex) {
                log.warn("城市段查询异常 requestId={} connector={} gate={} type={}",
                        requestId, connector.id(), connector.gateId(),
                        (ex instanceof ExecutionException ? ex.getCause() : ex).getClass().getSimpleName());
                failures.add(new ProviderFailure(connector.gateId(), TransitErrorCode.PROVIDER_ERROR,
                        "城市段服务调用异常"));
                continue;
            }
            if (result == null) {
                failures.add(new ProviderFailure(connector.gateId(), TransitErrorCode.PROVIDER_ERROR,
                        "城市段服务未返回结果"));
                continue;
            }
            if (result.provider() != null && !result.provider().isBlank()) {
                providerName = result.provider();
            }
            if (result.errorCode() != null && result.errorCode() != TransitErrorCode.NO_ROUTE) {
                failures.add(new ProviderFailure(connector.gateId(), result.errorCode(),
                        safeMessage(result.errorMessage())));
                continue;
            }
            anySearchCompleted = true;
            if (result.status() == TransitStatus.NO_ROUTE || result.plans().isEmpty()) {
                continue;
            }
            for (TransitPlan transitPlan : result.plans()) {
                if (selection.metroOnly() && !isTimedMetroRoute(transitPlan)) {
                    continue;
                }
                JourneyPlan candidate = buildPlan(places.origin(), places.destination(), connector, result,
                        transitPlan, departure, queriedAt, campusDataVersion);
                if (cutoff == null || candidate.arrivalTime() != null && !candidate.arrivalTime().isAfter(cutoff)) {
                    candidates.add(candidate);
                    if (selection.preference() == TransitPreference.METRO_FIRST && isTimedMetroRoute(transitPlan)) {
                        metroCandidates.add(candidate);
                    }
                }
                unknownArrival |= candidate.arrivalTime() == null;
            }
        }

        // 先在所有校门中找纯地铁方案，再排序截断，避免被公交或零换乘路线挤掉。
        if (!metroCandidates.isEmpty()) {
            candidates = metroCandidates;
        }
        if (!candidates.isEmpty()) {
            List<JourneyPlan> plans = selection.metroOnly()
                    ? JourneyPlanRanking.arrange(candidates, selection.preference())
                    : arrangePlans(candidates, selection.preference(), selection.ranking());
            List<String> warnings = searchWarnings(failures);
            if (selection.preference() == TransitPreference.METRO_FIRST && metroCandidates.isEmpty()) {
                warnings.add(JourneyResponse.METRO_FALLBACK);
            }
            return new JourneyResponse(requestId, JourneyStatus.SUCCEEDED, plans, queriedAt,
                    campusDataVersion, providerName, warnings);
        }
        if ((!anySearchCompleted || searchBudgetExpired) && !failures.isEmpty()) {
            throw mapAllFailures(failures, requestId, credentials != null);
        }
        List<String> warnings = searchWarnings(failures);
        if (cutoff != null && unknownArrival) {
            warnings.add("部分方案缺少到达时间，无法判断是否准时。");
        }
        return new JourneyResponse(requestId, JourneyStatus.NO_ROUTE, List.of(), queriedAt,
                campusDataVersion, providerName, warnings);
    }

    private TransitSearchResult searchTransit(TransitSearchRequest query, Credentials credentials) {
        return credentials == null
                ? transitProvider.search(query.originPoint(), query.destinationPoint(), query.departureTime(), query.preference())
                : transitProvider.searchWithKey(query, credentials.amapKey());
    }

    /** 按配置选择候选整理策略；默认字典序，{@code PARETO} 时走多准则前沿。 */
    private List<JourneyPlan> arrangePlans(List<JourneyPlan> candidates, TransitPreference preference,
                                           JourneyRequest.Ranking ranking) {
        if (ranking == JourneyRequest.Ranking.PARETO || (ranking == null && "PARETO".equalsIgnoreCase(rankingMode))) {
            return JourneyPlanPareto.arrange(candidates, preference);
        }
        return JourneyPlanRanking.arrange(candidates, preference);
    }

    private JourneyResponse planCityRoute(PlaceCandidate origin, PlaceCandidate destination, TransitPoint originPoint,
                                          TransitPoint destinationPoint, OffsetDateTime departure,
                                          TransitSelection selection, Credentials credentials, String requestId,
                                          OffsetDateTime queriedAt) {
        // 城市起点可直接交给高德查询，出发时刻只受高德分钟精度取整影响。
        selection.awaitTransitSlot(requestId);
        TransitSearchResult result;
        try {
            result = searchTransit(originPoint, destinationPoint, departure, selection.preference(), credentials);
        } catch (RuntimeException ex) {
            log.warn("城市路线查询异常 requestId={} type={}", requestId, ex.getClass().getSimpleName());
            throw mapAllFailures(List.of(new ProviderFailure(null, TransitErrorCode.PROVIDER_ERROR,
                    "城市段服务调用异常")), requestId, credentials != null);
        }
        if (result == null) {
            throw mapAllFailures(List.of(new ProviderFailure(null, TransitErrorCode.PROVIDER_ERROR,
                    "城市段服务未返回结果")), requestId, credentials != null);
        }
        if (result.errorCode() != null && result.errorCode() != TransitErrorCode.NO_ROUTE) {
            throw mapAllFailures(List.of(new ProviderFailure(null, result.errorCode(), result.errorMessage())),
                    requestId, credentials != null);
        }
        List<TransitPlan> routes = result.status() == TransitStatus.NO_ROUTE ? List.of() : result.plans();
        if (selection.preference() == TransitPreference.METRO_FIRST && routes.stream().anyMatch(this::isTimedMetroRoute)) {
            routes = routes.stream().filter(this::isTimedMetroRoute).toList();
        }
        List<JourneyPlan> candidates = routes.stream()
                .filter(plan -> !selection.metroOnly() || isTimedMetroRoute(plan))
                .map(plan -> buildPlan(origin, destination, null, result, plan, departure, queriedAt, null))
                .toList();
        JourneyStatus status = candidates.isEmpty() ? JourneyStatus.NO_ROUTE : JourneyStatus.SUCCEEDED;
        return new JourneyResponse(requestId, status, JourneyPlanRanking.arrange(candidates, selection.preference()),
                queriedAt, null, result.provider(), List.of());
    }

    /** 会合比较需要已知总耗时，并至少乘坐一段地铁。 */
    private boolean isTimedMetroRoute(TransitPlan plan) {
        return plan.durationSeconds() != null && plan.durationSeconds() >= 0 && metroOnly(plan);
    }

    private TransitSearchResult searchTransit(TransitPoint origin, TransitPoint destination, OffsetDateTime departure,
                                              TransitPreference preference, Credentials credentials) {
        return searchTransit(new TransitSearchRequest(origin, destination, departure, preference), credentials);
    }

    private JourneyPlan buildPlan(PlaceCandidate origin,
                                  PlaceCandidate destination,
                                  CampusConnector connector,
                                  TransitSearchResult result,
                                  TransitPlan transitPlan,
                                  OffsetDateTime departure,
                                  OffsetDateTime queriedAt,
                                  String campusDataVersion) {
        OffsetDateTime cityDeparture = connector == null ? departure : departure.plusSeconds(connector.durationSeconds());
        OffsetDateTime providerDeparture = result.providerDepartureTime() == null
                ? cityDeparture.plusSeconds(Math.max(0, result.roundingWaitSeconds()))
                : result.providerDepartureTime().atZoneSameInstant(BUSINESS_ZONE).toOffsetDateTime();
        OffsetDateTime arrival = transitPlan.durationSeconds() == null
                ? null
                : providerDeparture.plusSeconds(transitPlan.durationSeconds());
        Integer totalDuration = arrival == null
                ? null
                : Math.toIntExact(Duration.between(departure, arrival).getSeconds());
        BigDecimal totalWalking = sumMeters(connector, transitPlan.walkingMeters());
        BigDecimal totalDistance = sumMeters(connector, transitPlan.distanceMeters());

        String gateId = connector == null ? null : connector.gateId();
        JourneyPoint exitPoint = connector == null ? null : gateExitPoint(connector);
        List<String> sources = new ArrayList<>(sources(connector, transitPlan));
        List<JourneySegment> segments = new ArrayList<>();
        if (connector != null) {
            segments.add(campusSegment(origin, connector));
        }
        int sequence = segments.size() + 1;
        for (TransitSegment segment : transitPlan.segments()) {
            TransitGeometry geometry = segment.geometry();
            if (exitPoint != null && sequence == 2 && "AMAP".equals(result.provider())
                    && "WALK".equals(normalizeMode(segment.mode()))) {
                geometry = EastGateWalkLink.extend(exitPoint, geometry);
            }
            boolean linkedAtGate = geometry != segment.geometry();
            if (linkedAtGate) {
                sources.add(EastGateWalkLink.SOURCE);
            }
            segments.add(citySegment(segment, sequence, geometry, linkedAtGate ? exitPoint : null));
            sequence++;
        }

        String planId = JourneyIds.planId(
                origin.id(),
                destination.id(),
                departure.format(java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME),
                gateId,
                JourneyPlanRanking.routeSignature(exitPoint, segments));

        return new JourneyPlan(
                planId,
                origin.id(),
                destination.id(),
                gateId,
                exitPoint,
                departure,
                cityDeparture,
                providerDeparture,
                Math.max(0, result.roundingWaitSeconds()),
                arrival,
                totalDuration,
                totalWalking,
                transitPlan.transferCount(),
                transitPlan.costYuan(),
                segments,
                List.copyOf(sources),
                queriedAt,
                campusDataVersion,
                routingPoint(destination),
                routingPoint(origin),
                totalDistance);
    }

    private JourneySegment campusSegment(PlaceCandidate origin, CampusConnector connector) {
        JourneyPoint from = new JourneyPoint(
                origin.routingPosition().pointId(),
                origin.name(),
                origin.routingPosition().longitude(),
                origin.routingPosition().latitude(),
                origin.routingPosition().coordinateSystem(),
                origin.routingPosition().positionRole());
        JourneyPoint to = new JourneyPoint(
                connector.gateExitPoint().pointId(),
                connector.gateName(),
                connector.gateExitPoint().longitude(),
                connector.gateExitPoint().latitude(),
                connector.gateExitPoint().coordinateSystem(),
                connector.gateExitPoint().positionRole());
        JourneyGeometry geometry = campusGeometry(connector);
        String coordinateSystem = geometry == null ? null : geometry.coordinateSystem();
        String description = "从" + origin.name() + "步行至" + connector.gateName() + "出校点";
        if (CampusConnectorService.PROJECT_ASSUMED_OPEN.equals(origin.verificationStatus())) {
            description = "从" + origin.name() + "楼外道路步行至" + connector.gateName() + "（地图估算，通行以现场为准）";
        }
        return new JourneySegment(1, CAMPUS_WALK, description, from, to,
                null, null, null, null, null,
                connector.walkMeters(), connector.durationSeconds(), geometry, coordinateSystem);
    }

    /** 合并接驳分段的 WGS84 折线；任一分段缺几何则整段不输出几何，避免出现断线。 */
    private JourneyGeometry campusGeometry(CampusConnector connector) {
        if (connector.segments() == null || connector.segments().isEmpty()) {
            return null;
        }
        List<List<Double>> merged = new ArrayList<>();
        for (CampusConnectorSegment segment : connector.segments()) {
            CampusConnectorGeometry geometry = segment.geometry();
            if (geometry == null || geometry.points() == null || geometry.points().isEmpty()) {
                return null;
            }
            for (List<Double> point : geometry.points()) {
                if (merged.isEmpty() || !merged.get(merged.size() - 1).equals(point)) {
                    merged.add(List.copyOf(point));
                }
            }
        }
        if (merged.size() < 2) {
            return null;
        }
        return new JourneyGeometry(JourneyGeometry.LINE_STRING, merged, CAMPUS_COORDINATE_SYSTEM);
    }

    private JourneySegment citySegment(TransitSegment segment, int sequence, TransitGeometry geometry,
                                       JourneyPoint connectedExit) {
        String mode = normalizeMode(segment.mode());
        TransitLine line = segment.lines() == null || segment.lines().isEmpty()
                ? null
                : segment.lines().get(0);
        String boarding = firstNonBlank(segment.boardingStation(),
                line == null ? null : line.boardingStation());
        String alighting = firstNonBlank(segment.alightingStation(),
                line == null ? null : line.alightingStation());
        JourneyGeometry journeyGeometry = geometry == null
                ? null
                : new JourneyGeometry(JourneyGeometry.LINE_STRING, geometry.points(),
                        geometry.coordinateSystem());
        JourneyPoint fromPoint = connectedExit == null ? stationPoint(boarding, geometry, true) : connectedExit;
        JourneyPoint toPoint = stationPoint(alighting, geometry, false);
        Integer distanceMeters = "WALK".equals(mode) && segment.walkingMeters() != null
                ? segment.walkingMeters()
                : null;
        String description = connectedExit == null ? describeCitySegment(mode, line, boarding, alighting)
                : "从" + connectedExit.name() + "出校点步行接入城市步道";
        return new JourneySegment(sequence, mode, description, fromPoint, toPoint,
                line == null ? null : line.lineId(),
                line == null ? null : line.name(),
                line == null ? null : line.direction(),
                boarding,
                alighting,
                distanceMeters == null ? null : distanceMeters.doubleValue(),
                segment.durationSeconds(),
                journeyGeometry,
                journeyGeometry == null ? null : journeyGeometry.coordinateSystem());
    }

    /**
     * 高德交通方式到普通行程 mode 的映射：地铁统一为 {@code METRO}；步行、公交保持原名；
     * 铁路、出租车等供应商实际返回的方式原样保留，避免丢失信息。
     */
    private String normalizeMode(String rawMode) {
        if (rawMode == null || rawMode.isBlank()) {
            return "UNKNOWN";
        }
        String normalized = rawMode.trim().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "SUBWAY", "METRO" -> "METRO";
            case "WALK" -> "WALK";
            case "BUS" -> "BUS";
            default -> rawMode.trim();
        };
    }

    private String describeCitySegment(String mode, TransitLine line, String boarding, String alighting) {
        String stationPart = boarding != null && alighting != null
                ? boarding + " → " + alighting
                : boarding != null ? boarding : alighting;
        return switch (mode) {
            case "WALK" -> "步行" + (stationPart == null ? "" : "（" + stationPart + "）");
            case "BUS", "METRO" -> "乘坐" + (line == null || line.name() == null ? "公共交通" : line.name())
                    + (stationPart == null ? "" : "：" + stationPart);
            case "RAILWAY" -> "乘坐铁路" + (line == null || line.name() == null ? "" : line.name())
                    + (stationPart == null ? "" : "：" + stationPart);
            case "TAXI_WAIT" -> "在校门外等车（固定预估）";
            case "TAXI" -> "乘坐出租车" + (stationPart == null ? "" : "：" + stationPart);
            default -> "城市交通" + (stationPart == null ? "" : "：" + stationPart);
        };
    }

    /** 从分段几何取首/尾点作为端点；无几何时若已知站名则输出仅带名称的端点。 */
    private JourneyPoint stationPoint(String stationName, TransitGeometry geometry, boolean first) {
        if (geometry != null && geometry.points() != null && !geometry.points().isEmpty()) {
            List<Double> point = first ? geometry.points().get(0)
                    : geometry.points().get(geometry.points().size() - 1);
            Double longitude = point.size() >= 2 ? point.get(0) : null;
            Double latitude = point.size() >= 2 ? point.get(1) : null;
            return new JourneyPoint(null, stationName, longitude, latitude,
                    geometry.coordinateSystem(), null);
        }
        if (stationName == null) {
            return null;
        }
        return new JourneyPoint(null, stationName, null, null, null, null);
    }

    private List<String> sources(CampusConnector connector, TransitPlan transitPlan) {
        LinkedHashSet<String> sources = new LinkedHashSet<>();
        if (connector != null) {
            sources.add("campus_connector:" + connector.id());
            if (connector.sourceRefs() != null) {
                sources.addAll(connector.sourceRefs());
            }
        }
        if (transitPlan.source() != null && !transitPlan.source().isBlank()) {
            sources.add(transitPlan.source());
        }
        if (transitPlan.segments() != null) {
            for (TransitSegment segment : transitPlan.segments()) {
                if (segment.source() != null && !segment.source().isBlank()) {
                    sources.add(segment.source());
                }
                if (segment.lines() != null) {
                    for (TransitLine line : segment.lines()) {
                        if (line.source() != null && !line.source().isBlank()) {
                            sources.add(line.source());
                        }
                    }
                }
            }
        }
        return List.copyOf(sources);
    }

    private List<String> searchWarnings(List<ProviderFailure> failures) {
        List<String> warnings = new ArrayList<>();
        for (ProviderFailure failure : failures) {
            warnings.add("校门 " + failure.gateId() + " 的城市段查询失败（" + failure.code() + "）");
        }
        return warnings;
    }

    private JourneyApiException mapAllFailures(List<ProviderFailure> failures, String requestId, boolean personal) {
        ProviderFailure primary = failures.get(0);
        boolean timeout = failures.stream().anyMatch(f -> f.code() == TransitErrorCode.NETWORK_TIMEOUT);
        boolean rateLimited = failures.stream().anyMatch(
                f -> f.code() == TransitErrorCode.AMAP_QUOTA_ERROR);
        String gates = failures.stream().map(ProviderFailure::gateId)
                .filter(gate -> gate != null && !gate.isBlank())
                .distinct()
                .collect(Collectors.joining("、"));
        String detail = primary.message() == null || primary.message().isBlank()
                ? "上游城市公共交通服务不可用"
                : primary.message();
        String message = (gates.isBlank() ? "城市路线查询失败" : "所有校门出校点的城市段查询均失败（" + gates + "）")
                + "，本次没有可展示的候选方案。上游错误：" + detail;
        if (timeout) {
            return new JourneyApiException(HttpStatus.GATEWAY_TIMEOUT, "PROVIDER_TIMEOUT",
                    message, true, requestId);
        }
        if (rateLimited) {
            return new JourneyApiException(HttpStatus.BAD_GATEWAY, "PROVIDER_RATE_LIMITED",
                    message, true, requestId);
        }
        if (personal && (primary.code() == TransitErrorCode.AMAP_AUTHORIZATION_ERROR
                || primary.code() == TransitErrorCode.AMAP_KEY_PLATFORM_MISMATCH)) {
            return new JourneyApiException(HttpStatus.UNPROCESSABLE_ENTITY, "PERSONAL_AMAP_INVALID",
                    "个人高德 Key 无效或无公交规划权限，请在设置中更新", false, requestId);
        }
        if (primary.code() == TransitErrorCode.PROVIDER_NOT_CONFIGURED) {
            return new JourneyApiException(HttpStatus.BAD_GATEWAY, "PROVIDER_ERROR",
                    message, true, requestId, "PROVIDER_NOT_CONFIGURED");
        }
        if (primary.code() == TransitErrorCode.INVALID_PARAMETER) {
            return new JourneyApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_PARAMETER",
                    message, false, requestId);
        }
        if (primary.code() == TransitErrorCode.COORDINATE_SYSTEM_UNSUPPORTED) {
            return new JourneyApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "COORDINATE_SYSTEM_MISMATCH", message, false, requestId);
        }
        if (primary.code() == TransitErrorCode.RESPONSE_STRUCTURE_ERROR) {
            return new JourneyApiException(HttpStatus.BAD_GATEWAY, "RESPONSE_STRUCTURE_ERROR",
                    message, true, requestId);
        }
        return new JourneyApiException(HttpStatus.BAD_GATEWAY, "PROVIDER_ERROR",
                message, true, requestId);
    }

    private CampusConnectorService.Resolution resolveConnectors(String originId,
                                                               OffsetDateTime departure,
                                                               String requestId) {
        return resolveConnectors(originId, departure, requestId, false);
    }

    private CampusConnectorService.Resolution resolveConnectors(String originId, OffsetDateTime departure,
                                                                String requestId, boolean atExit) {
        try {
            return atExit ? connectorService.resolveAtExit(originId, departure)
                    : connectorService.resolve(originId, departure);
        } catch (PlaceNotFoundException ex) {
            throw new JourneyApiException(HttpStatus.NOT_FOUND, "PLACE_NOT_FOUND",
                    ex.getMessage(), false, requestId);
        } catch (CampusConnectorDataLoadException | PlaceDataLoadException ex) {
            log.error("校园数据加载失败 requestId={}", requestId, ex);
            throw new JourneyApiException(HttpStatus.INTERNAL_SERVER_ERROR, "SERVER_ERROR",
                    "校园地点或接驳数据加载失败，请稍后重试", true, requestId);
        } catch (RuntimeException ex) {
            log.error("接驳解析失败 requestId={} originId={}", requestId, originId, ex);
            throw new JourneyApiException(HttpStatus.INTERNAL_SERVER_ERROR, "SERVER_ERROR",
                    "校园接驳数据异常，请稍后重试", true, requestId);
        }
    }

    private String campusDataVersion(String requestId) {
        try {
            return "places=" + placeService.dataVersion()
                    + ";connectors=" + connectorService.dataVersion();
        } catch (PlaceDataLoadException | CampusConnectorDataLoadException ex) {
            log.error("读取校园数据版本失败 requestId={}", requestId, ex);
            throw new JourneyApiException(HttpStatus.INTERNAL_SERVER_ERROR, "SERVER_ERROR",
                    "校园数据版本读取失败，请稍后重试", true, requestId);
        }
    }

    private String unavailableSummary(CampusConnectorService.Resolution resolution) {
        if (resolution.unavailable() == null || resolution.unavailable().isEmpty()) {
            return "该起点没有已审核的校园接驳";
        }
        return resolution.unavailable().stream()
                .map(unavailable -> unavailable.gateId() + "（"
                        + (unavailable.reasonCode() == null ? "不可用" : unavailable.reasonCode()) + "）")
                .collect(Collectors.joining("、"));
    }

    private PlaceCandidate loadPlace(String placeId, String label, String requestId, Credentials credentials) {
        try {
            return credentials == null ? placeService.getById(placeId) : placeService.getById(placeId, credentials);
        } catch (PlaceNotFoundException ex) {
            throw new JourneyApiException(HttpStatus.NOT_FOUND, "PLACE_NOT_FOUND",
                    label + "不存在：" + placeId, false, requestId);
        } catch (OnlinePlaceException ex) {
            throw new JourneyApiException(ex.status(), ex.code(), ex.getMessage(), ex.retryable(), requestId);
        } catch (PlaceDataLoadException ex) {
            log.error("地点数据加载失败 requestId={} placeId={}", requestId, placeId, ex);
            throw new JourneyApiException(HttpStatus.INTERNAL_SERVER_ERROR, "SERVER_ERROR",
                    "校园地点数据加载失败，请稍后重试", true, requestId);
        }
    }

    private GeoPosition requireRoutingPosition(PlaceCandidate place, String label, String requestId) {
        if (!place.routingReady() || place.routingPosition() == null) {
            String reason = place.unavailableReason() == null || place.unavailableReason().isBlank()
                    ? "该地点缺少经核实的算路位置"
                    : place.unavailableReason();
            throw new JourneyApiException(HttpStatus.UNPROCESSABLE_ENTITY, "PLACE_NOT_ROUTABLE",
                    label + "“" + place.name() + "”暂不可用于算路：" + reason, false, requestId);
        }
        GeoPosition position = place.routingPosition();
        requireCoordinates(position.longitude(), position.latitude(),
                label + "“" + place.name() + "”的算路位置", requestId);
        return position;
    }

    private void validateConnector(CampusConnector connector, String requestId) {
        if (connector.gateExitPoint() == null) {
            throw new JourneyApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "CAMPUS_CONNECTOR_UNAVAILABLE",
                    "接驳“" + connector.id() + "”缺少实际出校点，不能作为城市段起点",
                    false, requestId);
        }
        if (connector.durationSeconds() == null) {
            throw new JourneyApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "CAMPUS_CONNECTOR_UNAVAILABLE",
                    "接驳“" + connector.id() + "”缺少步行耗时，无法计算出发时刻",
                    false, requestId);
        }
        requireCoordinates(connector.gateExitPoint().longitude(), connector.gateExitPoint().latitude(),
                "接驳“" + connector.id() + "”的出校点", requestId);
        validateCoordinateSystem(connector.gateExitPoint().coordinateSystem(),
                "接驳“" + connector.id() + "”的出校点", requestId);
        if (connector.segments() != null) {
            for (CampusConnectorSegment segment : connector.segments()) {
                CampusConnectorGeometry geometry = segment.geometry();
                if (geometry == null || geometry.points() == null || geometry.points().isEmpty()) {
                    continue;
                }
                String system = geometry.coordinateSystem();
                if (system == null || !isWgs84(system)) {
                    throw new JourneyApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                            "COORDINATE_SYSTEM_MISMATCH",
                            "接驳“" + connector.id() + "”的分段几何坐标系为 " + system
                                    + "，校园步行几何只支持 WGS84",
                            false, requestId);
                }
            }
        }
    }

    private TransitPoint toTransitPoint(GeoPosition position, String label, String requestId) {
        requireCoordinates(position.longitude(), position.latitude(), label, requestId);
        return new TransitPoint(position.pointId(), position.longitude(), position.latitude(),
                position.coordinateSystem());
    }

    private TransitPoint toTransitPoint(CampusConnectorPoint point, String label, String requestId) {
        requireCoordinates(point.longitude(), point.latitude(), label, requestId);
        return new TransitPoint(point.pointId(), point.longitude(), point.latitude(),
                point.coordinateSystem());
    }

    private void requireCoordinates(Double longitude, Double latitude, String label, String requestId) {
        if (longitude == null || latitude == null) {
            throw new JourneyApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "COORDINATE_SYSTEM_MISMATCH",
                    label + "缺少经纬度，不能发起城市段查询", false, requestId);
        }
    }

    private void validateCoordinateSystem(String coordinateSystem, String label, String requestId) {
        if (coordinateSystem == null || coordinateSystem.isBlank()) {
            throw new JourneyApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "COORDINATE_SYSTEM_MISMATCH", label + "缺少坐标系", false, requestId);
        }
        if (!SUPPORTED_COORDINATE_SYSTEMS.contains(coordinateSystem.trim().toUpperCase(Locale.ROOT))) {
            throw new JourneyApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "COORDINATE_SYSTEM_MISMATCH",
                    label + "坐标系为 " + coordinateSystem + "，仅支持 WGS84/GCJ-02", false, requestId);
        }
    }

    private static boolean isWgs84(String coordinateSystem) {
        String normalized = coordinateSystem.trim().toUpperCase(Locale.ROOT);
        return "WGS84".equals(normalized) || "WGS-84".equals(normalized);
    }

    private String requireText(String value, String label, String requestId) {
        if (value == null || value.isBlank()) {
            throw new JourneyApiException(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER",
                    "缺少必填参数：" + label, false, requestId);
        }
        return value.trim();
    }

    static OffsetDateTime parseDeparture(String raw, String requestId) {
        if (raw == null || raw.isBlank()) {
            throw new JourneyApiException(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER",
                    "缺少必填参数：出发时间 departureTime", false, requestId);
        }
        try {
            OffsetDateTime parsed = OffsetDateTime.parse(raw.trim());
            return parsed.atZoneSameInstant(BUSINESS_ZONE).toOffsetDateTime();
        } catch (DateTimeParseException ex) {
            throw new JourneyApiException(HttpStatus.BAD_REQUEST, "DEPARTURE_TIME_INVALID",
                    "出发时间必须是带时区偏移的 ISO-8601 时间，例如 2026-11-16T15:16:00+08:00",
                    false, requestId);
        }
    }

    private TransitPreference parsePreference(String raw, String requestId) {
        if (raw == null || raw.isBlank()) {
            throw new JourneyApiException(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER",
                    "缺少必填参数：偏好 preference", false, requestId);
        }
        try {
            return TransitPreference.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new JourneyApiException(HttpStatus.BAD_REQUEST, "INVALID_PREFERENCE",
                    "偏好选项不合法，必须是 RECOMMENDED、LESS_WALKING、FEWER_TRANSFERS、METRO_FIRST 或 METRO_ONLY",
                    false, requestId);
        }
    }

    /** 有校园接驳时加上校内步行里程，任一必需的里程缺失时保留未知。 */
    private BigDecimal sumMeters(CampusConnector connector, Integer providerMeters) {
        if (providerMeters == null) {
            return null;
        }
        BigDecimal cityMeters = BigDecimal.valueOf(providerMeters);
        if (connector == null) {
            return cityMeters;
        }
        Double campusMeters = connector.walkMeters();
        return campusMeters == null ? null : BigDecimal.valueOf(campusMeters).add(cityMeters);
    }

    private JourneyPoint routingPoint(PlaceCandidate place) {
        GeoPosition point = place.routingPosition();
        return new JourneyPoint(point.pointId(), place.name(), point.longitude(), point.latitude(),
                point.coordinateSystem(), point.positionRole());
    }

    private JourneyPoint gateExitPoint(CampusConnector connector) {
        CampusConnectorPoint point = connector.gateExitPoint();
        return new JourneyPoint(point.pointId(), connector.gateName(), point.longitude(),
                point.latitude(), point.coordinateSystem(), point.positionRole());
    }

    OffsetDateTime now() {
        return OffsetDateTime.now(clock).atZoneSameInstant(BUSINESS_ZONE).toOffsetDateTime();
    }

    private static String firstNonBlank(String first, String second) {
        if (first != null && !first.isBlank()) {
            return first;
        }
        return second == null || second.isBlank() ? null : second;
    }

    private static String safeMessage(String message) {
        return message == null || message.isBlank() ? "上游服务未提供具体原因" : message;
    }

    record JourneyPair(JourneyResponse campus, JourneyResponse city) {}

    record MeetingOrigins(PlaceCandidate campus, PlaceCandidate city, List<CampusConnector> connectors,
                          JourneyResponse reference, TransitSelection selection) {}

    private record TransitSelection(TransitPreference preference, boolean metroOnly, TransitPacer pacer,
                                    Long campusDeadlineNanos, JourneyRequest.Ranking ranking) {
        TransitSelection(TransitPreference preference, boolean metroOnly, TransitPacer pacer, Long deadline) {
            this(preference, metroOnly, pacer, deadline, null);
        }
        TransitSelection(TransitPreference preference, boolean metroOnly, TransitPacer pacer) {
            this(preference, metroOnly, pacer, null);
        }

        void awaitTransitSlot(String requestId) {
            if (pacer != null) {
                try {
                    pacer.awaitSlot();
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new JourneyApiException(HttpStatus.GATEWAY_TIMEOUT, "PROVIDER_TIMEOUT",
                            "餐厅推荐算路被中断", true, requestId);
                }
            }
        }
    }

    /** 参考路线和候选餐厅共用调用间隔，减少同一次推荐中高德算路瞬时限流。 */
    private static final class TransitPacer {
        private static final long SPACING_NANOS = TimeUnit.MILLISECONDS.toNanos(400);
        private long nextSlot = System.nanoTime();

        void awaitSlot() throws InterruptedException {
            long delay;
            synchronized (this) {
                long now = System.nanoTime();
                delay = Math.max(0, nextSlot - now);
                nextSlot = now + delay + SPACING_NANOS;
            }
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedException();
            }
            TimeUnit.NANOSECONDS.sleep(delay);
        }
    }

    private record ModeLookup(CampusConnector gate, JourneyModes.Mode mode, TransitPoint from, OffsetDateTime exitTime) {}

    // 校园起点通过校门接驳，只有城市起点会直接提供给高德。
    private record RoutePlaces(PlaceCandidate origin, PlaceCandidate destination, TransitPoint cityOriginPoint,
                               TransitPoint destinationPoint) {}

    /** 单个出校点城市段查询失败记录；只用于 warnings 与全部失败时的错误映射。 */
    private record ProviderFailure(String gateId, TransitErrorCode code, String message) {
    }
}
