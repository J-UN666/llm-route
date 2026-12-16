<template>
  <view class="place-picker" :class="{ 'place-picker-error': !!errorText, 'theme-dark': dark }">
    <!-- 字段标题 -->
    <view class="pp-label">
      <text v-if="tagText" class="pp-tag" :class="tagTheme === 'end' ? 'pp-tag-end' : 'pp-tag-start'">
        {{ tagText }}
      </text>
      <text class="pp-label-text">{{ label }}</text>
      <text v-if="required" class="pp-required">*</text>
      <text class="pp-scope">{{ scope === 'CITY' ? '城市' : '校内' }}</text>
      <text v-if="selected" class="pp-selected-badge">已确认</text>
    </view>

    <!-- 输入框：输入变化即清除已选 ID，300ms 防抖后搜索 -->
    <view class="pp-input-wrap">
      <input
        class="pp-input"
        :aria-label="label + (selected ? '，已确认' : '，输入后请选择候选地点')"
        :value="inputText"
        :focus="focusFlag"
        type="text"
        :maxlength="40"
        :placeholder="placeholder"
        placeholder-class="pp-ph"
        confirm-type="search"
        @input="onInput"
        @focus="onFocus"
        @blur="onBlur"
        @confirm="onConfirm"
      />
      <view v-if="inputText" class="pp-clear" aria-role="button" :aria-label="'清空' + label" @tap.stop="onClearTap">
        <text class="pp-clear-text">×</text>
      </view>
    </view>

    <text v-if="errorText" class="pp-error-text">{{ errorText }}</text>

    <text v-if="selected?.address" class="pp-selected-meta">{{ selected.address }}</text>

    <!-- 候选面板 -->
    <view v-if="panelOpen && !selected" class="pp-panel">
      <view class="pp-panel-head">
        <text class="pp-panel-title">{{ panelTitle }}</text>
        <text v-if="inputText.trim()" class="pp-panel-keyword">“{{ inputText.trim() }}”</text>
      </view>

      <view v-if="searching" class="pp-panel-loading">
        <view class="pp-spinner"></view>
        <text>正在搜索{{ scope === 'CITY' ? '城市目的地' : '校园地点' }}…</text>
      </view>

      <view v-else-if="searchError" class="pp-panel-error">
        <text class="pp-error-title">地点搜索失败</text>
        <text class="pp-error-detail">{{ searchError }}</text>
        <view class="pp-error-retry" aria-role="button" @tap.stop="retrySearch">
          <text>重试搜索</text>
        </view>
      </view>

      <view v-else-if="!inputText.trim() && scope === 'CITY'" class="pp-panel-empty">
        <text class="pp-empty-text">{{ demoCity ? '示例目的地为天府广场和春熙路' : '请输入城市地点名称' }}</text>
      </view>

      <view v-else-if="demoCity && !choices.length" class="pp-panel-empty">
        <text class="pp-empty-text">演示模式请选择天府广场或春熙路。</text>
      </view>

      <view v-else-if="items.length && !choices.length" class="pp-panel-empty">
        <text class="pp-empty-text">{{ scope === 'CAMPUS' ? '该地点暂未开放步行路线，清空后可查看其他起点' : '该地点暂不可选，请换一个地址' }}</text>
      </view>

      <view v-else-if="items.length === 0" class="pp-panel-empty">
        <text class="pp-empty-text">没有找到“{{ inputText.trim() }}”相关地点。</text>
        <text class="pp-empty-sub">可换用全称、别名或更短的关键词。</text>
      </view>

      <view v-else class="pp-list">
        <view
          v-for="(item, index) in choices"
          :key="item.id"
          class="pp-candidate"
          aria-role="button"
          @tap.stop="onCandidateTap(item)"
        >
          <view class="pp-candidate-main">
            <view class="pp-candidate-title-row">
              <text class="pp-candidate-name">{{ item.name }}</text>
              <text v-if="duplicateCount(item.name) > 1" class="pp-candidate-dup">
                同名 {{ duplicateIndex(index) }}/{{ duplicateCount(item.name) }}
              </text>
            </view>
            <text v-if="item.address" class="pp-candidate-meta">{{ item.address }}</text>
          </view>
          <view class="pp-candidate-action">
            <text>选择</text>
          </view>
        </view>
      </view>

      <text v-if="hasDuplicateName" class="pp-panel-note">
        有多个同名地点，请核对地址后选择。
      </text>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue';
