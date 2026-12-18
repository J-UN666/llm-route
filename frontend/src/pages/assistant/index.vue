<template>
  <view class="chat" :class="{ accessible: colorAccess,  'theme-dark': isDark }">
    <view class="toolbar">
      <navigator open-type="navigateBack" class="glass-btn toolbar-pill" hover-class="glass-btn-pressed">
        ‹ 直接选择
      </navigator>
      <view class="toolbar-right">
        <ThemeToggle />
        <button v-if="session || pending" class="glass-btn toolbar-pill" @tap="newConversation">新会话</button>
      </view>
    </view>

    <OfflineExampleNotice v-if="offlineNotice" :reason="offlineNotice" :dark="isDark" @open="requestOfflineExample" />
    <view v-if="visibleJourney?.provider === 'DEMO'" class="notice notice-demo">
      <text>离线示例路线</text>
    </view>

    <view v-if="!messages.length && !pending && !restoring" class="welcome">
      <view class="welcome-banner">
        <image class="welcome-orb" src="/static/assistant-orb.png" mode="aspectFit" />
        <view class="welcome-copy">
          <text class="welcome-title">自然语言问路</text>
          <text class="welcome-sub">直接说出起点、终点和偏好，或发起双人会合选址。</text>
        </view>
      </view>
      <view class="welcome-body">
        <button class="glass-chip" @tap="sample('从图书馆去天府广场，少走路')">试试问：从图书馆去天府广场，少走路</button>
        <button class="glass-chip" @tap="sample('我从图书馆出发，朋友从春熙路出发，找个咖啡馆会合')">试试问：双人会合找咖啡馆</button>
      </view>
    </view>

    <view v-for="message in messages" :key="message.sequence" class="message"
      :id="message.sequence === messages[messages.length - 1]?.sequence ? 'chat-latest' : undefined"
      :class="{ user: message.role === 'USER' }">
      <text class="message-text">{{ message.content }}</text>
      <view v-if="message.status === 'SUCCEEDED' && message.journeyRequestId &&
        message.journeyRequestId !== latest?.journeyRequestId" class="history">
        <text class="history-label">{{ formatBeijingDateTime(message.createdAt) }} 的历史路线</text>
        <button class="plain-button history-btn" :disabled="loading || !session"
          @tap="openHistory(message.journeyRequestId)">查看</button>
      </view>
    </view>

    <view v-if="pending" id="chat-pending" class="message user">
      <text class="message-text">{{ pending.displayText }}</text>
      <text class="pending-hint">{{ loading ? '正在查询…' : '上次提交未确认' }}</text>
      <button v-if="!loading && !restoring" class="outline pending-retry" @tap="retry">重试提交</button>
    </view>
    <text v-if="restoring" class="muted restoring-hint">正在恢复会话…</text>
    <view v-if="notice" class="notice notice-alert">
      <text class="notice-msg">{{ notice.message }}</text>
      <text v-if="notice.requestId" class="muted">问题编号 {{ notice.requestId }}</text>
      <button v-if="notice.retryable && !pending" class="outline" :disabled="loading || restoring" @tap="retry">重试</button>
    </view>

    <view v-if="hasChoices && !pending && !loading && !closed" class="choices">
      <view v-for="item in clarifications" :key="item.field">
        <template v-if="item.confirmationId">
          <text class="choice-title">{{ choiceLabel(item.field) }}</text>
          <button v-for="candidate in item.candidates" :key="candidate.id" class="candidate"
            :disabled="!candidate.routingReady" @tap="confirmCandidate(item, candidate)">
            {{ candidate.name }}{{ candidate.address ? ' · ' + candidate.address : candidate.category ? ' · ' + categoryLabel(candidate.category) : '' }}
            <text v-if="!candidate.routingReady" class="muted">
              暂未开放路线
            </text>
          </button>
        </template>
      </view>
    </view>

    <view v-if="!loading && !pending && !notice && latest?.status === 'JOURNEY_FAILED'" class="notice notice-alert">
      <text v-if="latest.error?.requestId" class="muted">行程编号 {{ latest.error.requestId }}</text>
      <button v-if="latest.error?.retryable && !closed" class="outline" @tap="sendMessage('按当前条件重新查询')">
        重新查路线
      </button>
    </view>

    <view v-if="showJourney && meeting && (meeting.restaurants.length || meeting.warnings.length)" id="chat-route" class="route">
      <view class="route-head">
        <text class="route-title">会合方案</text>
      </view>
      <text v-for="warning in meeting.warnings" :key="warning" class="route-warn">⚠ {{ warning }}</text>
      <button v-for="(option, index) in meeting.restaurants" :key="option.restaurant.id"
        class="candidate" :class="{ 'meeting-selected': meetingIndex === index }"
        :aria-pressed="meetingIndex === index" @tap="meetingIndex = index">
        {{ option.restaurant.name }}{{ option.restaurant.address ? ' · ' + option.restaurant.address : '' }}
        <text class="muted">
          校园出发 {{ formatDurationMinutes(option.campusPlan.totalDurationSeconds) }} ·
          城市出发 {{ formatDurationMinutes(option.cityPlan.totalDurationSeconds) }} ·
          相差 {{ option.durationDifferenceSeconds }} 秒
        </text>
      </button>
      <template v-if="meetingPlan">
        <view class="meeting-sides">
          <button class="candidate" :class="{ 'meeting-selected': meetingSide === 'campus' }"
            :aria-pressed="meetingSide === 'campus'" @tap="meetingSide = 'campus'">校园出发</button>
          <button class="candidate" :class="{ 'meeting-selected': meetingSide === 'city' }"
            :aria-pressed="meetingSide === 'city'" @tap="meetingSide = 'city'">城市出发</button>
        </view>
        <JourneyDetail :plan="meetingPlan" :dark="isDark" />
        <JourneyMap :plan="meetingPlan" :dark="isDark" />
      </template>
    </view>
    <view v-else-if="showJourney && visibleJourney" id="chat-route" class="route">
      <view class="route-head">
        <text class="route-title">{{ historyJourney ? '历史路线' : pending ? '会话最新路线' : '本次路线' }}</text>
        <text class="muted">{{ formatBeijingDateTime(visibleJourney.queriedAt) }}</text>
        <button v-if="historyJourney" class="plain-button history-btn" @tap="returnToLatest">返回本次路线</button>
      </view>
      <template v-if="visibleJourney.status === 'SUCCEEDED'">
        <text v-for="warning in visibleJourney.warnings || []" :key="warning" class="route-warn">⚠ {{ warning }}</text>
        <JourneyCard v-for="(plan, index) in visibleJourney.plans" :key="plan.planId"
          :plan="plan" :index="index" :selected="plan.planId === selectedPlanId" :dark="isDark"
          @select="selectPlan" />
        <template v-if="selectedPlan">
          <JourneyDetail :demo="visibleJourney?.provider === 'DEMO'" :plan="selectedPlan" :dark="isDark" />
          <JourneyMap :plan="selectedPlan" :dark="isDark" />
        </template>
      </template>
      <text v-else class="muted">当前条件下没有可用方案。</text>
    </view>

    <view v-if="hint" class="voice-hint">
      <text aria-live="polite">{{ hint }}</text>
      <button v-if="voiceActive" class="plain-button" @tap="cancelVoice">取消</button>
    </view>
    <view class="composer">
      <textarea aria-label="输入问路或双人会合需求" v-model="draft" auto-height :maxlength="500" :disabled="closed || voiceActive"
        placeholder="输入问路或双人会合需求" />
      <button class="glass-btn voice" :class="{ recording: phase === 'recording' }"
        :disabled="loading || restoring || closed || phase === 'starting' || phase === 'recognizing'"
        @tap="toggleVoice">{{ phase === 'recording' ? (draft.trim() ? '停止并追加' : '停止并发送') : '语音输入' }}</button>
      <button class="send" :disabled="voiceActive || !draft.trim() || loading || restoring || closed" @tap="sendMessage(draft)">
        发送
      </button>
    </view>
    <view id="chat-end"></view>

  </view>
