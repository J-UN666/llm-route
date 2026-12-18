<template>
  <view class="settings" :class="{ accessible: colorAccess,  'theme-dark': isDark }">
    <view class="settings-hero">
      <image class="settings-emblem" src="/static/brand-emblem.png" mode="aspectFit" />
      <view class="settings-hero-copy">
        <text class="settings-hero-title">外观与服务设置</text>
        <text class="settings-hero-sub">切换浅色/深色外观、托管服务或个人高德与模型 Key</text>
      </view>
    </view>

    <!-- 外观模式：浅色 / 深色 -->
    <view class="panel">
      <text class="heading">外观模式</text>
      <view class="modes">
        <button class="mode-btn" :class="{ active: !isDark }" @tap="chooseTheme('light')">浅色模式</button>
        <button class="mode-btn" :class="{ active: isDark }" @tap="chooseTheme('dark')">深色模式</button>
      </view>
      <text class="hint">立即同步至首页、助手与方案地图，自动记住你的偏好。</text>
    </view>

    <view class="panel">
      <view class="row">
        <text class="heading">无障碍 · 色盲模式</text>
        <switch aria-label="色盲模式" color="#005A91" :checked="colorAccess" @change="toggleColorAccess" />
      </view>
      <text class="hint">{{ colorAccess ? '已开启' : '已关闭' }} · 步行用虚线，乘车用实线，选中项加下划线。</text>
    </view>

    <view class="panel">
      <text class="heading">服务模式</text>
      <view class="modes">
        <button class="mode-btn" :class="{ active: mode === 'default' }" :disabled="busy" @tap="choose('default')">
          默认托管服务
        </button>
        <button class="mode-btn" :class="{ active: mode === 'personal' }" :disabled="busy || !PERSONAL_CONFIG_ENABLED"
          @tap="choose('personal')">
          个人配置
        </button>
      </view>
      <text v-if="!PERSONAL_CONFIG_ENABLED" class="hint">个人配置仅在 HTTPS 渠道可用。</text>
      <text v-else-if="mode === 'default'" class="hint">当前使用项目提供的服务。</text>
      <text v-else class="hint">
        Key 在后端内存保存 30 分钟，重启服务后失效。关闭小程序进程后需重新配置。
      </text>
    </view>

    <view v-if="mode === 'personal'" class="personal">
      <view class="panel">
        <view class="row">
          <text class="label">高德 Web 服务 Key</text>
          <text class="status" :class="{ 'status-ok': config?.amapVerified }">{{ config?.amapVerified ? '已验证' : '未验证' }}</text>
        </view>
        <input v-model="amapKey" password maxlength="32" :disabled="busy" class="key"
          placeholder="输入高德 Web 服务 Key" />
        <view class="actions">
          <button class="btn-verify" :loading="operation === 'amap'" :disabled="busy || !amapKey.trim()" @tap="save('amap')">
            {{ config?.amapVerified ? '验证并更新' : '验证并启用' }}
          </button>
          <button v-if="config?.amapVerified" class="btn-revoke" :disabled="busy" @tap="revoke('amap')">撤销</button>
        </view>
        <text class="hint">只配置高德即可使用普通行程查询。</text>
      </view>

      <view class="panel">
        <view class="row">
          <text class="label">模型 API Key</text>
          <text class="status" :class="{ 'status-ok': config?.modelVerified }">{{ config?.modelVerified ? '已验证' : '未验证' }}</text>
        </view>
        <text v-if="config?.modelVerified" class="hint">当前模型 {{ config.model }}</text>
        <picker :range="models" :value="modelIndex" :disabled="busy || models.length === 0" @change="selectModel">
          <view class="key model">
            <text>{{ provider }} · {{ models[modelIndex] || '加载模型中' }}</text>
            <text class="model-chevron">▾</text>
          </view>
        </picker>
        <input v-model="modelKey" password maxlength="160" :disabled="busy" class="key" placeholder="输入模型 API Key" />
        <view class="actions">
          <button class="btn-verify" :loading="operation === 'model'" :disabled="busy || !modelKey.trim() || models.length === 0"
            @tap="save('model')">
            {{ config?.modelVerified ? '验证并更新' : '验证并启用' }}
          </button>
          <button v-if="config?.modelVerified" class="btn-revoke" :disabled="busy" @tap="revoke('model')">撤销</button>
        </view>
      </view>

      <view v-if="config" class="expiry">
        <text class="expiry-text">有效至 {{ formatBeijingDateTime(config.expiresAt) }}（北京时间）</text>
        <button class="btn-revoke" :disabled="busy" @tap="revokeAll">撤销个人配置</button>
      </view>
    </view>
    <text v-if="notice" class="notice" :class="{ error: failed }" role="status">{{ notice }}</text>

  </view>
