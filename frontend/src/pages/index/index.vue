<template>
  <view class="page" :class="{ accessible: colorAccess,  'theme-dark': isDark }">
    <!-- 顶部 Apple 极简标题区（留出右侧微信胶囊安全区） -->
    <view class="apple-hero" :style="{ paddingTop: (statusBarHeight + 8) + 'px' }">
      <view class="hero-top-row">
        <view class="brand-row">
          <view class="brand-mark">
            <image class="brand-emblem" src="/static/brand-emblem.png" mode="aspectFit" />
          </view>
          <view class="brand-text">
            <text class="brand-title">交大智行</text>
            <text class="brand-sub">犀浦校区 · 成都多方式出行规划</text>
          </view>
        </view>
      </view>

      <view class="hero-utility-row">
        <text class="section-eyebrow">选择出行方式</text>
        <view class="hero-actions">
          <ThemeToggle />
          <navigator url="/pages/settings/index" class="glass-pill settings-link" hover-class="glass-pill-hover">
            <text class="glass-pill-ico">⚙</text>
            <text class="glass-pill-text">设置</text>
          </navigator>
        </view>
      </view>
    </view>

    <view class="content">
      <OfflineExampleNotice v-if="offlineNotice" :reason="offlineNotice" :dark="isDark" :disabled="loading" @open="showExample" />
      <view v-if="journeyState.response?.provider === 'DEMO'" class="notice notice-demo">
        <text class="notice-ico">✦</text>
        <text class="notice-text">当前展示离线示例路线</text>
      </view>

      <!-- 双功能区分：直接选择 vs 自然语言问路（液态玻璃双卡） -->
      <view class="mode-grid">
        <view
          class="mode-tile mode-tile-direct" aria-role="button" aria-label="前往直接选择路线"
          hover-class="mode-tile-pressed"
          :hover-stay-time="60"
          @tap="focusDirectPlanner"
        >
          <view class="mode-tile-top">
            <view class="mode-icon mode-icon-direct">
              <text class="mode-icon-glyph">⇄</text>
            </view>
            <view class="mode-badge mode-badge-active">
              <view class="mode-badge-dot"></view>
              <text class="mode-badge-text">当前</text>
            </view>
          </view>
          <text class="mode-tile-title">直接选择</text>
        </view>

        <navigator
          url="/pages/assistant/index"
          class="mode-tile mode-tile-ai"
          hover-class="mode-tile-pressed"
          :hover-stay-time="60"
        >
          <view class="mode-tile-top">
            <image class="mode-orb" src="/static/assistant-orb.png" mode="aspectFit" />
            <view class="mode-badge mode-badge-ai">
              <text class="mode-badge-ai-text">AI ›</text>
            </view>
          </view>
          <text class="mode-tile-title">自然语言问路</text>
        </navigator>
      </view>

      <navigator class="meeting-link" url="/pages/meeting/index">双人会合 · 推荐地点或比较双方路线　›</navigator>
      <view id="direct-planner-card" class="card">
        <view class="card-head">
          <view class="card-title">
            <text class="card-title-text">直接选择</text>
          </view>
          <text class="card-subtitle">校内 → 校门 → 市区</text>
        </view>

        <view class="card-body">
          <view class="stops-group">
            <view id="field-origin">
              <PlacePicker
                ref="originPickerRef"
                v-model="originText"
                class="origin-picker"
                scope="CAMPUS"
                label="校园起点"
                tag-text="起"
                tag-theme="start"
                placeholder="搜索校内起点，如 图书馆 / 天佑斋1号楼"
                :error-text="fieldErrors.origin"
                :dark="isDark"
                @select="onOriginSelect"
                @clear="onOriginClear"
              />
            </view>

            <view class="stops-divider"></view>

            <view id="field-destination">
              <PlacePicker
                ref="destinationPickerRef"
                v-model="destinationText"
                class="destination-picker"
                scope="CITY"
                label="城市终点"
                tag-text="终"
                tag-theme="end"
                placeholder="搜索城市目的地，如 天府广场 / 成都东客站"
                :error-text="fieldErrors.destination"
                :dark="isDark"
                @select="onDestinationSelect"
                @clear="onDestinationClear"
              />
            </view>
          </view>

          <view class="field">
            <text class="field-label-text">规划方式</text>
            <view class="pref-row">
              <view v-for="opt in choices" :key="opt.id" class="pref" aria-role="button"
                :aria-pressed="kind === opt.id" :class="{'pref-active':kind === opt.id}" @tap="changeKind(opt.id)">
                <text class="pref-label">{{ opt.name }}</text>
              </view>
            </view>
            <text class="summary-line">{{ hint }}</text>
          </view>
          <view id="field-departure" class="field">
            <view class="field-label">
              <text class="field-label-text">{{ kind === 'latest' ? '最迟到达时间' : '出发时间' }}</text>
              <text class="required-mark">*</text>
              <text class="tz-badge">北京时间</text>
            </view>
            <view class="time-row">
              <picker class="date-picker" mode="date" :value="departureDate || todayText" @change="onDateChange">
                <view class="picker-box" :class="{ 'picker-box-error': !!fieldErrors.departure }">
                  <text :class="departureDate ? 'picker-value' : 'picker-placeholder'">
                    {{ departureDate || '选择日期' }}
                  </text>
                </view>
              </picker>
              <picker class="time-picker" mode="time" :value="departureTime || '12:00'" start="00:00" end="23:59" @change="onTimeChange">
                <view class="picker-box" :class="{ 'picker-box-error': !!fieldErrors.departure }">
                  <text :class="departureTime ? 'picker-value' : 'picker-placeholder'">
                    {{ departureTime || '选择时间' }}
                  </text>
                </view>
              </picker>
              <view v-if="kind !== 'latest'" class="now-btn"  aria-role="button" hover-class="glass-pill-hover" @tap="fillDepartureNow">
                <text class="now-btn-text">现在</text>
              </view>
            </view>
            <text v-if="fieldErrors.departure" class="field-error">{{ fieldErrors.departure }}</text>
          </view>

          <!-- 偏好：液态玻璃分段控制器 -->
          <view v-if="kind === 'modes'" class="field">
            <text class="field-label-text">出校校门</text>
            <picker :range="gates" range-key="name" :value="gateIndex" @change="chooseGate">
              <view class="picker-box"><text class="picker-value">{{ gates[gateIndex].name }}　⌄</text></view>
            </picker>
            <text v-if="gateHint" class="summary-line">{{ gateHint }}</text>
          </view>
          <view v-else class="field pref-field">
            <view class="field-label">
              <text class="field-label-text">出行偏好</text>
            </view>
            <view class="pref-row">
              <view
                v-for="option in JOURNEY_PREFERENCES"
                :key="option.value"
                class="pref"
                :class="{ 'pref-active': preference === option.value }"
                aria-role="button" :aria-pressed="preference === option.value"
                @tap="onPreferenceChange(option.value)"
              >
                <text class="pref-label">{{ option.label }}</text>
                <text class="pref-hint">{{ option.hint }}</text>
              </view>
            </view>
          </view>

          <button class="btn-primary" :class="{ 'btn-loading': loading }" :disabled="loading" @tap="onSubmit">
            {{ loading ? '正在查询…' : kind === 'latest' ? '查询最晚出发' : '查询路线' }}
          </button>
        </view>
      </view>

      <!-- 查询结果卡：加载 / 成功 / 无方案 / 失败 -->
      <view id="planning-results" class="card">
        <view class="card-head">
          <view class="card-title">
            <text class="card-title-text">规划结果</text>
          </view>
          <text class="badge-soft" :class="statusBadgeClass">{{ statusBadgeText }}</text>
        </view>

        <!-- 未查询 -->
        <view v-if="journeyState.status === 'idle'" class="result-empty">
          <view class="empty-orb">
            <text class="empty-orb-icon">🧭</text>
          </view>
          <text class="empty-title">准备就绪</text>
          <text class="empty-text">选定校园起点、城市终点与出发时间后，即可查询路线。</text>
        </view>

        <!-- 加载中 -->
        <view v-else-if="journeyState.status === 'loading'" class="result-loading">
          <view class="loading-spinner"></view>
          <text class="loading-title">正在查询全程方案…</text>
          <text class="loading-sub">{{ kind === "latest" ? "正在逐个时刻检查准时到达的方案，请稍候。" : "正在匹配校门和城市路线。" }}</text>
          <view v-if="submittedSummary" class="loading-summary">
            <text class="summary-line">{{ submittedSummary.originName }} → {{ submittedSummary.destinationName }}</text>
            <text class="summary-line">{{ formatBeijingDateTime(submittedSummary.departureTime) }} {{ submittedSummary.timeLabel }} · {{ submittedSummary.preferenceLabel }}</text>
          </view>
        </view>

        <!-- 成功 -->
        <view v-else-if="journeyState.status === 'success'" class="result-success">
          <view v-if="submittedSummary" class="query-summary-box">
            <text class="summary-line">{{ submittedSummary.originName }} → {{ submittedSummary.destinationName }}</text>
            <text class="summary-sub">{{ formatBeijingDateTime(submittedSummary.departureTime) }} {{ submittedSummary.timeLabel }} · {{ submittedSummary.preferenceLabel }}</text>
          </view>
          <text v-else-if="isOfflineExample" class="summary-line">图书馆 → 天府广场 · 离线示例</text>
          <text v-if="isResultStale" class="stale-note">查询条件已修改：以下结果仍对应上次提交的条件，重新查询后更新。</text>

          <view class="response-meta">
            <text v-if="journeyState.response?.provider === 'DEMO'" class="meta-item">离线示例</text>
            <text v-if="journeyState.response?.queriedAt" class="meta-item">查询于 {{ formatBeijingDateTime(journeyState.response.queriedAt) }}</text>
          </view>

          <view v-if="responseWarnings.length > 0" class="warning-box">
            <text v-for="(warning, index) in responseWarnings" :key="index" class="warning-line">⚠ {{ warning }}</text>
          </view>

          <view class="plan-list">
            <JourneyCard
              v-for="(plan, index) in journeyState.plans"
              :key="plan.planId"
              :plan="plan"
              :index="index"
              :selected="journeyState.selectedPlanId === plan.planId"
              :dark="isDark"
              @select="selectPlan"
            />
          </view>
        </view>

        <!-- 无方案 -->
        <view v-else-if="journeyState.status === 'noRoute'" class="result-empty">
          <view class="empty-orb">
            <text class="empty-orb-icon">◌</text>
          </view>
          <text class="empty-title">当前条件下没有可用方案</text>
          <text class="empty-text">{{ responseWarnings.join(" · ") || "请尝试更换时间或目的地。" }}</text>
          <view v-if="submittedSummary" class="query-summary-box query-summary-box-flat">
            <text class="summary-line">{{ submittedSummary.originName }} → {{ submittedSummary.destinationName }}</text>
            <text class="summary-line">{{ formatBeijingDateTime(submittedSummary.departureTime) }} {{ submittedSummary.timeLabel }} · {{ submittedSummary.preferenceLabel }}</text>
          </view>
          <text v-if="isResultStale" class="stale-note">查询条件已修改，重新查询后更新结果。</text>
        </view>

        <!-- 失败 -->
        <view v-else class="result-error">
          <view class="result-banner result-banner-error">
            <text class="banner-title">查询失败</text>
            <text class="banner-sub">{{ journeyState.error?.hint }}</text>
          </view>
          <view class="error-meta">
            <text v-if="journeyState.error?.requestId" class="meta-item">问题编号 {{ journeyState.error.requestId }}</text>
          </view>
          <text v-if="journeyState.error?.detail" class="error-detail">错误详情：{{ journeyState.error?.detail }}</text>
          <text v-if="isResultStale" class="stale-note">查询条件已修改，点击重试会按当前表单条件重新查询。</text>
          <button class="retry-btn" @tap="onRetry">重试查询</button>
        </view>

        <!-- 分段明细与地图 -->
        <view v-if="showJourneyArtifacts" class="journey-artifacts">
          <JourneyDetail :demo="journeyState.response?.provider === 'DEMO'" :plan="selectedPlan" :dark="isDark" />
          <JourneyMap :plan="selectedPlan" :dark="isDark" :offline="isOfflineExample" />
        </view>
      </view>
    </view>

  </view>
