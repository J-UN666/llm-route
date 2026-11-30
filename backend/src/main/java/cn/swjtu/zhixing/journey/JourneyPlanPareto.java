package cn.swjtu.zhixing.journey;

import cn.swjtu.zhixing.transit.TransitPreference;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ToDoubleFunction;

/**
 * 多准则候选选择：先按支配关系保留 Pareto 前沿，再选最多三条代表方案。
 *
 * <p>与 {@link JourneyPlanRanking} 的字典序不同，这里不把多个指标压成一个总分：
 * 方案 A 支配 B，当且仅当 A 在总耗时、费用、步行距离、换乘次数四个维度都不差于 B，
 * 且至少一个维度严格更好。未被任何方案支配的候选全部保留为前沿，最后按
 * “最快、最省、膝点（归一化后离理想点最近）”选代表，只有代表点参与排序和截断。</p>
 *
 * <p>未知指标（{@code null}）视为最差值，与现有排序“未知排在已知之后”的口径一致；
 * 但两个未知值互相比较时视为相等，不产生严格支配。</p>
 *
 * <p>复杂度：去重 O(n)，支配过滤 O(n²·d)（d=4），代表点选择 O(n)。真实查询的候选数
 * 通常在几十条以内，前沿计算是微秒级，远小于一次高德请求的毫秒级网络开销。</p>
 */
final class JourneyPlanPareto {

    /** 与普通排序保持相同的单次返回上限。 */
    static final int MAX_PLANS = JourneyPlanRanking.MAX_PLANS;

    /** 代表点之间至少要在某一维度拉开这个差距，否则视为近似重复。 */
    private static final int MIN_DURATION_DIFF_SECONDS = 120;
    private static final BigDecimal MIN_COST_DIFF_YUAN = new BigDecimal("0.5");
    private static final BigDecimal MIN_WALK_DIFF_METERS = new BigDecimal("150");

    /** 同签名变体的取舍顺序：耗时、步行、费用、换乘、planId。 */
    private static final Comparator<JourneyPlan> SAME_SIGNATURE_ORDER =
            Comparator.comparing(JourneyPlan::totalDurationSeconds,
                            Comparator.nullsLast(Comparator.naturalOrder()))
                    .thenComparing(JourneyPlan::totalWalkingMeters,
                            Comparator.nullsLast(Comparator.naturalOrder()))
                    .thenComparing(JourneyPlan::costYuan,
                            Comparator.nullsLast(Comparator.naturalOrder()))
                    .thenComparing(JourneyPlan::transferCount,
                            Comparator.nullsLast(Comparator.naturalOrder()))
                    .thenComparing(JourneyPlan::planId,
                            Comparator.nullsLast(Comparator.naturalOrder()));

    private JourneyPlanPareto() {
    }

    /**
     * 合并去重、支配过滤、选代表，最多返回 {@value #MAX_PLANS} 条。
     *
     * @param candidates 本次查询实际获得的候选（可为 {@code null} 或含 {@code null} 元素）
     * @param preference 请求偏好；只影响补位顺序和最终展示顺序，不改变前沿成员
     * @return 去重后的代表方案；无候选返回空列表
     */
    static List<JourneyPlan> arrange(List<JourneyPlan> candidates, TransitPreference preference) {
        return arrange(candidates, preference, MAX_PLANS);
    }

    static List<JourneyPlan> arrange(List<JourneyPlan> candidates,
                                     TransitPreference preference,
                                     int maxPlans) {
        if (candidates == null || candidates.isEmpty() || maxPlans <= 0) {
            return List.of();
        }
        List<JourneyPlan> front = front(candidates);
        if (front.isEmpty()) {
            return List.of();
        }
        List<JourneyPlan> representatives = representatives(front, preference, maxPlans);
        representatives.sort(JourneyPlanRanking.orderFor(preference));
        return List.copyOf(representatives);
    }

    /** 去重后的 Pareto 前沿，保持输入顺序。 */
    static List<JourneyPlan> front(List<JourneyPlan> candidates) {
        return nonDominated(deduplicate(candidates));
    }