</template>

<script setup lang="ts">
import { colorAccess } from '@/services/color-access';
import { computed, nextTick, ref } from 'vue';
import { onHide, onShow, onUnload } from '@dcloudio/uni-app';
import { useVoiceInput } from '@/services/voice';
import JourneyCard from '@/components/JourneyCard.vue';
import JourneyDetail from '@/components/JourneyDetail.vue';
import JourneyMap from '@/components/JourneyMap.vue';
import OfflineExampleNotice from '@/components/OfflineExampleNotice.vue';
import ThemeToggle from '@/components/ThemeToggle.vue';
import { requestOfflineExample, useOfflineExampleNotice } from '@/services/offline-example';
import {
  ApiRequestError, createAssistantSession, closeAssistantSession, formatBeijingDateTime,
  getAssistantJourney, getAssistantSession, LatestRequestTracker, sendAssistantTurn
} from '@/services/api';
import { defaultSelectedPlanId, resolveSelectedPlan, selectExistingPlanId } from '@/services/journey-selection';
import { formatDurationMinutes } from '@/services/journey-format';
import { categoryLabel } from '@/services/place-format';
import { isDark, syncNavBar } from '@/services/theme';
import type {
  AssistantCandidate, AssistantInput, AssistantMessage, AssistantReply,
  AssistantSession, AssistantSubmission, Clarification
} from '@/types/assistant';
import type { JourneyResponse } from '@/types/journey';

