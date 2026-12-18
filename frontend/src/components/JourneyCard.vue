<template>
  <view
    class="journey-card"
    aria-role="button"
    :aria-pressed="selected"
    :aria-label="cardLabel"
    :class="{ accessible: colorAccess,  'journey-card-selected': selected, 'theme-dark': dark }"
    :data-plan-id="plan.planId"
    hover-class="journey-card-hover"
    :hover-stay-time="60"
    @tap="onSelect"
  >
    <view class="jc-head">
      <view class="jc-head-main">
        <text class="jc-index">{{ plan.label || '方案 ' + (index + 1) }}</text>
        <text v-if="selected" class="jc-badge">当前方案</text>
      </view>
      <text class="jc-gate">出校点 {{ gateText }}</text>
    </view>

    <view class="jc-hero">
      <view class="jc-hero-item">
        <text class="jc-hero-label">全程耗时</text>
        <text class="jc-hero-value">{{ durationText }}</text>
      </view>
      <view class="jc-hero-divider"></view>
      <view class="jc-hero-item">
        <text class="jc-hero-label">预计到达</text>
        <view class="jc-hero-arrival">
          <text class="jc-hero-value jc-hero-value-arrival">{{ arrivalText }}</text>
          <text v-if="crossDay" class="jc-cross-day">跨日</text>
        </view>
      </view>
    </view>

    <view class="jc-metrics">
      <view class="jc-metric">
        <text class="jc-metric-label">全程步行</text>
        <text class="jc-metric-value">{{ walkingText }}</text>
      </view>
      <view class="jc-metric">
        <text class="jc-metric-label">换乘</text>
        <text class="jc-metric-value">{{ transferText }}</text>
      </view>
      <view class="jc-metric">
        <text class="jc-metric-label">费用</text>
        <text class="jc-metric-value">{{ costText }}</text>
      </view>
    </view>

    <view v-if="plan.label && plan.totalDistanceMeters != null" class="jc-tap-hint">
      <text class="jc-tap-hint-text">全程 {{ formatWalkingValue(plan.totalDistanceMeters) }}{{ waitText }}</text>
    </view>
    <view v-if="!selected" class="jc-tap-hint">
      <text class="jc-tap-hint-text">点击切换到此方案</text>
    </view>
  </view>
</template>

<script setup lang="ts">
import { colorAccess } from '@/services/color-access';
/** 行程摘要卡片；点击后由页面统一更新选中方案。 */

import { computed } from 'vue';
import type { JourneyPlan } from '@/types/journey';
import {
  formatArrivalTime,
  formatCostValue,
  formatDurationMinutes,
  formatGateName,
  formatTransferValue,
  formatWalkingValue,
  isCrossDayArrival
} from '@/services/journey-format';

interface JourneyCardProps {
  /** 后端返回的实际候选方案，按排序后的数组顺序展示。 */
  plan: JourneyPlan;
  /** 在本次候选数组中的下标，仅用于“方案 N”标题。 */
  index: number;
  /** 是否为页面当前选中的方案。 */
  selected?: boolean;
  /** 是否使用深色模式。 */
  dark?: boolean;
}

const props = withDefaults(defineProps<JourneyCardProps>(), {
  selected: false,
  dark: false
});

const emit = defineEmits<{
  /** 点击卡片：把本卡对应的 planId 交给页面统一维护。 */
  (event: 'select', planId: string): void;
}>();

const durationText = computed(() => formatDurationMinutes(props.plan.totalDurationSeconds));
const arrivalText = computed(() => formatArrivalTime(props.plan.arrivalTime, props.plan.departureTime));
const crossDay = computed(() => isCrossDayArrival(props.plan.arrivalTime, props.plan.departureTime));
const walkingText = computed(() => formatWalkingValue(props.plan.totalWalkingMeters));
const transferText = computed(() => formatTransferValue(props.plan.transferCount));
const costText = computed(() => formatCostValue(props.plan.costYuan));
const waitText = computed(() => {
  const wait = props.plan.segments.find(s => s.mode === 'TAXI_WAIT');
  return wait?.durationSeconds ? ' · 含等车' + formatDurationMinutes(wait.durationSeconds) : '';
});
const gateText = computed(() => formatGateName(props.plan));

const cardLabel = computed(() => [
  props.plan.label || '方案' + (props.index + 1), props.selected ? '当前方案' : '点击切换', gateText.value,
  durationText.value, '预计到达' + arrivalText.value, '步行' + walkingText.value,
  transferText.value, '费用' + costText.value
].join('，'));

function onSelect(): void {
  emit('select', props.plan.planId);
}
</script>

<style scoped>
.journey-card {
  position: relative;
  overflow: hidden;
  margin-top: 18rpx;
  padding: 24rpx 24rpx 20rpx;
  border-radius: 28rpx;
  border: 2rpx solid rgba(15, 23, 42, 0.07);
  background: rgba(255, 255, 255, 0.92);
  box-shadow: 0 6rpx 20rpx rgba(15, 23, 42, 0.05);
}