</template>

<script setup lang="ts">
import { colorAccess, toggleColorAccess } from '@/services/color-access';
import { computed, ref } from 'vue';
import { onHide, onShow, onUnload } from '@dcloudio/uni-app';
import {
  ApiRequestError, PERSONAL_CONFIG_ENABLED, formatBeijingDateTime, getModelOptions, getServiceConfig,
  getServiceMode, revokePersonalConfig, revokeServiceKey, setServiceMode, verifyServiceKey,
  type PersonalService, type ServiceConfigStatus, type ServiceMode
} from '@/services/api';
import { isDark, setAppTheme, syncNavBar, type AppTheme } from '@/services/theme';

const mode = ref(getServiceMode());
const config = ref<ServiceConfigStatus | null>(null);
const provider = ref('');
const models = ref<string[]>([]);
const modelIndex = ref(0);
const amapKey = ref('');
const modelKey = ref('');
const notice = ref('');
const failed = ref(false);
const operation = ref('');
const busy = computed(() => operation.value.length > 0);

function chooseTheme(next: AppTheme): void {
  setAppTheme(next);
}

function clearInputs(): void {
  amapKey.value = '';
  modelKey.value = '';
}

function showError(error: unknown): void {
  if (error instanceof ApiRequestError && error.code === 'SERVICE_CONFIG_EXPIRED') {
    config.value = null;
  }
  failed.value = true;
  notice.value = error instanceof ApiRequestError && error.serverMessage && !error.code.startsWith('NETWORK_')
    ? error.serverMessage : '暂时无法连接服务配置，请稍后重试。';
}

async function load(): Promise<void> {
  syncNavBar();
  if (!PERSONAL_CONFIG_ENABLED || mode.value !== 'personal' || busy.value) return;
  operation.value = 'load';
  const [options, status] = await Promise.allSettled([getModelOptions(), getServiceConfig()]);
  if (options.status === 'fulfilled') {
    provider.value = options.value.provider;
    models.value = options.value.models;
  } else {
    showError(options.reason);
  }
  if (status.status === 'fulfilled') {
    config.value = status.value;
    modelIndex.value = Math.max(0, models.value.indexOf(config.value?.model || ''));
  } else {
    showError(status.reason);
  }
  operation.value = '';
}

function choose(choice: ServiceMode): void {
  setServiceMode(choice);
  mode.value = choice;
  clearInputs();
  notice.value = '';
  void load();
}

function selectModel(event: { detail: { value: string | number } }): void {
  modelIndex.value = Number(event.detail.value);
}

async function update(action: string, request: () => Promise<ServiceConfigStatus | null>, message: string): Promise<void> {
  if (busy.value) return;
  operation.value = action;
  notice.value = '';
  failed.value = false;
  try {
    config.value = await request();
    notice.value = message;
  } catch (error) {
    showError(error);
  } finally {
    operation.value = '';
  }
}

function save(service: PersonalService): void {
  const input = service === 'amap' ? amapKey : modelKey;
  const key = input.value.trim();
  input.value = '';
  void update(service, () => verifyServiceKey(service, key, models.value[modelIndex.value]), '验证通过，已启用。');
}

function revoke(service: PersonalService): void {
  const input = service === 'amap' ? amapKey : modelKey;
  input.value = '';
  void update('revoke', () => revokeServiceKey(service), '已撤销该 Key。');
}

function revokeAll(): void {
  clearInputs();
  void update('revoke', async () => {
    await revokePersonalConfig();
    return null;
  }, '个人配置已撤销。可重新验证 Key，或选择默认托管服务。');
}

onShow(load);
onHide(clearInputs);
onUnload(clearInputs);
</script>