const STORAGE_KEY = 'zhixing.assistant.session.v1';
const offlineNotice = useOfflineExampleNotice(true);
interface StoredSession {
  session: AssistantSession | null;
  pending: AssistantSubmission | null;
}
interface Notice {
  message: string;
  requestId: string | null;
  retryable: boolean;
}

const stored = (uni.getStorageSync(STORAGE_KEY) || {}) as Partial<StoredSession>;
const session = ref<AssistantSession | null>(stored.session ?? null);
const pending = ref<AssistantSubmission | null>(stored.pending ?? null);
const messages = ref<AssistantMessage[]>([]);
const latest = ref<AssistantReply | null>(null);
const clarifications = ref<Clarification[]>([]);
const draft = ref('');
const loading = ref(false);
const restoring = ref(false);
const closed = ref(false);
const notice = ref<Notice | null>(null);
const historyJourney = ref<JourneyResponse | null>(null);
const selectedPlanId = ref<string | null>(null);
const meetingIndex = ref(0);
const meetingSide = ref<'campus' | 'city'>('campus');
const hasChoices = computed(() => clarifications.value.some((item) => item.confirmationId));
const visibleJourney = computed(() => historyJourney.value ?? latest.value?.journey ?? null);
const meeting = computed(() => historyJourney.value ? null : latest.value?.meeting);
const meetingPlan = computed(() => {
  const option = meeting.value?.restaurants[meetingIndex.value];
  return meetingSide.value === 'campus' ? option?.campusPlan : option?.cityPlan;
});
const showJourney = computed(() => {
  if (pending.value) return (latest.value?.stateVersion ?? -1) > pending.value.stateVersion;
  return !loading.value && (!!historyJourney.value || !notice.value);
});
const selectedPlan = computed(() => resolveSelectedPlan(visibleJourney.value?.plans ?? [], selectedPlanId.value));

const requests = new LatestRequestTracker();
const { phase, hint, toggle: toggleVoice, cancel: cancelVoice } = useVoiceInput((text) => {
  const previous = draft.value.trim();
  const combined = previous ? previous + ' ' + text : text;
  if (combined.length > 500) return '超过 500 字，请缩短后重试';
  draft.value = combined;
  if (previous) return '已追加语音文字，请确认后发送';
  sendMessage(combined);
  return '';
});
const voiceActive = computed(() => phase.value !== 'idle');

function save(): void {
  uni.setStorageSync(STORAGE_KEY, { session: session.value, pending: pending.value } satisfies StoredSession);
}

function scrollToEnd(): void {
  void nextTick(() => {
    const selector = pending.value && !loading.value ? '#chat-pending'
      : (visibleJourney.value || meeting.value?.restaurants.length) && showJourney.value ? '#chat-route'
      : messages.value.length && !pending.value && !notice.value ? '#chat-latest' : '#chat-end';
    uni.pageScrollTo({ selector, duration: 150, offsetTop: selector === '#chat-end' ? 0 : -42 });
  });
}

