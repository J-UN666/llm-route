<template>
  <view
    class="journey-detail"
    :class="{ 'journey-detail-empty': !model.hasPlan, 'theme-dark': dark }"
    :data-plan-id="model.planId || ''"
    :data-segment-count="model.segments.length"
  >
    <view class="jd-head">
      <view class="jd-head-main">
        <text class="jd-title">分段明细</text>
        <text class="jd-count" v-if="model.hasPlan">{{ model.segments.length }} 段</text>
      </view>
      <button v-if="model.hasPlan" class="jd-copy" @tap="copyJourney">复制行程</button>
    </view>

    <!-- 空计划：明确清空状态 -->
    <view v-if="!model.hasPlan" class="jd-empty">
      <text class="jd-empty-ico">◌</text>
      <text class="jd-empty-title">暂无分段明细</text>
      <text class="jd-empty-text">{{ model.emptyText }}</text>
    </view>

    <template v-else>
      <!-- 方案摘要：校园步行到校门，再换乘城市公交/地铁并到达 -->
      <view class="jd-summary">
        <view v-if="plan?.gateId || plan?.gateExitPoint" class="jd-summary-row">
          <text class="jd-summary-label">出校点</text>
          <text class="jd-summary-value">{{ gateText }}</text>
        </view>
        <view class="jd-summary-row">
          <text class="jd-summary-label">出发 / 到达</text>
          <text class="jd-summary-value">{{ departureText }} → {{ arrivalText }}</text>
          <text v-if="crossDay" class="jd-summary-note jd-cross-day">跨日</text>
        </view>
        <view class="jd-summary-grid">
          <view class="jd-summary-cell">
            <text class="jd-cell-label">全程</text>
            <text class="jd-cell-value">{{ durationText }}</text>
          </view>
          <view class="jd-summary-cell">
            <text class="jd-cell-label">步行</text>
            <text class="jd-cell-value">{{ walkingText }}</text>
          </view>
          <view class="jd-summary-cell">
            <text class="jd-cell-label">换乘</text>
            <text class="jd-cell-value">{{ transferText }}</text>
          </view>
          <view class="jd-summary-cell">
            <text class="jd-cell-label">费用</text>
            <text class="jd-cell-value">{{ costText }}</text>
          </view>
        </view>
      </view>

      <view class="jd-list">
        <view
          v-for="segment in model.segments"
          :key="segment.sequence"
          class="jd-seg"
          :class="[`jd-seg-${segment.category}`, { 'jd-seg-missing': !segment.hasGeometry }]"
          :data-sequence="segment.sequence"
          :data-mode="segment.mode"
        >
          <view class="jd-seg-head">
            <view class="jd-seq" :style="{ backgroundColor: colorAccess ? routeColor(segment.category) : segment.color }">
              <text class="jd-seq-text">{{ segment.sequence }}</text>
            </view>
            <text class="jd-mode" :style="{ color: colorAccess ? routeColor(segment.category, dark) : segment.color }">{{ segment.modeLabel }}</text>
            <text v-if="segment.categoryLabel !== segment.modeLabel" class="jd-category">{{ segment.categoryLabel }}</text>
            <text class="jd-seg-duration">{{ segment.durationText }}</text>
          </view>

          <text class="jd-desc">{{ segment.description }}</text>

          <view v-if="segment.lineText" class="jd-line">
            <text class="jd-line-text">{{ segment.lineText }}</text>
          </view>

          <view v-if="segment.stationText" class="jd-station">
            <text class="jd-station-text">{{ segment.stationText }}</text>
          </view>

          <view v-if="segment.mode !== 'TAXI_WAIT'" class="jd-metrics">
            <text class="jd-metric">{{ segment.distanceText }}</text>
          </view>

          <text v-if="!segment.hasGeometry && segment.mode !== 'TAXI_WAIT'"  class="jd-trace-text">此路段仅提供文字说明</text>
        </view>
      </view>

      <view v-if="!model.sequenceComplete" class="jd-warn">
        路线分段信息不完整，建议重新查询。
      </view>
      <view v-if="model.missingGeometryCount > 0" class="jd-warn">
        部分路段缺少地图轨迹。
      </view>
    </template>
  </view>
</template>

<script setup lang="ts">
import { colorAccess, routeColor } from '@/services/color-access';
/** 所选行程的分段说明和汇总信息。 */

import { computed } from 'vue';
import type { JourneyPlan } from '@/types/journey';
import { buildJourneyDetailModel } from '@/services/journey-detail';
import {
  formatArrivalTime,
  formatCostValue,
  formatDurationMinutes,
  formatGateName,
  formatTransferValue,
  formatWalkingValue,
  isCrossDayArrival
} from '@/services/journey-format';