    /** 返回所有非支配方案，保持输入顺序；空输入返回空列表。 */
    static List<JourneyPlan> nonDominated(List<JourneyPlan> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return List.of();
        }
        List<JourneyPlan> front = new ArrayList<>();
        for (JourneyPlan candidate : candidates) {
            if (candidate == null) {
                continue;
            }
            boolean dominated = false;
            for (JourneyPlan other : candidates) {
                if (other == null || other == candidate) {
                    continue;
                }
                if (dominates(other, candidate)) {
                    dominated = true;
                    break;
                }
            }
            if (!dominated) {
                front.add(candidate);
            }
        }
        return List.copyOf(front);
    }

    /** A 是否支配 B：四维都不差，且至少一维严格更好。相同向量互不支配。 */
    static boolean dominates(JourneyPlan a, JourneyPlan b) {
        return le(a.totalDurationSeconds(), b.totalDurationSeconds())
                && le(a.costYuan(), b.costYuan())
                && le(a.totalWalkingMeters(), b.totalWalkingMeters())
                && le(a.transferCount(), b.transferCount())
                && (lt(a.totalDurationSeconds(), b.totalDurationSeconds())
                || lt(a.costYuan(), b.costYuan())
                || lt(a.totalWalkingMeters(), b.totalWalkingMeters())
                || lt(a.transferCount(), b.transferCount()));
    }

    /**
     * 同一乘车序列只保留一条，避免“同一条路线的不同步行变体”占满名额。
     * 选择顺序为耗时、步行、费用、换乘、planId，全部升序；未知值排最后。
     */
    private static List<JourneyPlan> deduplicate(List<JourneyPlan> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return List.of();
        }
        Map<String, JourneyPlan> bySignature = new LinkedHashMap<>();
        for (JourneyPlan candidate : candidates) {
            if (candidate == null) {
                continue;
            }
            String signature = JourneyPlanRanking.dedupSignature(candidate);
            bySignature.merge(signature, candidate, JourneyPlanPareto::betterWithinSignature);
        }
        return new ArrayList<>(bySignature.values());
    }

    private static JourneyPlan betterWithinSignature(JourneyPlan kept, JourneyPlan next) {
        return SAME_SIGNATURE_ORDER.compare(next, kept) < 0 ? next : kept;
    }

    /**
     * 从前沿里挑最多 {@code maxPlans} 个代表：最快、最省、膝点，不足时按偏好补位。
     * 任意两个代表至少在一个维度上拉开阈值，避免三张卡几乎一样。
     */
    private static List<JourneyPlan> representatives(List<JourneyPlan> front,
                                                     TransitPreference preference,
                                                     int maxPlans) {
        List<JourneyPlan> selected = new ArrayList<>(maxPlans);
        addIfDistinct(selected, fastest(front));
        addIfDistinct(selected, cheapest(front));
        addIfDistinct(selected, knee(front));

        if (selected.size() < maxPlans) {
            List<JourneyPlan> ordered = new ArrayList<>(front);
            ordered.sort(JourneyPlanRanking.orderFor(preference));
            for (JourneyPlan candidate : ordered) {
                if (selected.size() >= maxPlans) {
                    break;
                }
                addIfDistinct(selected, candidate);
            }
        }
        return selected;
    }

    private static void addIfDistinct(List<JourneyPlan> selected, JourneyPlan candidate) {
        if (candidate == null) {
            return;
        }
        for (JourneyPlan existing : selected) {
            if (existing.planId() != null && existing.planId().equals(candidate.planId())) {
                return;
            }
            if (!meaningfullyDifferent(existing, candidate)) {
                return;
            }
        }
        selected.add(candidate);
    }

    private static boolean meaningfullyDifferent(JourneyPlan a, JourneyPlan b) {
        return diffAtLeast(a.totalDurationSeconds(), b.totalDurationSeconds(), MIN_DURATION_DIFF_SECONDS)
                || diffAtLeast(a.costYuan(), b.costYuan(), MIN_COST_DIFF_YUAN)
                || diffAtLeast(a.totalWalkingMeters(), b.totalWalkingMeters(), MIN_WALK_DIFF_METERS)
                || diffAtLeast(a.transferCount(), b.transferCount(), 1);
    }

    private static boolean diffAtLeast(Integer a, Integer b, int threshold) {
        if (a == null || b == null) {
            // 未知值不能证明“有差异”，避免两个 null 被误判成两个不同的代表点。
            return false;
        }
        return Math.abs((long) a - b) >= threshold;
    }

    private static boolean diffAtLeast(BigDecimal a, BigDecimal b, BigDecimal threshold) {
        if (a == null || b == null) {
            return false;
        }
        return a.subtract(b).abs().compareTo(threshold) >= 0;
    }

    /** 总耗时最小；同耗时取费用低、planId 小。 */
    private static JourneyPlan fastest(List<JourneyPlan> front) {
        return front.stream()
                .min(Comparator.comparing(JourneyPlan::totalDurationSeconds,
                                Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(JourneyPlan::costYuan,
                                Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(JourneyPlan::planId,
                                Comparator.nullsLast(Comparator.naturalOrder())))
                .orElse(null);
    }

    /** 费用最小；同费用取耗时短、planId 小。 */
    private static JourneyPlan cheapest(List<JourneyPlan> front) {
        return front.stream()
                .min(Comparator.comparing(JourneyPlan::costYuan,
                                Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(JourneyPlan::totalDurationSeconds,
                                Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(JourneyPlan::planId,
                                Comparator.nullsLast(Comparator.naturalOrder())))
                .orElse(null);
    }

    /**
     * 膝点：各维度按前沿内的最小/最大值归一化到 [0,1]，取离理想点 (0,0,0,0)
     * 欧氏距离最小的方案。归一化是为了让秒、元、米、次数可以相加；未知值按最差 1.0 计。
     */
    private static JourneyPlan knee(List<JourneyPlan> front) {
        double minDuration = minValue(front,
                plan -> plan.totalDurationSeconds() == null ? Double.NaN : plan.totalDurationSeconds());
        double maxDuration = maxValue(front,
                plan -> plan.totalDurationSeconds() == null ? Double.NaN : plan.totalDurationSeconds());
        double minCost = minValue(front,
                plan -> plan.costYuan() == null ? Double.NaN : plan.costYuan().doubleValue());
        double maxCost = maxValue(front,
                plan -> plan.costYuan() == null ? Double.NaN : plan.costYuan().doubleValue());
        double minWalk = minValue(front,
                plan -> plan.totalWalkingMeters() == null ? Double.NaN : plan.totalWalkingMeters().doubleValue());
        double maxWalk = maxValue(front,
                plan -> plan.totalWalkingMeters() == null ? Double.NaN : plan.totalWalkingMeters().doubleValue());
        double minTransfer = minValue(front,
                plan -> plan.transferCount() == null ? Double.NaN : plan.transferCount());
        double maxTransfer = maxValue(front,
                plan -> plan.transferCount() == null ? Double.NaN : plan.transferCount());

        JourneyPlan best = null;
        double bestDistance = Double.POSITIVE_INFINITY;
        for (JourneyPlan candidate : front) {
            double distance = square(normalize(candidate.totalDurationSeconds(), minDuration, maxDuration))
                    + square(normalize(candidate.costYuan(), minCost, maxCost))
                    + square(normalize(candidate.totalWalkingMeters(), minWalk, maxWalk))
                    + square(normalize(candidate.transferCount(), minTransfer, maxTransfer));
            if (distance < bestDistance || (distance == bestDistance && betterPlanId(candidate, best))) {
                bestDistance = distance;
                best = candidate;
            }
        }
        return best;
    }

    private static boolean betterPlanId(JourneyPlan candidate, JourneyPlan current) {
        if (current == null) {
            return true;
        }
        String candidateId = candidate.planId();
        String currentId = current.planId();
        if (candidateId == null) {
            return false;
        }
        return currentId == null || candidateId.compareTo(currentId) < 0;
    }

    private static double minValue(List<JourneyPlan> front, ToDoubleFunction<JourneyPlan> metric) {
        double min = Double.POSITIVE_INFINITY;
        for (JourneyPlan plan : front) {
            double value = metric.applyAsDouble(plan);
            if (!Double.isNaN(value)) {
                min = Math.min(min, value);
            }
        }
        return min;
    }

    private static double maxValue(List<JourneyPlan> front, ToDoubleFunction<JourneyPlan> metric) {
        double max = Double.NEGATIVE_INFINITY;
        for (JourneyPlan plan : front) {
            double value = metric.applyAsDouble(plan);
            if (!Double.isNaN(value)) {
                max = Math.max(max, value);
            }
        }
        return max;
    }

    private static double normalize(Integer value, double min, double max) {
        return value == null ? 1.0 : normalize(value.doubleValue(), min, max);
    }

    private static double normalize(BigDecimal value, double min, double max) {
        return value == null ? 1.0 : normalize(value.doubleValue(), min, max);
    }

    private static double normalize(double value, double min, double max) {
        if (!(max > min)) {
            return 0.0;
        }
        return (value - min) / (max - min);
    }

    private static double square(double value) {
        return value * value;
    }

    /** 扩展实数比较：null 视为 +∞（最差）；两个 null 相等。 */
    private static boolean le(Integer a, Integer b) {
        if (a == null) {
            return b == null;
        }
        return b == null || a <= b;
    }

    private static boolean lt(Integer a, Integer b) {
        return a != null && (b == null || a < b);
    }

    private static boolean le(BigDecimal a, BigDecimal b) {
        if (a == null) {
            return b == null;
        }
        return b == null || a.compareTo(b) <= 0;
    }

    private static boolean lt(BigDecimal a, BigDecimal b) {
        return a != null && (b == null || a.compareTo(b) < 0);
    }
}