</template>

<script setup lang="ts">
import { colorAccess } from '@/services/color-access';
/** 查询表单、异步状态和当前选中方案。条件变化时作废旧请求，避免旧响应覆盖新结果。 */

import { gatesFor, queryPlan } from '@/services/planning';
import { watch, computed, nextTick, onBeforeUnmount, reactive, ref } from 'vue';
import exampleJourney from '../../../../web/data/example-journey.json';
import { onShow } from '@dcloudio/uni-app';
import PlacePicker from '@/components/PlacePicker.vue';
import JourneyCard from '@/components/JourneyCard.vue';
import JourneyDetail from '@/components/JourneyDetail.vue';
import JourneyMap from '@/components/JourneyMap.vue';
import OfflineExampleNotice from '@/components/OfflineExampleNotice.vue';
import ThemeToggle from '@/components/ThemeToggle.vue';
import type {
  JourneyPlan,
  JourneyPreference,
  JourneyQueryState,
  JourneyRequest,
  PlaceCandidate
} from '@/types/journey';
import { JOURNEY_PREFERENCES, createIdleJourneyState, preferenceLabel } from '@/types/journey';
import {
  LatestRequestTracker,
  buildDepartureTime,
  formatBeijingDateTime,
  getBeijingNow,
  toJourneyUiError
} from '@/services/api';
import {
  defaultSelectedPlanId,
  resolveSelectedPlan,
  selectExistingPlanId
} from '@/services/journey-selection';
import { isDark, syncNavBar } from '@/services/theme';
import { takeOfflineExampleRequest, useOfflineExampleNotice } from '@/services/offline-example';