import type { PlaceCandidate, PlaceScope } from '@/types/journey';
import { createDebouncedTask, DEMO_MODE, searchPlaces, toJourneyUiError } from '@/services/api';

/** 地点输入与确认。防抖搜索并丢弃旧响应，修改文本时清除选择；只允许选择可算路地点。 */

const props = withDefaults(
  defineProps<{
    modelValue: string;
    scope: PlaceScope;
    label: string;
    tagText?: string;
    tagTheme?: 'start' | 'end';
    placeholder?: string;
    errorText?: string;
    required?: boolean;
    dark?: boolean;
  }>(),
  {
    tagText: '',
    tagTheme: 'start',
    placeholder: '输入关键词搜索地点',
    errorText: '',
    required: true,
    dark: false
  }
);

const emit = defineEmits<{
  (event: 'update:modelValue', value: string): void;
  (event: 'select', place: PlaceCandidate): void;
  (event: 'clear'): void;
}>();

const inputText = ref(props.modelValue);
const selected = ref<PlaceCandidate | null>(null);
const items = ref<PlaceCandidate[]>([]);
const searching = ref(false);
const searchError = ref('');
const panelOpen = ref(false);
const demoCity = DEMO_MODE && props.scope === 'CITY';
const choices = computed(() => items.value.filter(item =>
  item.routingReady && (!demoCity || item.id === 'C01' || item.id === 'C02')
));
const focusFlag = ref(false);

const searchVersion = ref(0);
/* 当前候选列表对应的关键词：输入变化后旧列表立即失效，避免防抖期间确认旧候选 */
const resultsKeyword = ref('');
const searchDebouncer = createDebouncedTask(300);
let blurTimer: ReturnType<typeof setTimeout> | null = null;

watch(
  () => props.modelValue,
  (value) => {
    if (value === inputText.value) return;
    searchVersion.value += 1;
    searchDebouncer.cancel();
    searchError.value = '';
    searching.value = false;
    inputText.value = value;
    if (selected.value && value !== selected.value.name) {
      selected.value = null;
      emit('clear');
    }
    if (value.trim() !== resultsKeyword.value) {
      items.value = [];
      resultsKeyword.value = '';
    }
  }
);

const panelTitle = computed(() => {
  if (props.scope === 'CITY') return '城市目的地候选';
  return '可选起点';
});

const hasDuplicateName = computed(() => new Set(choices.value.map(item => item.name)).size < choices.value.length);

function duplicateCount(name: string): number {
  return choices.value.filter(item => item.name === name).length;
}

function duplicateIndex(index: number): number {
  return choices.value.slice(0, index + 1).filter(item => item.name === choices.value[index]?.name).length;
}

/* ---------------- 搜索与版本控制 ---------------- */

function runSearch(keyword: string, version: number): void {
  searching.value = true;
  searchError.value = '';
  searchPlaces(keyword, props.scope)
    .then((list) => {
      if (version !== searchVersion.value) {
        return;
      }
      items.value = list;
      resultsKeyword.value = keyword;
    })
    .catch((error) => {
      if (version !== searchVersion.value) {
        return;
      }
      items.value = [];
      resultsKeyword.value = '';
      searchError.value = toJourneyUiError(error).hint;
    })
    .finally(() => {
      if (version === searchVersion.value) searching.value = false;
    });
}

function scheduleSearch(immediate: boolean): void {
  const keyword = inputText.value.trim();
  searchVersion.value += 1;
  const version = searchVersion.value;
  searchDebouncer.cancel();
  searchError.value = '';
  // 关键词一变，旧候选立即失效：面板不再展示、也不允许确认上一关键词的结果
  if (keyword !== resultsKeyword.value) {
    items.value = [];
    resultsKeyword.value = '';
  }
  if ((!keyword && props.scope === 'CITY') || selected.value) {
    items.value = [];
    searching.value = false;
    return;
  }
  // 防抖等待期也进入加载态，避免旧候选在 300ms 内仍可被点击
  searching.value = true;
  if (immediate) {
    runSearch(keyword, version);
    return;
  }
  searchDebouncer.schedule(() => {
    runSearch(keyword, version);
  });
}