function showError(error: unknown): void {
  if (error instanceof ApiRequestError) {
    const message = error.code === 'NETWORK_TIMEOUT'
      ? '问路响应超时，可以重试这条消息或返回普通表单。'
      : error.code === 'NETWORK_ERROR'
        ? '连接中断，请恢复网络后重试。'
        : error.serverMessage || error.message;
    notice.value = { message, retryable: error.retryable, requestId: error.requestId };
  } else {
    notice.value = { message: '暂时无法完成操作，请重试。', retryable: true, requestId: null };
  }
}

function handleMissingConversation(error: unknown, duringRestore = false): boolean {
  if (!(error instanceof ApiRequestError) ||
    (error.code !== 'CONVERSATION_NOT_FOUND' && !(duringRestore && error.httpStatus === 404))) {
    return false;
  }
  resetConversation();
  notice.value = {
    message: '会话已失效，发送消息即可开始新会话。', retryable: false, requestId: error.requestId
  };
  return true;
}

function setLatest(reply: AssistantReply | null, items: Clarification[]): void {
  latest.value = reply;
  clarifications.value = items;
  historyJourney.value = null;
  selectedPlanId.value = defaultSelectedPlanId(reply?.journey?.plans ?? []);
  meetingIndex.value = 0;
  meetingSide.value = 'campus';
}

async function restore(): Promise<void> {
  const owner = session.value;
  if (!owner || loading.value || restoring.value) return;
  const token = requests.begin();
  restoring.value = true;
  notice.value = null;
  try {
    const snapshot = await getAssistantSession(owner);
    if (!requests.isCurrent(token) || snapshot.conversationId !== owner.conversationId ||
      snapshot.stateVersion < owner.stateVersion) return;
    session.value = { ...owner, stateVersion: snapshot.stateVersion };
    closed.value = snapshot.state === 'CLOSED';
    messages.value = snapshot.messages;
    setLatest(snapshot.latest, snapshot.clarifications);
    if (closed.value) pending.value = null;
    save();
    scrollToEnd();
  } catch (error) {
    if (!requests.isCurrent(token)) return;
    if (!handleMissingConversation(error, true)) showError(error);
  } finally {
    if (requests.isCurrent(token)) restoring.value = false;
  }
}

function requestId(): string {
  return 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, (character) => {
    const digit = Math.floor(Math.random() * 16);
    return (character === 'x' ? digit : (digit & 3) | 8).toString(16);
  });
}

function sample(text = '从图书馆去天府广场，少走路'): void {
  cancelVoice();
  draft.value = text;
}

function choiceLabel(field: Clarification['field']): string {
  switch (field) {
    case 'ORIGIN': return '选择起点';
    case 'MEETING_CAMPUS_ORIGIN': return '选择校园起点';
    case 'MEETING_CITY_ORIGIN': return '选择城市起点';
    default: return '选择终点';
  }
}

function sendMessage(text: string): void {
  if (voiceActive.value) return;
  hint.value = '';
  const message = text.trim();
  if (!message || loading.value || restoring.value || closed.value) return;
  draft.value = '';
  submit({ message }, message);
}

function confirmCandidate(item: Clarification, candidate: AssistantCandidate): void {
  if (!item.confirmationId || !candidate.routingReady || pending.value || loading.value || restoring.value) return;
  submit({ confirmation: { confirmationId: item.confirmationId, placeId: candidate.id } }, `选择 ${candidate.name}`);
}

function submit(input: AssistantInput, displayText: string): void {
  cancelVoice();
  pending.value = {
    clientRequestId: requestId(), stateVersion: session.value?.stateVersion ?? 0, input, displayText
  };
  save();
  void sendPending();
}