const offlineNotice = useOfflineExampleNotice();

const statusBarHeight = ref(20);
try {
  const windowInfo = uni.getWindowInfo ? uni.getWindowInfo() : uni.getSystemInfoSync();
  if (windowInfo && typeof windowInfo.statusBarHeight === 'number') {
    statusBarHeight.value = windowInfo.statusBarHeight;
  }
} catch (error) {
  console.warn('[交大智行] 读取状态栏高度失败，使用默认值 20px', error);
}

function focusDirectPlanner(): void {
  uni.pageScrollTo({
    selector: '#direct-planner-card',
    duration: 220,
    offsetTop: -16
  });
}

onShow(() => {
  syncNavBar();
  if (takeOfflineExampleRequest()) showExample();
});

/* ------------------ 表单状态 ------------------ */

const originText = ref('');
const destinationText = ref('');
const originPlace = ref<PlaceCandidate | null>(null);
const destinationPlace = ref<PlaceCandidate | null>(null);
const departureDate = ref('');
const departureTime = ref('');
const preference = ref<JourneyPreference>('RECOMMENDED');

type Kind = NonNullable<JourneyRequest['kind']>;
const choices: {id: Kind; name:string; hint:string}[] = [
  {id:'normal', name:'公交', hint:'公交地铁 · 按出行偏好推荐'},
  {id:'modes', name:'多方式', hint:'比较打车、地铁和步行，需真实高德服务'},
  {id:'latest', name:'最晚出发', hint:'按到达期限反推，首条为采样范围内最晚可行方案'},
  {id:'pareto', name:'智能排序', hint:'Pareto · 综合比较耗时、费用、步行和换乘'}
];
const kind = ref<Kind>('normal');
const hint = computed(() => choices.find(c => c.id === kind.value)?.hint);
const autoGate = {id:'', name:'自动选择最快校门'};
const gates = ref([autoGate]);
const gateIndex = ref(0);
const gateHint = ref('');
function changeKind(id:Kind) {
  if (kind.value === id) return;
  if ((kind.value === 'latest') !== (id === 'latest')) {
    const time = getBeijingNow(new Date(Date.now() + (id === 'latest' ? 7200000 : 0)));
    departureDate.value = time.date;
    departureTime.value = time.time;
    fieldErrors.departure = '';
  }
  kind.value = id;
  handleConditionsChanged();
}
function chooseGate(e: {detail:{value:string}}) {
  gateIndex.value = Number(e.detail.value);
  handleConditionsChanged();
}
watch([kind, originPlace, departureDate, departureTime], async (_, __, invalidate) => {
  let stale = false;
  invalidate(() => { stale = true; });
  gates.value = [autoGate];
  gateIndex.value = 0;
  gateHint.value = '';
  const time = buildDepartureTime(departureDate.value, departureTime.value);
  if (kind.value !== 'modes' || !originPlace.value || !time) return;
  gateHint.value = '正在检查可通行校门…';
  try {
    const list = await gatesFor(originPlace.value.id, time);
    if (stale) return;
    gates.value = [autoGate, ...list];
    gateHint.value = list.length ? '' : '此时段没有可选校门';
  } catch { if (!stale) gateHint.value = '校门列表暂不可用，请使用自动选择'; }
});

const originPickerRef = ref<InstanceType<typeof PlacePicker> | null>(null);
const destinationPickerRef = ref<InstanceType<typeof PlacePicker> | null>(null);

const fieldErrors = reactive({
  origin: '',
  destination: '',
  departure: ''
});

const todayText = computed(() => getBeijingNow().date);

/* ------------------ 统一结果状态 ------------------ */

const journeyState = reactive<JourneyQueryState>(createIdleJourneyState());
const requestTracker = new LatestRequestTracker();

interface SubmittedSummary {
  originName: string;
  destinationName: string;
  departureTime: string;
  timeLabel: string;
  preferenceLabel: string;
}

const submittedSummary = ref<SubmittedSummary | null>(null);

const loading = computed(() => journeyState.status === 'loading');
const isOfflineExample = computed(() => journeyState.response?.requestId === exampleJourney.requestId);
const responseWarnings = computed(() => (journeyState.response && journeyState.response.warnings) || []);
const selectedPlan = computed<JourneyPlan | null>(() =>
  resolveSelectedPlan(journeyState.plans, journeyState.selectedPlanId)
);

const showJourneyArtifacts = computed(
  () =>
    journeyState.status === 'success' ||
    journeyState.status === 'noRoute' ||
    journeyState.status === 'error'
);

const STATUS_BADGES: Record<JourneyQueryState['status'], { text: string; className: string }> = {
  idle: { text: '待查询', className: 'badge-idle' },
  loading: { text: '查询中', className: 'badge-loading' },
  success: { text: '成功', className: 'badge-success' },
  noRoute: { text: '无方案', className: 'badge-warn' },
  error: { text: '失败', className: 'badge-error' }
};

const statusBadgeText = computed(() =>
  journeyState.status === 'success'
    ? `${journeyState.plans.length} 条方案`
    : STATUS_BADGES[journeyState.status].text
);
const statusBadgeClass = computed(() => STATUS_BADGES[journeyState.status].className);

const currentFormKey = computed(() => {
  const departureIso = buildDepartureTime(departureDate.value, departureTime.value);
  if (!originPlace.value || !destinationPlace.value || !departureIso) return '';
  return `${originPlace.value.id}|${destinationPlace.value.id}|${departureIso}|${preference.value}|${kind.value}|${gates.value[gateIndex.value].id}`;
});