function retrySearch(): void {
  scheduleSearch(true);
}

/* ---------------- 输入交互 ---------------- */

interface PickerInputEvent {
  detail?: { value?: string };
}

function onInput(event: Event): void {
  // uni-app 小程序 input 事件是 { detail: { value } }，Vue 模板类型按 DOM Event 约束，这里做窄化转换。
  const pickerEvent = event as unknown as PickerInputEvent;
  const value =
    pickerEvent && pickerEvent.detail && typeof pickerEvent.detail.value === 'string'
      ? pickerEvent.detail.value
      : '';
  inputText.value = value;
  emit('update:modelValue', value);
  panelOpen.value = true;
  if (selected.value) {
    selected.value = null;
    emit('clear');
  }
  scheduleSearch(false);
}

function onFocus(): void {
  if (blurTimer !== null) clearTimeout(blurTimer);
  blurTimer = null;
  panelOpen.value = true;
  if (!selected.value && items.value.length === 0 && !searching.value) {
    scheduleSearch(true);
  }
}

function onBlur(): void {
  focusFlag.value = false;
  if (blurTimer !== null) clearTimeout(blurTimer);
  blurTimer = setTimeout(() => {
    blurTimer = null;
    panelOpen.value = false;
  }, 220);
}

function onConfirm(): void {
  if (inputText.value.trim()) scheduleSearch(true);
}

function onClearTap(): void {
  applySelection(null);
  panelOpen.value = true;
  scheduleSearch(true);
  focusFlag.value = true;
  setTimeout(() => {
    focusFlag.value = false;
  }, 300);
}

/* ---------------- 选择确认 ---------------- */

function onCandidateTap(place: PlaceCandidate): void {
  if (searching.value || !place.routingReady || resultsKeyword.value !== inputText.value.trim()
      || !choices.value.some(item => item.id === place.id)) return;
  if (blurTimer !== null) clearTimeout(blurTimer);
  blurTimer = null;
  applySelection(place);
  if (typeof uni.hideKeyboard === 'function') {
    uni.hideKeyboard();
  }
}

/* ---------------- 对外方法（交换起终点 / 校验定位 / 重置） ---------------- */

function applySelection(place: PlaceCandidate | null): void {
  searchVersion.value += 1;
  searchDebouncer.cancel();
  searching.value = false;
  searchError.value = '';
  items.value = [];
  resultsKeyword.value = '';
  panelOpen.value = false;
  if (place) {
    selected.value = place;
    inputText.value = place.name;
    emit('update:modelValue', place.name);
    emit('select', place);
    return;
  }
  const hadSelection = selected.value !== null;
  const hadText = inputText.value.length > 0;
  selected.value = null;
  inputText.value = '';
  if (hadSelection || hadText) {
    emit('update:modelValue', '');
    emit('clear');
  }
}

function reset(): void {
  applySelection(null);
}

function focus(): void {
  panelOpen.value = true;
  focusFlag.value = false;
  setTimeout(() => {
    focusFlag.value = true;
  }, 30);
}

onBeforeUnmount(() => {
  searchVersion.value += 1;
  searchDebouncer.cancel();
  if (blurTimer !== null) clearTimeout(blurTimer);
});

defineExpose({ applySelection, reset, focus });

</script>

<style>
.place-picker {
  padding: 2rpx 0 6rpx;
}

.pp-label {
  display: flex;
  align-items: center;
  gap: 10rpx;
  margin-bottom: 10rpx;
}

.pp-tag {
  width: 34rpx;
  height: 34rpx;
  border-radius: 50%;
  display: flex;
  align-items: center;
  justify-content: center;
  color: #ffffff;
  font-size: 20rpx;
  font-weight: 700;
  line-height: 1;
  flex-shrink: 0;
}