async function sendPending(): Promise<void> {
  const submission = pending.value;
  if (!submission || loading.value || restoring.value) return;
  const token = requests.begin();
  loading.value = true;
  notice.value = null;
  if (historyJourney.value) returnToLatest();
  scrollToEnd();
  let refresh = false;
  try {
    let owner = session.value;
    if (!owner) {
      owner = await createAssistantSession();
      if (!requests.isCurrent(token)) {
        void closeAssistantSession(owner).catch(() => {});
        return;
      }
      session.value = owner;
      save();
    }
    const reply = await sendAssistantTurn(owner, submission);
    if (!requests.isCurrent(token) || pending.value?.clientRequestId !== submission.clientRequestId ||
      reply.conversationId !== owner.conversationId) return;

    pending.value = null;
    if (reply.stateVersion >= owner.stateVersion && reply.stateVersion !== latest.value?.stateVersion) {
      session.value = { ...owner, stateVersion: reply.stateVersion };
      appendMessages(submission.displayText, reply);
      setLatest(reply, reply.clarifications);
    } else if (!latest.value) {
      refresh = true;
    }
    save();
  } catch (error) {
    if (!requests.isCurrent(token) || handleMissingConversation(error)) return;
    if (error instanceof ApiRequestError && !error.retryable) {
      pending.value = null;
      refresh = error.code === 'STATE_VERSION_CONFLICT' || error.code === 'CONVERSATION_CLOSED';
      save();
    }
    showError(error);
  } finally {
    if (requests.isCurrent(token)) {
      loading.value = false;
      if (refresh) {
        const hint = notice.value;
        const restoreTask = restore();
        const refreshToken = requests.current;
        await restoreTask;
        if (requests.isCurrent(refreshToken) && session.value && notice.value === null) notice.value = hint;
      }
      scrollToEnd();
    }
  }
}

function appendMessages(userText: string, reply: AssistantReply): void {
  const base = messages.value[messages.value.length - 1]?.sequence ?? 0;
  const createdAt = new Date().toISOString();
  const newMessages: AssistantMessage[] = [
    { sequence: base + 1, role: 'USER', content: userText, createdAt, journeyRequestId: null, status: null },
    { sequence: base + 2, role: 'ASSISTANT', content: reply.answer, createdAt,
      journeyRequestId: reply.journeyRequestId, status: reply.status }
  ];
  messages.value = [...messages.value, ...newMessages].slice(-40);
}

function resetConversation(): void {
  requests.invalidate();
  session.value = null;
  pending.value = null;
  messages.value = [];
  notice.value = null;
  restoring.value = false;
  loading.value = false;
  closed.value = false;
  setLatest(null, []);
  save();
}

function newConversation(): void {
  cancelVoice();
  hint.value = '';
  const previous = session.value;
  resetConversation();
  draft.value = '';
  if (previous) void closeAssistantSession(previous).catch(() => {});
}

function retry(): void {
  cancelVoice();
  if (pending.value) {
    void sendPending();
  } else {
    void restore();
  }
}

async function openHistory(journeyId: string): Promise<void> {
  cancelVoice();
  const owner = session.value;
  if (!owner || loading.value || restoring.value) return;
  const token = requests.begin();
  loading.value = true;
  notice.value = null;
  try {
    const result = await getAssistantJourney(owner, journeyId);
    if (!requests.isCurrent(token) || result.requestId !== journeyId) return;
    historyJourney.value = result;
    selectedPlanId.value = defaultSelectedPlanId(result.plans);
  } catch (error) {
    if (requests.isCurrent(token) && !handleMissingConversation(error)) showError(error);
  } finally {
    if (requests.isCurrent(token)) {
      loading.value = false;
      scrollToEnd();
    }
  }
}

function returnToLatest(): void {
  historyJourney.value = null;
  selectedPlanId.value = defaultSelectedPlanId(latest.value?.journey?.plans ?? []);
}

function selectPlan(planId: string): void {
  const id = selectExistingPlanId(visibleJourney.value?.plans ?? [], planId);
  if (id) selectedPlanId.value = id;
}

onShow(() => {
  syncNavBar();
  void restore();
});
onHide(cancelVoice);
onUnload(() => { cancelVoice(); requests.invalidate(); });
</script>