const lastRequestKey = computed(() => {
  const request = journeyState.lastRequest;
  if (!request) return '';
  return `${request.originId}|${request.destinationId}|${request.departureTime}|${request.preference}|${request.kind}|${request.gateId || ''}`;
});

const isResultStale = computed(
  () =>
    (journeyState.status === 'success' || journeyState.status === 'noRoute' || journeyState.status === 'error') &&
    lastRequestKey.value.length > 0 &&
    currentFormKey.value !== lastRequestKey.value
);

/* ------------------ 地点选择事件 ------------------ */

function onOriginSelect(place: PlaceCandidate): void {
  originPlace.value = place;
  fieldErrors.origin = '';
  handleConditionsChanged();
}

function onOriginClear(): void {
  originPlace.value = null;
  handleConditionsChanged();
}

function onDestinationSelect(place: PlaceCandidate): void {
  destinationPlace.value = place;
  fieldErrors.destination = '';
  handleConditionsChanged();
}

function onDestinationClear(): void {
  destinationPlace.value = null;
  handleConditionsChanged();
}

/* ------------------ 日期时间 / 偏好 ------------------ */

interface PickerChangeEvent {
  detail?: { value?: string };
}

function onDateChange(event: PickerChangeEvent): void {
  const value = event && event.detail && typeof event.detail.value === 'string' ? event.detail.value : '';
  departureDate.value = value;
  fieldErrors.departure = '';
  handleConditionsChanged();
}

function onTimeChange(event: PickerChangeEvent): void {
  const value = event && event.detail && typeof event.detail.value === 'string' ? event.detail.value : '';
  departureTime.value = value;
  fieldErrors.departure = '';
  handleConditionsChanged();
}

function fillDepartureNow(): void {
  const now = getBeijingNow();
  departureDate.value = now.date;
  departureTime.value = now.time;
  fieldErrors.departure = '';
  handleConditionsChanged();
}

function onPreferenceChange(value: JourneyPreference): void {
  if (preference.value === value) return;
  preference.value = value;
  handleConditionsChanged();
}

function handleConditionsChanged(): void {
  requestTracker.invalidate();
  if (journeyState.status === 'loading') {
    journeyState.status = 'idle';
    submittedSummary.value = null;
  }
}

/* ------------------ 校验与提交 ------------------ */

function validateForm(): JourneyRequest | null {
  fieldErrors.origin = '';
  fieldErrors.destination = '';
  fieldErrors.departure = '';

  let firstInvalid: 'origin' | 'destination' | 'departure' | null = null;

  if (!originPlace.value) {
    fieldErrors.origin = '请点击起点框选择出发地点。';
    firstInvalid = 'origin';
  } else if (!originPlace.value.routingReady) {
    fieldErrors.origin = '所选起点尚未通过可用性核实，不能提交，请重新选择。';
    firstInvalid = 'origin';
  }

  if (!destinationPlace.value) {
    fieldErrors.destination = '请输入终点并点选候选地点。';
    if (!firstInvalid) firstInvalid = 'destination';
  } else if (!destinationPlace.value.routingReady) {
    fieldErrors.destination = '所选终点尚未通过可用性核实，不能提交，请重新选择。';
    if (!firstInvalid) firstInvalid = 'destination';
  }

  const departureIso = buildDepartureTime(departureDate.value, departureTime.value);
  if (kind.value === 'latest' && departureIso && Date.parse(departureIso) <= Date.now()) {
    fieldErrors.departure = '最迟到达时间须晚于现在';
    firstInvalid ||= 'departure';
  }
  if (!departureIso) {
    fieldErrors.departure = '请选择合法的日期和时间（北京时间）。';
    if (!firstInvalid) firstInvalid = 'departure';
  }

  if (firstInvalid) {
    if (firstInvalid === 'origin') originPickerRef.value?.focus();
    if (firstInvalid === 'destination') destinationPickerRef.value?.focus();
    if (firstInvalid === 'departure' && typeof uni.pageScrollTo === 'function') {
      uni.pageScrollTo({ selector: '#field-departure', duration: 200 });
    }
    uni.showToast({ title: '请先补全查询条件', icon: 'none' });
    return null;
  }

  return {
    originId: originPlace.value!.id,
    destinationId: destinationPlace.value!.id,
    departureTime: departureIso!,
    kind: kind.value,
    gateId: kind.value === 'modes' ? gates.value[gateIndex.value].id : undefined,
    preference: preference.value
  };
}

function onSubmit(): void {
  if (loading.value) return;
  const request = validateForm();
  if (!request) return;
  void executeQuery(request);
}

function showExample(): void {
  requestTracker.invalidate();
  Object.assign(journeyState, createIdleJourneyState());
  submittedSummary.value = null;
  applyResponse({ ...exampleJourney, status: 'SUCCEEDED' });
  void nextTick(() => {
    let resultTop: number | undefined;
    uni.createSelectorQuery().select('#planning-results').boundingClientRect((target) => {
      if (target && !Array.isArray(target)) resultTop = target.top;
    }).selectViewport().scrollOffset((viewport) => {
      if (resultTop == null || !viewport || Array.isArray(viewport)) return;
      const scrollTop = Math.max(0, resultTop + (viewport.scrollTop ?? 0) - statusBarHeight.value - 48);
      uni.pageScrollTo({ scrollTop, duration: 220 });
    }).exec();
  });
}

async function executeQuery(request: JourneyRequest): Promise<void> {
  const token = requestTracker.begin();
  const submittedAt = new Date().toISOString();
  const originName = originPlace.value ? originPlace.value.name : request.originId;
  const destinationName = destinationPlace.value ? destinationPlace.value.name : request.destinationId;
  submittedSummary.value = {
    originName,
    destinationName,
    departureTime: request.departureTime,
    timeLabel: request.kind === 'latest' ? '前到达' : '出发',
    preferenceLabel: request.kind === 'modes' ? '多方式 · ' + gates.value[gateIndex.value].name :
      (request.kind === 'pareto' ? '智能排序 · ' : '') + preferenceLabel(request.preference)
  };

  journeyState.requestToken = token;
  journeyState.responseRequestId = null;
  journeyState.status = 'loading';
  journeyState.lastRequest = request;
  journeyState.submittedAt = submittedAt;
  journeyState.response = null;
  journeyState.plans = [];
  journeyState.selectedPlanId = null;
  journeyState.error = null;

  try {
    const response = await queryPlan(request);
    if (!requestTracker.isCurrent(token)) return;
    applyResponse(response);
  } catch (error) {
    if (!requestTracker.isCurrent(token)) return;
    applyFailure(token, error);
  }
}