.pp-tag-start {
  background: linear-gradient(180deg, #34c759, #248a3d);
  box-shadow: 0 4rpx 10rpx rgba(40, 205, 65, 0.28);
}

.pp-tag-end {
  background: linear-gradient(180deg, #ff453a, #d70015);
  box-shadow: 0 4rpx 10rpx rgba(255, 59, 48, 0.28);
}

.pp-label-text {
  font-size: 24rpx;
  font-weight: 600;
  color: #515154;
  line-height: 1.4;
}

.pp-required {
  color: #ff3b30;
  font-size: 23rpx;
  line-height: 1;
}

.pp-scope {
  font-size: 19rpx;
  font-weight: 600;
  color: #6e6e73;
  background: rgba(118, 118, 128, 0.12);
  border-radius: 999rpx;
  padding: 2rpx 14rpx;
  line-height: 1.5;
}

.pp-selected-badge {
  margin-left: auto;
  font-size: 19rpx;
  font-weight: 600;
  color: #16794b;
  background: rgba(40, 205, 65, 0.16);
  border-radius: 999rpx;
  padding: 2rpx 14rpx;
  line-height: 1.5;
}

.pp-input-wrap {
  position: relative;
  display: flex;
  align-items: center;
}

.pp-input {
  flex: 1;
  height: 82rpx;
  box-sizing: border-box;
  padding: 0 88rpx 0 22rpx;
  border: 2rpx solid rgba(15, 23, 42, 0.08);
  border-radius: 20rpx;
  background: rgba(118, 118, 128, 0.08);
  color: #1d1d1f;
  font-size: 26rpx;
}

.place-picker-error .pp-input {
  border-color: rgba(255, 59, 48, 0.55);
  background: rgba(255, 59, 48, 0.06);
}

.pp-ph {
  color: #8e8e93;
}

.pp-clear {
  position: absolute;
  right: 0;
  top: 0;
  bottom: 0;
  width: 88rpx;
  display: flex;
  align-items: center;
  justify-content: center;
}

.pp-clear-text {
  font-size: 34rpx;
  color: #8e8e93;
  line-height: 1;
}

.pp-error-text {
  display: block;
  margin-top: 8rpx;
  font-size: 22rpx;
  color: #d70015;
  line-height: 1.5;
}

.pp-selected-meta {
  display: block;
  margin-top: 4rpx;
  font-size: 21rpx;
  color: #6e6e73;
  line-height: 1.5;
  word-break: break-all;
}

/* ---------- 候选面板 ---------- */
.pp-panel {
  margin-top: 12rpx;
  border-radius: 22rpx;
  background: rgba(255, 255, 255, 0.96);
  border: 1rpx solid rgba(15, 23, 42, 0.09);
  box-shadow: 0 14rpx 36rpx rgba(15, 23, 42, 0.12);
  overflow: hidden;
}

.pp-panel-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12rpx;
  padding: 16rpx 22rpx;
  background: #f5f5f7;
  border-bottom: 1rpx solid rgba(60, 60, 67, 0.10);
}

.pp-panel-title {
  font-size: 22rpx;
  font-weight: 700;
  color: #1d1d1f;
}

.pp-panel-keyword {
  font-size: 21rpx;
  color: #8e8e93;
  max-width: 360rpx;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.pp-panel-loading {
  display: flex;
  align-items: center;
  gap: 14rpx;
  padding: 32rpx 24rpx;
  font-size: 22rpx;
  color: #6e6e73;
}

.pp-spinner {
  width: 28rpx;
  height: 28rpx;
  border: 3rpx solid rgba(0, 122, 255, 0.22);
  border-top-color: #007aff;
  border-radius: 50%;
  animation: pp-rotate 0.8s linear infinite;
}

@keyframes pp-rotate {
  from { transform: rotate(0deg); }
  to { transform: rotate(360deg); }
}

.pp-panel-error {
  padding: 24rpx;
}

.pp-error-title {
  display: block;
  font-size: 24rpx;
  font-weight: 700;
  color: #d70015;
  line-height: 1.5;
}

.pp-error-detail {
  display: block;
  margin-top: 6rpx;
  font-size: 21rpx;
  color: #6e6e73;
  line-height: 1.6;
}

.pp-error-retry {
  display: inline-flex;
  margin-top: 16rpx;
  padding: 8rpx 24rpx;
  border-radius: 999rpx;
  background: rgba(0, 122, 255, 0.12);
  color: #007aff;
  font-size: 22rpx;
  font-weight: 600;
  line-height: 1.5;
}

.pp-panel-empty {
  padding: 26rpx 24rpx;
}

.pp-empty-text {
  display: block;
  font-size: 23rpx;
  color: #1d1d1f;
  line-height: 1.6;
}

.pp-empty-sub {
  display: block;
  margin-top: 6rpx;
  font-size: 21rpx;
  color: #8e8e93;
  line-height: 1.6;
}

.pp-list {
  max-height: 620rpx;
  overflow-y: auto;
}

.pp-candidate {
  display: flex;
  align-items: flex-start;
  gap: 14rpx;
  padding: 18rpx 22rpx;
  border-bottom: 1rpx solid rgba(60, 60, 67, 0.08);
}

.pp-candidate:last-child {
  border-bottom: none;
}

.pp-candidate-main {
  flex: 1;
  min-width: 0;
}

.pp-candidate-title-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8rpx;
}

.pp-candidate-name {
  font-size: 26rpx;
  font-weight: 700;
  color: #1d1d1f;
  line-height: 1.4;
}

.pp-candidate-dup {
  font-size: 18rpx;
  font-weight: 600;
  color: #995500;
  background: rgba(255, 159, 10, 0.18);
  border-radius: 999rpx;
  padding: 2rpx 10rpx;
  line-height: 1.5;
}

.pp-candidate-meta {
  display: block;
  margin-top: 5rpx;
  font-size: 20rpx;
  color: #8e8e93;
  line-height: 1.5;
  word-break: break-all;
}

.pp-candidate-action {
  flex-shrink: 0;
  padding: 7rpx 20rpx;
  border-radius: 999rpx;
  background: linear-gradient(155deg, rgba(255, 255, 255, 0.96) 0%, rgba(235, 245, 255, 0.92) 100%);
  border: 1rpx solid rgba(0, 122, 255, 0.25);
  box-shadow: inset 0 1rpx 0 rgba(255, 255, 255, 0.95), 0 4rpx 10rpx rgba(0, 122, 255, 0.10);
  color: #007aff;
  font-size: 21rpx;
  font-weight: 600;
  line-height: 1.5;
}

.pp-panel-note {
  display: block;
  padding: 14rpx 22rpx;
  background: rgba(255, 159, 10, 0.14);
  border-top: 1rpx solid rgba(255, 159, 10, 0.28);
  font-size: 20rpx;
  color: #995500;
  line-height: 1.6;
}

/* ---------- Dark Mode ---------- */
.place-picker.theme-dark .pp-label-text {
  color: #d1d1d6;
}

.place-picker.theme-dark .pp-scope {
  color: #98989d;
  background: rgba(255, 255, 255, 0.10);
}

.place-picker.theme-dark .pp-selected-badge {
  color: #32d74b;
  background: rgba(48, 209, 88, 0.18);
}

.place-picker.theme-dark .pp-input {
  border-color: rgba(255, 255, 255, 0.12);
  background: rgba(255, 255, 255, 0.08);
  color: #f5f5f7;
}

.place-picker.theme-dark .pp-selected-meta {
  color: #98989d;
}

.place-picker.theme-dark .pp-panel {
  background: #1c1f26;
  border-color: rgba(255, 255, 255, 0.12);
  box-shadow: 0 18rpx 44rpx rgba(0, 0, 0, 0.55);
}

.place-picker.theme-dark .pp-panel-head {
  background: #252934;
  border-bottom-color: rgba(255, 255, 255, 0.10);
}

.place-picker.theme-dark .pp-panel-title,
.place-picker.theme-dark .pp-empty-text,
.place-picker.theme-dark .pp-candidate-name {
  color: #f5f5f7;
}

.place-picker.theme-dark .pp-candidate {
  border-bottom-color: rgba(255, 255, 255, 0.08);
}

.place-picker.theme-dark .pp-candidate-action {
  background: linear-gradient(155deg, rgba(10, 132, 255, 0.30) 0%, rgba(10, 132, 255, 0.16) 100%);
  border-color: rgba(64, 156, 255, 0.40);
  color: #64b5ff;
  box-shadow: inset 0 1rpx 0 rgba(255, 255, 255, 0.20);
}

</style>