.journey-card-selected {
  border-color: rgba(0, 122, 255, 0.52);
  background: linear-gradient(165deg, rgba(0, 122, 255, 0.08) 0%, #ffffff 68%);
  box-shadow: 0 12rpx 28rpx rgba(0, 122, 255, 0.14);
}

.journey-card-hover {
  opacity: 0.92;
}

.jc-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12rpx;
}

.jc-head-main {
  display: flex;
  align-items: center;
  gap: 10rpx;
}

.jc-index {
  font-size: 27rpx;
  font-weight: 700;
  color: #1d1d1f;
}

.jc-badge {
  padding: 4rpx 14rpx;
  border-radius: 999rpx;
  font-size: 20rpx;
  font-weight: 600;
  color: #ffffff;
  background: linear-gradient(180deg, #1086ff 0%, #0071e3 100%);
}

.jc-gate {
  font-size: 22rpx;
  font-weight: 600;
  color: #6e6e73;
  background: rgba(118, 118, 128, 0.10);
  padding: 4rpx 14rpx;
  border-radius: 999rpx;
}

.jc-hero {
  margin-top: 18rpx;
  padding: 18rpx 20rpx;
  border-radius: 20rpx;
  background: #f5f5f7;
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.jc-hero-item {
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 4rpx;
}

.jc-hero-divider {
  width: 2rpx;
  height: 52rpx;
  margin: 0 18rpx;
  background: rgba(60, 60, 67, 0.12);
}

.jc-hero-label {
  font-size: 21rpx;
  color: #8e8e93;
  font-weight: 500;
}

.jc-hero-value {
  font-size: 38rpx;
  font-weight: 700;
  color: #1d1d1f;
  line-height: 1.2;
}

.journey-card-selected .jc-hero-value {
  color: #007aff;
}

.jc-hero-arrival {
  display: flex;
  align-items: baseline;
  gap: 8rpx;
}

.jc-hero-value-arrival {
  font-size: 34rpx;
  color: #1d1d1f !important;
}

.jc-cross-day {
  padding: 2rpx 10rpx;
  border-radius: 999rpx;
  font-size: 19rpx;
  font-weight: 600;
  color: #995500;
  background: rgba(255, 159, 10, 0.18);
}

.jc-metrics {
  margin-top: 16rpx;
  display: flex;
  gap: 10rpx;
}

.jc-metric {
  flex: 1;
  padding: 12rpx 14rpx;
  border-radius: 16rpx;
  background: rgba(118, 118, 128, 0.08);
  display: flex;
  flex-direction: column;
  gap: 4rpx;
}

.jc-metric-label {
  font-size: 20rpx;
  color: #8e8e93;
}

.jc-metric-value {
  font-size: 24rpx;
  font-weight: 600;
  color: #1d1d1f;
}

.jc-tap-hint {
  margin-top: 10rpx;
  padding-top: 10rpx;
  border-top: 1rpx solid rgba(60, 60, 67, 0.09);
  text-align: center;
}

.jc-tap-hint-text {
  font-size: 22rpx;
  font-weight: 600;
  color: #007aff;
}

/* ---------- Dark Mode ---------- */
.journey-card.theme-dark {
  border-color: rgba(255, 255, 255, 0.10);
  background: #222630;
  box-shadow: 0 8rpx 24rpx rgba(0, 0, 0, 0.34);
}

.journey-card.theme-dark.journey-card-selected {
  border-color: rgba(64, 156, 255, 0.65);
  background: linear-gradient(165deg, rgba(10, 132, 255, 0.20) 0%, #222630 68%);
  box-shadow: 0 12rpx 30rpx rgba(0, 0, 0, 0.45);
}

.journey-card.theme-dark .jc-index,
.journey-card.theme-dark .jc-hero-value,
.journey-card.theme-dark .jc-metric-value {
  color: #f5f5f7;
}

.journey-card.theme-dark.journey-card-selected .jc-hero-value {
  color: #409cff;
}

.journey-card.theme-dark .jc-hero-value-arrival {
  color: #f5f5f7 !important;
}

.journey-card.theme-dark .jc-gate {
  color: #d1d1d6;
  background: rgba(255, 255, 255, 0.10);
}

.journey-card.theme-dark .jc-hero {
  background: rgba(255, 255, 255, 0.06);
}

.journey-card.theme-dark .jc-hero-divider {
  background: rgba(255, 255, 255, 0.12);
}

.journey-card.theme-dark .jc-metric {
  background: rgba(255, 255, 255, 0.06);
}

.journey-card.theme-dark .jc-hero-label,
.journey-card.theme-dark .jc-metric-label {
  color: #98989d;
}

.journey-card.theme-dark .jc-tap-hint {
  border-top-color: rgba(255, 255, 255, 0.10);
}

.journey-card.theme-dark .jc-tap-hint-text {
  color: #409cff;
}
.accessible .jc-badge { background: #005A91 !important; color: #fff !important; font-weight: 700; text-decoration: underline; }
</style>