function applyResponse(response: Awaited<ReturnType<typeof queryPlan>>): void {
  journeyState.response = response;
  journeyState.responseRequestId = response.requestId;

  if (response.status === 'NO_ROUTE' || response.plans.length === 0) {
    journeyState.status = 'noRoute';
    journeyState.plans = [];
    journeyState.selectedPlanId = null;
    return;
  }

  journeyState.status = 'success';
  journeyState.plans = response.plans;
  journeyState.selectedPlanId = defaultSelectedPlanId(response.plans);
}

function applyFailure(token: number, error: unknown): void {
  const uiError = toJourneyUiError(error);
  journeyState.status = 'error';
  journeyState.error = uiError;
  journeyState.response = null;
  journeyState.responseRequestId = uiError.requestId;
  journeyState.plans = [];
  journeyState.selectedPlanId = null;
  console.warn('[交大智行] 查询失败', { token, error: uiError });
}

function onRetry(): void {
  if (loading.value) return;
  const request = validateForm();
  if (!request) return;
  void executeQuery(request);
}

function selectPlan(planId: string): void {
  const nextPlanId = selectExistingPlanId(journeyState.plans, planId);
  if (!nextPlanId) {
    console.warn('[交大智行] 忽略不属于当前候选的选中事件', { planId });
    return;
  }
  if (journeyState.selectedPlanId === nextPlanId) return;
  journeyState.selectedPlanId = nextPlanId;
}

onBeforeUnmount(() => {
  requestTracker.invalidate();
});
</script>

<style>
.page {
  min-height: 100vh;
  background: linear-gradient(180deg, #f5f5f7 0%, #f2f2f7 45%, #efeff4 100%);
  color: #1d1d1f;
  padding-bottom: calc(40rpx + env(safe-area-inset-bottom));
  box-sizing: border-box;
}

/* ---------- 顶部 Apple 极简毛玻璃区 ---------- */
.apple-hero {
  padding-left: 30rpx;
  padding-right: 30rpx;
  padding-bottom: 20rpx;
}

.hero-top-row {
  padding-right: 196rpx;
}

.brand-row {
  display: flex;
  align-items: center;
  gap: 18rpx;
}

.brand-mark {
  width: 72rpx;
  height: 72rpx;
  flex-shrink: 0;
  border-radius: 22rpx;
  background: linear-gradient(145deg, rgba(255, 255, 255, 0.94) 0%, rgba(242, 246, 255, 0.78) 100%);
  border: 1rpx solid rgba(255, 255, 255, 0.98);
  box-shadow: inset 0 1.5rpx 0 rgba(255, 255, 255, 1), 0 8rpx 22rpx rgba(15, 23, 42, 0.09);
  display: flex;
  align-items: center;
  justify-content: center;
}

.brand-emblem {
  width: 62rpx;
  height: 62rpx;
  border-radius: 17rpx;
}

.brand-text {
  display: flex;
  flex-direction: column;
}

.brand-title {
  font-size: 40rpx;
  font-weight: 700;
  letter-spacing: -1rpx;
  color: #1d1d1f;
  line-height: 1.15;
}

.brand-sub {
  margin-top: 4rpx;
  font-size: 22rpx;
  color: #6e6e73;
  line-height: 1.35;
}

.hero-utility-row {
  margin-top: 22rpx;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12rpx;
}

.hero-actions {
  display: flex;
  align-items: center;
  gap: 12rpx;
}

.section-eyebrow {
  font-size: 23rpx;
  font-weight: 600;
  color: #6e6e73;
  letter-spacing: 0.4rpx;
}

/* 液态玻璃胶囊按钮 */
.glass-pill {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8rpx;
  padding: 10rpx 22rpx;
  border-radius: 999rpx;
  background: linear-gradient(145deg, rgba(255, 255, 255, 0.88) 0%, rgba(240, 245, 252, 0.66) 100%);
  border: 1rpx solid rgba(255, 255, 255, 0.94);
  box-shadow:
    inset 0 1.5rpx 0 rgba(255, 255, 255, 0.98),
    0 6rpx 18rpx rgba(15, 23, 42, 0.08);
  backdrop-filter: blur(20px) saturate(180%);
  -webkit-backdrop-filter: blur(20px) saturate(180%);
  transition: transform 0.14s ease, opacity 0.14s ease;
}

.glass-pill-hover {
  transform: scale(0.96);
  opacity: 0.88;
}

.glass-pill-ico {
  font-size: 22rpx;
  color: #515154;
  line-height: 1;
}

.glass-pill-text {
  font-size: 22rpx;
  font-weight: 600;
  color: #1d1d1f;
  line-height: 1.3;
}

/* ---------- 内容主体 ---------- */
.content {
  padding: 2rpx 24rpx 0;
  display: flex;
  flex-direction: column;
  gap: 20rpx;
}

.notice {
  display: flex;
  align-items: center;
  gap: 10rpx;
  padding: 14rpx 22rpx;
  border-radius: 20rpx;
  font-size: 22rpx;
  font-weight: 600;
}

.notice-demo {
  background: rgba(255, 159, 10, 0.14);
  border: 1rpx solid rgba(255, 159, 10, 0.28);
  color: #995500;
}

.notice-ico {
  font-size: 22rpx;
}

/* ---------- 双功能区分液态玻璃双卡 ---------- */
.mode-grid {
  display: flex;
  gap: 16rpx;
}

.mode-tile {
  flex: 1;
  min-width: 0;
  padding: 20rpx 22rpx 22rpx;
  border-radius: 30rpx;
  display: flex;
  flex-direction: column;
  gap: 14rpx;
  box-sizing: border-box;
  backdrop-filter: blur(22px) saturate(185%);
  -webkit-backdrop-filter: blur(22px) saturate(185%);
  transition: transform 0.15s ease, opacity 0.15s ease;
}

.mode-tile-pressed {
  transform: scale(0.97);
  opacity: 0.90;
}

/* 左卡：起点终点直选（清透蓝白液态玻璃 · 当前激活） */
.mode-tile-direct {
  background: linear-gradient(
    148deg,
    rgba(255, 255, 255, 0.92) 0%,
    rgba(235, 245, 255, 0.78) 65%,
    rgba(224, 239, 255, 0.86) 100%
  );
  border: 2rpx solid rgba(0, 122, 255, 0.36);
  box-shadow:
    inset 0 2rpx 0 rgba(255, 255, 255, 0.98),
    0 12rpx 28rpx rgba(0, 122, 255, 0.12),
    0 2rpx 8rpx rgba(15, 23, 42, 0.04);
}

/* 右卡：自然语言问路（虹彩紫蓝液态玻璃 · 鲜明区分） */
.mode-tile-ai {
  background: linear-gradient(
    148deg,
    rgba(246, 242, 255, 0.94) 0%,
    rgba(232, 238, 255, 0.82) 55%,
    rgba(226, 242, 255, 0.88) 100%
  );
  border: 2rpx solid rgba(99, 102, 241, 0.30);
  box-shadow:
    inset 0 2rpx 0 rgba(255, 255, 255, 0.98),
    0 12rpx 28rpx rgba(88, 86, 214, 0.14),
    0 2rpx 8rpx rgba(15, 23, 42, 0.04);
}

.mode-tile-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 4rpx;
}