<style scoped>
.settings {
  min-height: 100vh;
  padding: 24rpx 24rpx calc(40rpx + env(safe-area-inset-bottom));
  box-sizing: border-box;
  background: linear-gradient(180deg, #f5f5f7 0%, #f2f2f7 100%);
  color: #1d1d1f;
  display: flex;
  flex-direction: column;
  gap: 20rpx;
}

.settings-hero {
  display: flex;
  align-items: center;
  gap: 20rpx;
  padding: 24rpx 26rpx;
  border-radius: 32rpx;
  background: rgba(255, 255, 255, 0.94);
  border: 1rpx solid rgba(15, 23, 42, 0.06);
  box-shadow: 0 10rpx 28rpx rgba(15, 23, 42, 0.06);
}

.settings-emblem {
  width: 76rpx;
  height: 76rpx;
  border-radius: 22rpx;
  flex-shrink: 0;
}

.settings-hero-copy {
  flex: 1;
  min-width: 0;
}

.settings-hero-title {
  display: block;
  font-size: 32rpx;
  font-weight: 700;
  color: #1d1d1f;
}

.settings-hero-sub {
  display: block;
  margin-top: 6rpx;
  font-size: 22rpx;
  color: #6e6e73;
  line-height: 1.45;
}

.personal {
  display: flex;
  flex-direction: column;
  gap: 20rpx;
}

.panel {
  display: flex;
  flex-direction: column;
  gap: 16rpx;
  background: rgba(255, 255, 255, 0.94);
  padding: 26rpx;
  border-radius: 32rpx;
  border: 1rpx solid rgba(15, 23, 42, 0.06);
  box-shadow: 0 10rpx 28rpx rgba(15, 23, 42, 0.05);
}

.heading {
  font-size: 30rpx;
  font-weight: 700;
  color: #1d1d1f;
}

.label {
  font-size: 27rpx;
  font-weight: 700;
  color: #1d1d1f;
}

.row, .actions, .modes {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10rpx;
}

.row {
  justify-content: space-between;
}

.modes {
  padding: 6rpx;
  border-radius: 999rpx;
  background: rgba(118, 118, 128, 0.11);
  border: 1rpx solid rgba(15, 23, 42, 0.05);
}

.mode-btn {
  flex: 1;
  margin: 0;
  padding: 12rpx 18rpx;
  font-size: 25rpx;
  font-weight: 600;
  border-radius: 999rpx;
  color: #6e6e73;
  background: transparent;
}

.mode-btn::after, .btn-verify::after, .btn-revoke::after {
  border: none;
}

.mode-btn.active {
  color: #1d1d1f;
  background: linear-gradient(145deg, rgba(255, 255, 255, 0.96) 0%, rgba(242, 246, 252, 0.88) 100%);
  border: 1rpx solid rgba(255, 255, 255, 0.96);
  box-shadow: inset 0 1.5rpx 0 rgba(255, 255, 255, 1), 0 6rpx 16rpx rgba(15, 23, 42, 0.10);
}

.mode-btn[disabled] {
  background: transparent !important;
  color: rgba(110, 110, 115, 0.55) !important;
  opacity: 0.6;
}

.status {
  padding: 4rpx 16rpx;
  border-radius: 999rpx;
  font-size: 21rpx;
  font-weight: 600;
  color: #6e6e73;
  background: rgba(118, 118, 128, 0.12);
}

.status-ok {
  color: #16794b;
  background: rgba(40, 205, 65, 0.16);
}

.hint, .expiry-text {
  color: #6e6e73;
  font-size: 23rpx;
  line-height: 1.55;
}

.key {
  border: 2rpx solid rgba(15, 23, 42, 0.08);
  padding: 16rpx 20rpx;
  border-radius: 18rpx;
  min-height: 44rpx;
  background: rgba(118, 118, 128, 0.08);
  font-size: 26rpx;
  color: #1d1d1f;
}

.model {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.model-chevron {
  color: #8e8e93;
  font-size: 24rpx;
}

.btn-verify {
  margin: 0;
  padding: 10rpx 28rpx;
  border-radius: 999rpx;
  border: 1rpx solid rgba(255, 255, 255, 0.36);
  font-size: 25rpx;
  font-weight: 600;
  color: #ffffff;
  background: linear-gradient(160deg, rgba(46, 154, 255, 0.96) 0%, rgba(0, 114, 232, 0.96) 100%);
  box-shadow: inset 0 1.5rpx 0 rgba(255, 255, 255, 0.45), 0 8rpx 20rpx rgba(0, 122, 255, 0.32);
}

.btn-revoke {
  margin: 0;
  padding: 10rpx 24rpx;
  border-radius: 999rpx;
  font-size: 24rpx;
  font-weight: 600;
  color: #1d1d1f;
  background: linear-gradient(145deg, rgba(255, 255, 255, 0.90) 0%, rgba(238, 242, 248, 0.78) 100%);
  border: 1rpx solid rgba(15, 23, 42, 0.08);
  box-shadow: inset 0 1.5rpx 0 rgba(255, 255, 255, 0.95), 0 4rpx 14rpx rgba(15, 23, 42, 0.06);
}

.expiry {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  justify-content: space-between;
  gap: 12rpx;
  padding: 20rpx 24rpx;
  border-radius: 24rpx;
  background: rgba(255, 255, 255, 0.90);
  border: 1rpx solid rgba(15, 23, 42, 0.06);
}

.notice {
  display: block;
  padding: 20rpx 24rpx;
  border-radius: 20rpx;
  background: rgba(40, 205, 65, 0.14);
  border: 1rpx solid rgba(40, 205, 65, 0.28);
  color: #16794b;
  font-size: 24rpx;
  font-weight: 600;
}

.notice.error {
  color: #d70015;
  background: rgba(255, 59, 48, 0.12);
  border-color: rgba(255, 59, 48, 0.28);
}

/* ---------- Dark Mode ---------- */
.settings.theme-dark {
  background: linear-gradient(180deg, #0b0f17 0%, #10141e 100%);
  color: #f5f5f7;
}

.settings.theme-dark .settings-hero,
.settings.theme-dark .panel,
.settings.theme-dark .expiry {
  background: #1a1d26;
  border-color: rgba(255, 255, 255, 0.10);
  box-shadow: 0 12rpx 32rpx rgba(0, 0, 0, 0.42);
}

.settings.theme-dark .settings-hero-title,
.settings.theme-dark .heading,
.settings.theme-dark .label,
.settings.theme-dark .mode-btn.active,
.settings.theme-dark .key {
  color: #f5f5f7;
}

.settings.theme-dark .settings-hero-sub,
.settings.theme-dark .hint,
.settings.theme-dark .expiry-text,
.settings.theme-dark .mode-btn {
  color: #98989d;
}

.settings.theme-dark .modes {
  background: rgba(255, 255, 255, 0.07);
  border-color: rgba(255, 255, 255, 0.10);
}

.settings.theme-dark .mode-btn.active {
  background: linear-gradient(145deg, rgba(84, 92, 114, 0.84) 0%, rgba(52, 58, 74, 0.90) 100%);
  border-color: rgba(255, 255, 255, 0.22);
  box-shadow: inset 0 1.5rpx 0 rgba(255, 255, 255, 0.28), 0 6rpx 16rpx rgba(0, 0, 0, 0.36);
}

.settings.theme-dark .mode-btn[disabled] {
  background: transparent !important;
  color: rgba(152, 152, 157, 0.52) !important;
}

.settings.theme-dark .key {
  border-color: rgba(255, 255, 255, 0.12);
  background: rgba(255, 255, 255, 0.08);
}

.settings.theme-dark .status {
  color: #d1d1d6;
  background: rgba(255, 255, 255, 0.10);
}

.settings.theme-dark .status-ok {
  color: #32d74b;
  background: rgba(48, 209, 88, 0.18);
}

.settings.theme-dark .btn-revoke {
  color: #f5f5f7;
  background: linear-gradient(145deg, rgba(64, 72, 92, 0.72) 0%, rgba(34, 40, 54, 0.82) 100%);
  border-color: rgba(255, 255, 255, 0.18);
  box-shadow: inset 0 1.5rpx 0 rgba(255, 255, 255, 0.24), 0 6rpx 16rpx rgba(0, 0, 0, 0.34);
}
.accessible .mode-btn.active, .accessible .btn-verify { background: #005A91 !important; color: #fff !important; font-weight: 700; text-decoration: underline; }
</style>