interface JourneyDetailProps {
  /** 页面当前选中的方案；失败或无方案时为 null。 */
  plan: JourneyPlan | null;
  /** 是否使用深色模式。 */
  dark?: boolean;
  demo?: boolean;
}

const props = withDefaults(defineProps<JourneyDetailProps>(), {
  dark: false
});

const model = computed(() => buildJourneyDetailModel(props.plan));

const gateText = computed(() => (props.plan ? formatGateName(props.plan) : '未提供'));
const durationText = computed(() =>
  props.plan ? formatDurationMinutes(props.plan.totalDurationSeconds) : '未提供'
);
const walkingText = computed(() =>
  props.plan ? formatWalkingValue(props.plan.totalWalkingMeters) : '未提供'
);
const transferText = computed(() =>
  props.plan ? formatTransferValue(props.plan.transferCount) : '未提供'
);
const costText = computed(() => (props.plan ? formatCostValue(props.plan.costYuan) : '未提供'));
const departureText = computed(() => {
  if (!props.plan) return '未提供';
  return formatArrivalTime(props.plan.departureTime, props.plan.departureTime);
});
const arrivalText = computed(() =>
  props.plan ? formatArrivalTime(props.plan.arrivalTime, props.plan.departureTime) : '未提供'
);
const crossDay = computed(() =>
  props.plan ? isCrossDayArrival(props.plan.arrivalTime, props.plan.departureTime) : false
);

function copyJourney(): void {
  const plan = props.plan;
  if (!plan) return;
  const lines = [
    props.demo ? '交大智行 · 离线示例（非实时路线）' : '交大智行 · 出行参考',
    [plan.gateExitPoint?.name, plan.destinationPoint?.name].filter(Boolean).join(' → '),
    departureText.value + ' → ' + arrivalText.value + ' · 全程 ' + durationText.value,
    ...model.value.segments.map(step =>
      [step.sequence + '. ' + step.description, step.lineText, step.stationText, step.durationText].filter(Boolean).join(' · ')
    )
  ];
  uni.setClipboardData({
    data: lines.filter(Boolean).join('\n'),
    fail: () => uni.showToast({ title: '复制失败，请检查剪贴板权限', icon: 'none' })
  });
}
</script>

<style scoped>
.journey-detail {
  margin-top: 22rpx;
  padding: 24rpx;
  border-radius: 28rpx;
  border: 1rpx solid rgba(15, 23, 42, 0.07);
  background: rgba(255, 255, 255, 0.92);
  box-shadow: 0 6rpx 20rpx rgba(15, 23, 42, 0.05);
}

.journey-detail-empty {
  background: rgba(255, 255, 255, 0.78);
}

.jd-copy {
  margin: 0;
  padding: 0 20rpx;
  font-size: 26rpx;
  line-height: 80rpx;
  border-radius: 20rpx;
  background: rgba(0, 112, 235, 0.09);
  color: #0056b8;
}
.theme-dark .jd-copy { color: #91caff; }

.jd-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8rpx;
}

.jd-head-main {
  display: flex;
  align-items: center;
  gap: 12rpx;
}

.jd-title {
  font-size: 30rpx;
  font-weight: 700;
  color: #1d1d1f;
}

.jd-count {
  padding: 4rpx 14rpx;
  border-radius: 999rpx;
  font-size: 21rpx;
  font-weight: 600;
  color: #007aff;
  background: rgba(0, 122, 255, 0.12);
}

.jd-empty {
  margin-top: 18rpx;
  padding: 36rpx 24rpx;
  border-radius: 20rpx;
  background: #f5f5f7;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8rpx;
  text-align: center;
}

.jd-empty-ico {
  font-size: 40rpx;
  color: #8e8e93;
}

.jd-empty-title {
  font-size: 27rpx;
  font-weight: 600;
  color: #1d1d1f;
}

.jd-empty-text {
  font-size: 23rpx;
  color: #6e6e73;
}

.jd-summary {
  margin-top: 18rpx;
  padding: 20rpx;
  border-radius: 20rpx;
  background: #f5f5f7;
  display: flex;
  flex-direction: column;
  gap: 10rpx;
}

.jd-summary-row {
  display: flex;
  align-items: center;
  gap: 10rpx;
  flex-wrap: wrap;
}

.jd-summary-label {
  font-size: 22rpx;
  color: #8e8e93;
  min-width: 112rpx;
}

.jd-summary-value {
  font-size: 24rpx;
  font-weight: 600;
  color: #1d1d1f;
}

.jd-cross-day {
  padding: 2rpx 10rpx;
  border-radius: 999rpx;
  font-size: 19rpx;
  font-weight: 600;
  color: #995500;
  background: rgba(255, 159, 10, 0.18);
}