.mode-icon {
  width: 64rpx;
  height: 64rpx;
  border-radius: 20rpx;
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.mode-icon-direct {
  background: linear-gradient(155deg, #2c98ff 0%, #0071e3 100%);
  box-shadow: inset 0 1.5rpx 0 rgba(255, 255, 255, 0.45), 0 8rpx 18rpx rgba(0, 122, 255, 0.28);
}

.mode-icon-glyph {
  font-size: 30rpx;
  font-weight: 700;
  color: #ffffff;
  line-height: 1;
}

.mode-orb {
  width: 64rpx;
  height: 64rpx;
  border-radius: 20rpx;
  flex-shrink: 0;
  box-shadow: 0 8rpx 20rpx rgba(88, 86, 214, 0.28);
}

.mode-badge {
  display: flex;
  align-items: center;
  gap: 6rpx;
  padding: 5rpx 14rpx;
  border-radius: 999rpx;
}

.mode-badge-active {
  background: rgba(0, 122, 255, 0.12);
  border: 1rpx solid rgba(0, 122, 255, 0.22);
}

.mode-badge-dot {
  width: 10rpx;
  height: 10rpx;
  border-radius: 50%;
  background: #007aff;
}

.mode-badge-text {
  font-size: 19rpx;
  font-weight: 700;
  color: #007aff;
  line-height: 1.2;
}

.mode-badge-ai {
  background: linear-gradient(155deg, rgba(99, 102, 241, 0.92) 0%, rgba(79, 70, 229, 0.94) 100%);
  box-shadow: inset 0 1rpx 0 rgba(255, 255, 255, 0.36), 0 4rpx 12rpx rgba(79, 70, 229, 0.28);
}

.mode-badge-ai-text {
  font-size: 20rpx;
  font-weight: 700;
  color: #ffffff;
  line-height: 1.2;
}

.mode-tile-title {
  font-size: 29rpx;
  font-weight: 700;
  color: #1d1d1f;
  letter-spacing: -0.3rpx;
  line-height: 1.25;
}

/* Apple 分组白卡 */
.card {
  padding: 26rpx 26rpx 28rpx;
  border-radius: 36rpx;
  background: rgba(255, 255, 255, 0.94);
  border: 1rpx solid rgba(15, 23, 42, 0.06);
  box-shadow: 0 12rpx 34rpx rgba(15, 23, 42, 0.06);
}

.card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12rpx;
  margin-bottom: 20rpx;
}

.card-title-text {
  font-size: 32rpx;
  font-weight: 700;
  color: #1d1d1f;
  letter-spacing: -0.5rpx;
}

.card-subtitle {
  font-size: 21rpx;
  color: #8e8e93;
}

.card-body {
  display: flex;
  flex-direction: column;
  gap: 20rpx;
}

.stops-group {
  padding: 18rpx 18rpx 14rpx;
  border-radius: 26rpx;
  background: #f5f5f7;
  border: 1rpx solid rgba(15, 23, 42, 0.05);
}

.stops-divider {
  height: 1rpx;
  margin: 14rpx 0;
  background: rgba(60, 60, 67, 0.10);
}

.field {
  display: flex;
  flex-direction: column;
  gap: 10rpx;
}

.field-label {
  display: flex;
  align-items: center;
  gap: 8rpx;
}

.field-label-text {
  font-size: 24rpx;
  font-weight: 600;
  color: #515154;
}

.required-mark {
  color: #ff3b30;
  font-size: 23rpx;
}

.tz-badge {
  padding: 2rpx 12rpx;
  border-radius: 999rpx;
  font-size: 19rpx;
  font-weight: 600;
  color: #6e6e73;
  background: rgba(118, 118, 128, 0.12);
}

.time-row {
  display: flex;
  align-items: center;
  gap: 10rpx;
}

.date-picker {
  flex: 1.25;
}

.time-picker {
  flex: 0.9;
}

.picker-box {
  height: 80rpx;
  padding: 0 18rpx;
  border-radius: 20rpx;
  background: rgba(118, 118, 128, 0.09);
  border: 2rpx solid rgba(15, 23, 42, 0.06);
  display: flex;
  align-items: center;
  justify-content: center;
}

.picker-box-error {
  border-color: rgba(255, 59, 48, 0.55);
  background: rgba(255, 59, 48, 0.06);
}

.picker-value {
  font-size: 25rpx;
  font-weight: 600;
  color: #1d1d1f;
}

.picker-placeholder {
  font-size: 24rpx;
  color: #8e8e93;
}

/* 液态玻璃「现在」按钮 */
.now-btn {
  height: 80rpx;
  padding: 0 26rpx;
  border-radius: 999rpx;
  background: linear-gradient(145deg, rgba(255, 255, 255, 0.90) 0%, rgba(236, 244, 255, 0.74) 100%);
  border: 1rpx solid rgba(255, 255, 255, 0.96);
  box-shadow:
    inset 0 1.5rpx 0 rgba(255, 255, 255, 1),
    0 6rpx 16rpx rgba(0, 122, 255, 0.10),
    0 1rpx 3rpx rgba(15, 23, 42, 0.06);
  backdrop-filter: blur(18px) saturate(180%);
  -webkit-backdrop-filter: blur(18px) saturate(180%);
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.now-btn-text {
  font-size: 24rpx;
  font-weight: 700;
  color: #007aff;
}

.field-error {
  font-size: 22rpx;
  color: #d70015;
}

/* 液态玻璃分段控制器 */
.pref-row {
  display: flex;
  gap: 6rpx;
  padding: 6rpx;
  border-radius: 26rpx;
  background: linear-gradient(145deg, rgba(118, 118, 128, 0.11) 0%, rgba(118, 118, 128, 0.08) 100%);
  border: 1rpx solid rgba(15, 23, 42, 0.05);
  box-shadow: inset 0 1rpx 3rpx rgba(15, 23, 42, 0.06);
}

.pref {
  flex: 1;
  padding: 12rpx 8rpx;
  border-radius: 20rpx;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 3rpx;
  text-align: center;
  transition: background 0.15s ease, box-shadow 0.15s ease;
}

.pref-active {
  background: linear-gradient(145deg, rgba(255, 255, 255, 0.96) 0%, rgba(244, 248, 255, 0.88) 100%);
  border: 1rpx solid rgba(255, 255, 255, 0.98);
  box-shadow: inset 0 1.5rpx 0 rgba(255, 255, 255, 1), 0 6rpx 16rpx rgba(15, 23, 42, 0.10);
}

.pref-label {
  font-size: 24rpx;
  font-weight: 600;
  color: #6e6e73;
}

.pref-active .pref-label {
  color: #1d1d1f;
  font-weight: 700;
}

.pref-hint {
  font-size: 18rpx;
  color: #8e8e93;
}

/* 主 CTA：Apple 蓝液态玻璃胶囊按钮 */
.btn-primary {
  width: 100%;
  height: 92rpx;
  line-height: 92rpx;
  margin: 4rpx 0 0;
  padding: 0;
  border: 1rpx solid rgba(255, 255, 255, 0.36);
  border-radius: 999rpx;
  background: linear-gradient(160deg, rgba(46, 154, 255, 0.96) 0%, rgba(0, 118, 242, 0.94) 55%, rgba(0, 96, 214, 0.98) 100%);
  color: #ffffff;
  font-size: 30rpx;
  font-weight: 700;
  letter-spacing: 0.6rpx;
  box-shadow:
    inset 0 2rpx 1rpx rgba(255, 255, 255, 0.50),
    inset 0 -1rpx 0 rgba(0, 46, 120, 0.25),
    0 14rpx 30rpx rgba(0, 122, 255, 0.34);
}

.btn-primary::after,
.retry-btn::after {
  border: none;
}

.btn-loading {
  opacity: 0.72;
}

/* ---------- 状态徽标与结果区 ---------- */
.badge-soft {
  padding: 6rpx 18rpx;
  border-radius: 999rpx;
  font-size: 21rpx;
  font-weight: 600;
}

.badge-idle {
  color: #6e6e73;
  background: rgba(118, 118, 128, 0.12);
}

.badge-loading {
  color: #007aff;
  background: rgba(0, 122, 255, 0.12);
}

.badge-success {
  color: #16794b;
  background: rgba(40, 205, 65, 0.16);
}

.badge-warn {
  color: #995500;
  background: rgba(255, 159, 10, 0.18);
}

.badge-error {
  color: #d70015;
  background: rgba(255, 59, 48, 0.14);
}

.result-empty,
.result-loading {
  padding: 40rpx 24rpx;
  border-radius: 24rpx;
  background: #f5f5f7;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10rpx;
  text-align: center;
}

.empty-orb {
  width: 96rpx;
  height: 96rpx;
  border-radius: 50%;
  background: linear-gradient(155deg, #ffffff 0%, #e9eef5 100%);
  border: 1rpx solid rgba(15, 23, 42, 0.06);
  box-shadow: 0 8rpx 20rpx rgba(15, 23, 42, 0.08);
  display: flex;
  align-items: center;
  justify-content: center;
  margin-bottom: 6rpx;
}

.empty-orb-icon {
  font-size: 42rpx;
}

.empty-title,
.loading-title {
  font-size: 28rpx;
  font-weight: 700;
  color: #1d1d1f;
}

.empty-text,
.loading-sub {
  font-size: 23rpx;
  color: #6e6e73;
  line-height: 1.55;
}

.loading-spinner {
  width: 48rpx;
  height: 48rpx;
  border: 4rpx solid rgba(0, 122, 255, 0.22);
  border-top-color: #007aff;
  border-radius: 50%;
  animation: spin 0.8s linear infinite;
}

@keyframes spin {
  from { transform: rotate(0deg); }
  to { transform: rotate(360deg); }
}

.result-banner {
  padding: 16rpx 22rpx;
  border-radius: 20rpx;
}

.result-banner-error {
  background: rgba(255, 59, 48, 0.12);
  color: #d70015;
  display: flex;
  flex-direction: column;
  gap: 6rpx;
}

.banner-title {
  font-size: 26rpx;
  font-weight: 700;
}

.banner-sub {
  font-size: 22rpx;
}

.query-summary-box,
.loading-summary {
  margin-top: 4rpx;
  padding: 16rpx 20rpx;
  border-radius: 20rpx;
  background: #f5f5f7;
  display: flex;
  flex-direction: column;
  gap: 4rpx;
  width: 100%;
  box-sizing: border-box;
  text-align: left;
}

.summary-line {
  font-size: 24rpx;
  font-weight: 600;
  color: #1d1d1f;
}

.summary-sub {
  font-size: 21rpx;
  color: #6e6e73;
}

.stale-note {
  display: block;
  margin-top: 12rpx;
  padding: 12rpx 16rpx;
  border-radius: 14rpx;
  background: rgba(255, 159, 10, 0.14);
  color: #995500;
  font-size: 21rpx;
}

.response-meta,
.error-meta {
  margin-top: 12rpx;
  display: flex;
  flex-wrap: wrap;
  gap: 14rpx;
}

.meta-item {
  font-size: 20rpx;
  color: #8e8e93;
}

.warning-box {
  margin-top: 14rpx;
  padding: 14rpx 18rpx;
  border-radius: 16rpx;
  background: rgba(255, 159, 10, 0.14);
  border: 1rpx solid rgba(255, 159, 10, 0.28);
  display: flex;
  flex-direction: column;
  gap: 6rpx;
}

.warning-line {
  font-size: 22rpx;
  color: #995500;
}

.error-detail {
  display: block;
  margin-top: 10rpx;
  font-size: 22rpx;
  color: #6e6e73;
}

.retry-btn {
  margin-top: 18rpx;
  height: 84rpx;
  line-height: 84rpx;
  border-radius: 999rpx;
  border: 1rpx solid rgba(255, 255, 255, 0.36);
  background: linear-gradient(160deg, rgba(46, 154, 255, 0.96) 0%, rgba(0, 114, 232, 0.96) 100%);
  color: #ffffff;
  font-size: 27rpx;
  font-weight: 600;
  box-shadow: inset 0 1.5rpx 0 rgba(255, 255, 255, 0.45), 0 10rpx 24rpx rgba(0, 122, 255, 0.30);
}

/* ================= APPLE DARK OBSIDIAN MODE ================= */
.page.theme-dark {
  background: linear-gradient(180deg, #0b0f17 0%, #10141e 50%, #0b0f17 100%);
  color: #f5f5f7;
}

.page.theme-dark .brand-mark {
  background: linear-gradient(145deg, rgba(54, 60, 76, 0.84) 0%, rgba(28, 32, 42, 0.92) 100%);
  border-color: rgba(255, 255, 255, 0.16);
  box-shadow: inset 0 1rpx 0 rgba(255, 255, 255, 0.20), 0 8rpx 22rpx rgba(0, 0, 0, 0.45);
}

.page.theme-dark .brand-title,
.page.theme-dark .card-title-text,
.page.theme-dark .mode-tile-title,
.page.theme-dark .picker-value,
.page.theme-dark .pref-active .pref-label,
.page.theme-dark .empty-title,
.page.theme-dark .loading-title,
.page.theme-dark .summary-line {
  color: #f5f5f7;
}

.page.theme-dark .brand-sub,
.page.theme-dark .section-eyebrow,
.page.theme-dark .card-subtitle,
.page.theme-dark .field-label-text,
.page.theme-dark .empty-text,
.page.theme-dark .loading-sub,
.page.theme-dark .summary-sub {
  color: #98989d;
}

.page.theme-dark .glass-pill {
  background: linear-gradient(145deg, rgba(66, 74, 94, 0.68) 0%, rgba(30, 35, 48, 0.78) 100%);
  border-color: rgba(255, 255, 255, 0.18);
  box-shadow: inset 0 1.5rpx 0 rgba(255, 255, 255, 0.28), 0 8rpx 22rpx rgba(0, 0, 0, 0.42);
}

.page.theme-dark .glass-pill-ico {
  color: #d1d1d6;
}

.page.theme-dark .glass-pill-text {
  color: #f5f5f7;
}

.page.theme-dark .mode-tile-direct {
  background: linear-gradient(
    148deg,
    rgba(28, 56, 98, 0.56) 0%,
    rgba(24, 30, 44, 0.86) 68%,
    rgba(18, 24, 36, 0.92) 100%
  );
  border-color: rgba(64, 156, 255, 0.46);
  box-shadow: inset 0 1.5rpx 0 rgba(160, 210, 255, 0.22), 0 14rpx 32rpx rgba(0, 0, 0, 0.42);
}

.page.theme-dark .mode-tile-ai {
  background: linear-gradient(
    148deg,
    rgba(86, 70, 182, 0.46) 0%,
    rgba(38, 42, 82, 0.72) 55%,
    rgba(22, 26, 44, 0.90) 100%
  );
  border-color: rgba(148, 138, 255, 0.44);
  box-shadow: inset 0 1.5rpx 0 rgba(205, 198, 255, 0.26), 0 14rpx 32rpx rgba(0, 0, 0, 0.44);
}

.page.theme-dark .mode-badge-active {
  background: rgba(10, 132, 255, 0.24);
  border-color: rgba(64, 156, 255, 0.36);
}

.page.theme-dark .mode-badge-dot {
  background: #64b5ff;
}

.page.theme-dark .mode-badge-text {
  color: #64b5ff;
}

.page.theme-dark .card {
  background: #1a1d26;
  border-color: rgba(255, 255, 255, 0.09);
  box-shadow: 0 14rpx 36rpx rgba(0, 0, 0, 0.44);
}

.page.theme-dark .stops-group,
.page.theme-dark .result-empty,
.page.theme-dark .result-loading,
.page.theme-dark .query-summary-box,
.page.theme-dark .loading-summary {
  background: #232732;
  border-color: rgba(255, 255, 255, 0.08);
}

.page.theme-dark .stops-divider {
  background: rgba(255, 255, 255, 0.10);
}

.page.theme-dark .tz-badge,
.page.theme-dark .badge-idle {
  color: #d1d1d6;
  background: rgba(255, 255, 255, 0.10);
}

.page.theme-dark .picker-box {
  background: rgba(255, 255, 255, 0.08);
  border-color: rgba(255, 255, 255, 0.12);
}

.page.theme-dark .now-btn {
  background: linear-gradient(145deg, rgba(66, 74, 96, 0.72) 0%, rgba(34, 40, 54, 0.80) 100%);
  border-color: rgba(255, 255, 255, 0.20);
  box-shadow: inset 0 1.5rpx 0 rgba(255, 255, 255, 0.28), 0 8rpx 20rpx rgba(0, 0, 0, 0.36);
}

.page.theme-dark .now-btn-text {
  color: #64b5ff;
}

.page.theme-dark .pref-row {
  background: rgba(255, 255, 255, 0.07);
  border-color: rgba(255, 255, 255, 0.10);
}

.page.theme-dark .pref-active {
  background: linear-gradient(145deg, rgba(84, 92, 114, 0.82) 0%, rgba(52, 58, 74, 0.90) 100%);
  border-color: rgba(255, 255, 255, 0.22);
  box-shadow: inset 0 1.5rpx 0 rgba(255, 255, 255, 0.28), 0 6rpx 16rpx rgba(0, 0, 0, 0.36);
}

.page.theme-dark .pref-label {
  color: #98989d;
}

.page.theme-dark .empty-orb {
  background: linear-gradient(155deg, #2e3342 0%, #1d212b 100%);
  border-color: rgba(255, 255, 255, 0.14);
}

.page.theme-dark .badge-success {
  color: #32d74b;
  background: rgba(48, 209, 88, 0.18);
}

.page.theme-dark .notice-demo,
.page.theme-dark .stale-note,
.page.theme-dark .warning-box,
.page.theme-dark .warning-line {
  color: #ffd60a;
}
.meeting-link {padding:24rpx; margin:20rpx 0; border-radius:24rpx; background:rgba(42,126,235,.12); font-size:28rpx; text-align:center}
.pref-row .pref {min-width:0; padding-inline:4rpx}
.pref-row .pref-label {font-size:25rpx}
.accessible .pref-active, .accessible .btn-primary { background: #005A91 !important; color: #fff !important; font-weight: 700; text-decoration: underline; }
</style>