<style scoped>
.chat {
  min-height: 100vh;
  padding: 16rpx 24rpx calc(36rpx + env(safe-area-inset-bottom));
  box-sizing: border-box;
  background: linear-gradient(180deg, #f5f5f7 0%, #f2f2f7 100%);
  color: #1d1d1f;
}

.toolbar, .toolbar-right, .composer, .route-head, .history {
  display: flex;
  align-items: center;
  gap: 12rpx;
}

.toolbar {
  position: sticky;
  top: 0;
  z-index: 3;
  justify-content: space-between;
  margin-bottom: 18rpx;
  padding: 10rpx 0;
  background: rgba(242, 242, 247, 0.90);
}

.meeting-sides {
  display: flex;
  gap: 12rpx;
}

.meeting-sides .candidate {
  flex: 1;
  width: auto;
  text-align: center;
}

.chat .candidate.meeting-selected {
  border-color: #007aff;
}

.plain-button, .glass-btn, .glass-chip, .outline, .candidate, .send {
  margin: 0;
  padding: 10rpx 22rpx;
  font-size: 24rpx;
  line-height: 1.45;
  border-radius: 999rpx;
}

.plain-button::after, .glass-btn::after, .glass-chip::after, .outline::after, .candidate::after, .send::after {
  border: none;
}

.plain-button {
  background: transparent;
  color: #007aff;
  font-weight: 600;
}

/* 液态玻璃胶囊按钮 */
.toolbar-pill {
  background: linear-gradient(145deg, rgba(255, 255, 255, 0.90) 0%, rgba(240, 245, 252, 0.70) 100%);
  border: 1rpx solid rgba(255, 255, 255, 0.94);
  border-radius: 999rpx;
  padding: 10rpx 22rpx;
  color: #1d1d1f;
  font-weight: 600;
  box-shadow: inset 0 1.5rpx 0 rgba(255, 255, 255, 1), 0 6rpx 18rpx rgba(15, 23, 42, 0.08);
  backdrop-filter: blur(20px) saturate(180%);
  -webkit-backdrop-filter: blur(20px) saturate(180%);
  transition: transform 0.14s ease, opacity 0.14s ease;
}

.glass-btn-pressed {
  transform: scale(0.96);
  opacity: 0.88;
}

.welcome {
  margin-bottom: 20rpx;
  padding: 26rpx;
  border-radius: 32rpx;
  background: rgba(255, 255, 255, 0.94);
  border: 1rpx solid rgba(15, 23, 42, 0.06);
  box-shadow: 0 12rpx 32rpx rgba(15, 23, 42, 0.06);
}

.welcome-banner {
  display: flex;
  align-items: center;
  gap: 18rpx;
}

.welcome-orb {
  width: 78rpx;
  height: 78rpx;
  border-radius: 24rpx;
  flex-shrink: 0;
  box-shadow: 0 8rpx 20rpx rgba(0, 122, 255, 0.24);
}

.welcome-copy {
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 6rpx;
}

.welcome-title {
  font-size: 30rpx;
  font-weight: 700;
  color: #1d1d1f;
}

.welcome-sub {
  font-size: 22rpx;
  color: #6e6e73;
  line-height: 1.5;
}

.welcome-body {
  margin-top: 20rpx;
  display: flex;
  flex-direction: column;
  gap: 12rpx;
}

.glass-chip {
  width: 100%;
  text-align: left;
  border-radius: 999rpx;
  padding: 15rpx 24rpx;
  background: linear-gradient(145deg, rgba(246, 244, 255, 0.92) 0%, rgba(232, 241, 255, 0.78) 100%);
  border: 1rpx solid rgba(99, 102, 241, 0.24);
  color: #3730a3;
  font-size: 24rpx;
  font-weight: 600;
  box-shadow: inset 0 1.5rpx 0 rgba(255, 255, 255, 0.96), 0 6rpx 18rpx rgba(79, 70, 229, 0.10);
  backdrop-filter: blur(18px) saturate(180%);
  -webkit-backdrop-filter: blur(18px) saturate(180%);
}

.notice {
  margin-bottom: 16rpx;
  padding: 16rpx 22rpx;
  border-radius: 20rpx;
  font-size: 23rpx;
  display: flex;
  flex-direction: column;
  gap: 10rpx;
}

.notice-demo {
  background: rgba(255, 159, 10, 0.14);
  border: 1rpx solid rgba(255, 159, 10, 0.28);
  color: #995500;
  font-weight: 600;
}

.notice-alert {
  background: rgba(255, 59, 48, 0.10);
  border: 1rpx solid rgba(255, 59, 48, 0.25);
  color: #d70015;
}

/* iMessage 风格气泡 */
.message {
  max-width: 86%;
  margin-bottom: 16rpx;
  padding: 20rpx 24rpx;
  border-radius: 28rpx;
  border-bottom-left-radius: 8rpx;
  background: rgba(255, 255, 255, 0.96);
  border: 1rpx solid rgba(15, 23, 42, 0.06);
  box-shadow: 0 6rpx 18rpx rgba(15, 23, 42, 0.05);
}

.message.user {
  margin-left: auto;
  border-bottom-left-radius: 28rpx;
  border-bottom-right-radius: 8rpx;
  background: linear-gradient(180deg, #1086ff 0%, #0071e3 100%);
  border-color: transparent;
  color: #ffffff;
  box-shadow: 0 8rpx 20rpx rgba(0, 122, 255, 0.30);
}

.message-text {
  font-size: 27rpx;
  line-height: 1.55;
  white-space: pre-wrap;
  word-break: break-word;
}

.pending-hint {
  display: block;
  margin-top: 8rpx;
  font-size: 21rpx;
  opacity: 0.85;
}

.history {
  margin-top: 12rpx;
  padding-top: 10rpx;
  border-top: 1rpx solid rgba(60, 60, 67, 0.10);
  justify-content: space-between;
}

.history-label,
.muted {
  font-size: 21rpx;
  color: #8e8e93;
}

.history-btn {
  padding: 4rpx 16rpx;
  border-radius: 999rpx;
  background: rgba(0, 122, 255, 0.12);
}

.choices {
  margin: 16rpx 0;
  padding: 20rpx;
  border-radius: 24rpx;
  background: rgba(255, 255, 255, 0.94);
  border: 1rpx solid rgba(15, 23, 42, 0.06);
  display: flex;
  flex-direction: column;
  gap: 12rpx;
}

.choice-title {
  display: block;
  margin-bottom: 10rpx;
  font-size: 24rpx;
  font-weight: 700;
  color: #515154;
}

.candidate {
  width: 100%;
  text-align: left;
  margin-bottom: 10rpx;
  padding: 16rpx 22rpx;
  border-radius: 22rpx;
  background: linear-gradient(145deg, rgba(255, 255, 255, 0.92) 0%, rgba(242, 245, 250, 0.80) 100%);
  border: 1rpx solid rgba(15, 23, 42, 0.08);
  color: #1d1d1f;
  font-weight: 600;
  box-shadow: inset 0 1.5rpx 0 rgba(255, 255, 255, 0.96), 0 4rpx 14rpx rgba(15, 23, 42, 0.06);
}

.outline {
  background: linear-gradient(145deg, rgba(240, 247, 255, 0.94) 0%, rgba(226, 239, 255, 0.80) 100%);
  border: 1rpx solid rgba(0, 122, 255, 0.24);
  color: #007aff;
  font-weight: 600;
  box-shadow: inset 0 1.5rpx 0 rgba(255, 255, 255, 0.94), 0 4rpx 14rpx rgba(0, 122, 255, 0.10);
}

.route {
  margin-top: 18rpx;
}

.route-head {
  justify-content: space-between;
  margin-bottom: 10rpx;
}

.route-title {
  font-size: 29rpx;
  font-weight: 700;
  color: #1d1d1f;
}

.route-warn {
  display: block;
  margin-bottom: 10rpx;
  padding: 12rpx 16rpx;
  border-radius: 14rpx;
  background: rgba(255, 159, 10, 0.14);
  color: #995500;
  font-size: 22rpx;
}

.composer {
  margin-top: 22rpx;
  padding: 14rpx 16rpx;
  border-radius: 28rpx;
  background: rgba(255, 255, 255, 0.96);
  border: 1rpx solid rgba(15, 23, 42, 0.08);
  box-shadow: 0 10rpx 28rpx rgba(15, 23, 42, 0.08);
  align-items: flex-end;
}

.voice-hint {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-top: 20rpx;
  font-size: 26rpx;
}
.voice-hint button, .composer .voice { flex-shrink: 0; }
.composer .voice { padding: 14rpx 20rpx; }
.chat .composer .voice.recording { background: #bc2938; color: white; }
.composer textarea {
  min-width: 0;
  flex: 1;
  min-height: 58rpx;
  padding: 8rpx 10rpx;
  font-size: 27rpx;
  color: #1d1d1f;
}

.send {
  flex-shrink: 0;
  border-radius: 999rpx;
  padding: 14rpx 30rpx;
  border: 1rpx solid rgba(255, 255, 255, 0.36);
  background: linear-gradient(160deg, rgba(46, 154, 255, 0.96) 0%, rgba(0, 114, 232, 0.96) 100%);
  color: #ffffff;
  font-weight: 700;
  box-shadow: inset 0 1.5rpx 0 rgba(255, 255, 255, 0.48), 0 8rpx 20rpx rgba(0, 122, 255, 0.34);
}

.send[disabled] {
  background: rgba(0, 122, 255, 0.36) !important;
  color: rgba(255, 255, 255, 0.72) !important;
  box-shadow: none;
}

/* ---------- Dark Mode ---------- */
.chat.theme-dark {
  background: linear-gradient(180deg, #0b0f17 0%, #10141e 100%);
  color: #f5f5f7;
}

.chat.theme-dark .toolbar {
  background: rgba(11, 15, 23, 0.90);
}

.chat.theme-dark .candidate.meeting-selected {
  border-color: #60a5fa;
}

.chat.theme-dark .toolbar-pill {
  color: #f5f5f7;
  background: linear-gradient(145deg, rgba(66, 74, 94, 0.70) 0%, rgba(30, 35, 48, 0.80) 100%);
  border-color: rgba(255, 255, 255, 0.20);
  box-shadow: inset 0 1.5rpx 0 rgba(255, 255, 255, 0.28), 0 8rpx 22rpx rgba(0, 0, 0, 0.42);
}

.chat.theme-dark .welcome,
.chat.theme-dark .choices,
.chat.theme-dark .composer {
  background: #1a1d26;
  border-color: rgba(255, 255, 255, 0.10);
  box-shadow: 0 12rpx 32rpx rgba(0, 0, 0, 0.42);
}

.chat.theme-dark .welcome-title,
.chat.theme-dark .route-title,
.chat.theme-dark .composer textarea,
.chat.theme-dark .candidate {
  color: #f5f5f7;
}

.chat.theme-dark .welcome-sub,
.chat.theme-dark .choice-title {
  color: #98989d;
}

.chat.theme-dark .glass-chip {
  background: linear-gradient(145deg, rgba(84, 72, 174, 0.38) 0%, rgba(34, 44, 78, 0.62) 100%);
  border-color: rgba(167, 139, 250, 0.36);
  color: #ddd6fe;
  box-shadow: inset 0 1.5rpx 0 rgba(220, 210, 255, 0.22), 0 8rpx 20rpx rgba(0, 0, 0, 0.36);
}

.chat.theme-dark .outline,
.chat.theme-dark .history-btn {
  background: linear-gradient(145deg, rgba(16, 132, 255, 0.28) 0%, rgba(16, 98, 210, 0.22) 100%);
  border-color: rgba(64, 156, 255, 0.36);
  color: #64b5ff;
  box-shadow: inset 0 1rpx 0 rgba(255, 255, 255, 0.18);
}

.chat.theme-dark .message {
  background: #232732;
  border-color: rgba(255, 255, 255, 0.08);
  color: #f5f5f7;
}

.chat.theme-dark .message.user {
  background: linear-gradient(180deg, #1086ff 0%, #0071e3 100%);
  color: #ffffff;
}

.chat.theme-dark .candidate {
  background: linear-gradient(145deg, rgba(56, 63, 80, 0.72) 0%, rgba(32, 37, 48, 0.84) 100%);
  border-color: rgba(255, 255, 255, 0.14);
  box-shadow: inset 0 1rpx 0 rgba(255, 255, 255, 0.18);
}

.chat.theme-dark .notice-demo,
.chat.theme-dark .route-warn {
  color: #ffd60a;
}
.accessible .send { background: #005A91 !important; color: #fff !important; font-weight: 700; text-decoration: underline; }
</style>