.jd-summary-grid {
  margin-top: 8rpx;
  display: flex;
  gap: 8rpx;
}

.jd-summary-cell {
  flex: 1;
  padding: 12rpx 8rpx;
  border-radius: 14rpx;
  background: rgba(255, 255, 255, 0.90);
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 4rpx;
}

.jd-cell-label {
  font-size: 19rpx;
  color: #8e8e93;
}

.jd-cell-value {
  font-size: 23rpx;
  font-weight: 700;
  color: #1d1d1f;
}

.jd-list {
  margin-top: 18rpx;
  display: flex;
  flex-direction: column;
  gap: 14rpx;
}

.jd-seg {
  padding: 18rpx 20rpx;
  border-radius: 20rpx;
  background: #f8f8fa;
  border: 1rpx solid rgba(15, 23, 42, 0.06);
  display: flex;
  flex-direction: column;
  gap: 8rpx;
}

.jd-seg-missing {
  border-style: dashed;
  border-color: rgba(255, 159, 10, 0.45);
}

.jd-seg-head {
  display: flex;
  align-items: center;
  gap: 10rpx;
}

.jd-seq {
  width: 36rpx;
  height: 36rpx;
  border-radius: 50%;
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.jd-seq-text {
  font-size: 21rpx;
  font-weight: 700;
  color: #ffffff;
}

.jd-mode {
  font-size: 25rpx;
  font-weight: 700;
}

.jd-category {
  padding: 2rpx 12rpx;
  border-radius: 999rpx;
  font-size: 20rpx;
  color: #6e6e73;
  background: rgba(118, 118, 128, 0.12);
}

.jd-seg-duration {
  margin-left: auto;
  font-size: 24rpx;
  font-weight: 700;
  color: #1d1d1f;
}

.jd-desc {
  font-size: 25rpx;
  color: #1d1d1f;
  line-height: 1.5;
}

.jd-line-text {
  display: inline-block;
  padding: 4rpx 14rpx;
  border-radius: 10rpx;
  font-size: 22rpx;
  font-weight: 600;
  color: #007aff;
  background: rgba(0, 122, 255, 0.11);
}

.jd-station-text {
  font-size: 23rpx;
  color: #515154;
}

.jd-metrics {
  display: flex;
  align-items: center;
  gap: 12rpx;
}

.jd-metric {
  font-size: 21rpx;
  color: #8e8e93;
}

.jd-trace-text {
  font-size: 23rpx;
  color: #73520c;
}

.jd-warn {
  margin-top: 14rpx;
  padding: 14rpx 18rpx;
  border-radius: 16rpx;
  background: rgba(255, 159, 10, 0.14);
  border: 1rpx solid rgba(255, 159, 10, 0.30);
  color: #995500;
  font-size: 22rpx;
}

/* ---------- Dark Mode ---------- */
.journey-detail.theme-dark {
  border-color: rgba(255, 255, 255, 0.10);
  background: #222630;
  box-shadow: 0 8rpx 24rpx rgba(0, 0, 0, 0.34);
}

.journey-detail.theme-dark .jd-title,
.journey-detail.theme-dark .jd-empty-title,
.journey-detail.theme-dark .jd-summary-value,
.journey-detail.theme-dark .jd-cell-value,
.journey-detail.theme-dark .jd-seg-duration,
.journey-detail.theme-dark .jd-desc {
  color: #f5f5f7;
}

.journey-detail.theme-dark .jd-count {
  color: #409cff;
  background: rgba(10, 132, 255, 0.22);
}

.journey-detail.theme-dark .jd-empty,
.journey-detail.theme-dark .jd-summary,
.journey-detail.theme-dark .jd-seg {
  background: rgba(255, 255, 255, 0.06);
  border-color: rgba(255, 255, 255, 0.08);
}

.journey-detail.theme-dark .jd-summary-cell {
  background: rgba(255, 255, 255, 0.07);
}

.journey-detail.theme-dark .jd-category {
  color: #d1d1d6;
  background: rgba(255, 255, 255, 0.10);
}

.journey-detail.theme-dark .jd-station-text {
  color: #d1d1d6;
}

.journey-detail.theme-dark .jd-empty-text,
.journey-detail.theme-dark .jd-summary-label,
.journey-detail.theme-dark .jd-cell-label,
.journey-detail.theme-dark .jd-metric,
.journey-detail.theme-dark .jd-trace-text {
  color: #98989d;
}

.journey-detail.theme-dark .jd-line-text {
  color: #64b5ff;
  background: rgba(10, 132, 255, 0.22);
}

.journey-detail.theme-dark .jd-warn {
  color: #ffd60a;
  background: rgba(255, 159, 10, 0.16);
}
</style>
