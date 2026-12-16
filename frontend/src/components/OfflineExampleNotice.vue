<template>
  <view class="offline-notice" :class="{ 'theme-dark': dark }">
    <view class="offline-copy">
      <text class="offline-title">离线示例可用</text>
      <text class="offline-reason">{{ reason }}</text>
    </view>
    <button class="offline-action" :disabled="disabled" @tap="emit('open')">查看示例</button>
  </view>
</template>

<script setup lang="ts">
defineProps<{ reason: string; dark?: boolean; disabled?: boolean }>();
const emit = defineEmits<{ (event: 'open'): void }>();
</script>

<style scoped>
.offline-notice {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16rpx;
  padding: 18rpx 22rpx;
  border-radius: 26rpx;
  background: linear-gradient(145deg, rgba(255, 255, 255, 0.88) 0%, rgba(236, 245, 255, 0.78) 100%);
  border: 1rpx solid rgba(0, 122, 255, 0.20);
  box-shadow: inset 0 1.5rpx 0 rgba(255, 255, 255, 0.96), 0 8rpx 22rpx rgba(0, 122, 255, 0.08);
  backdrop-filter: blur(18px) saturate(180%);
  -webkit-backdrop-filter: blur(18px) saturate(180%);
  color: #1d1d1f;
}

.offline-copy {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 4rpx;
}

.offline-title {
  font-size: 25rpx;
  font-weight: 700;
  color: #1d1d1f;
}

.offline-reason {
  font-size: 22rpx;
  color: #515154;
  line-height: 1.4;
}

.offline-action {
  margin: 0;
  padding: 12rpx 22rpx;
  border-radius: 999rpx;
  font-size: 23rpx;
  font-weight: 700;
  line-height: 1.3;
  flex-shrink: 0;
  background: linear-gradient(145deg, rgba(255, 255, 255, 0.94) 0%, rgba(235, 244, 255, 0.82) 100%);
  border: 1rpx solid rgba(0, 122, 255, 0.26);
  color: #007aff;
  box-shadow: inset 0 1.5rpx 0 rgba(255, 255, 255, 1), 0 6rpx 16rpx rgba(0, 122, 255, 0.12);
}

.offline-action::after { border: none; }
.offline-action[disabled] { opacity: 0.55; }

.offline-notice.theme-dark {
  background: linear-gradient(145deg, rgba(36, 56, 88, 0.62) 0%, rgba(22, 32, 52, 0.80) 100%);
  border-color: rgba(96, 165, 250, 0.30);
  box-shadow: inset 0 1.5rpx 0 rgba(160, 210, 255, 0.20), 0 10rpx 26rpx rgba(0, 0, 0, 0.38);
  color: #f5f5f7;
}

.offline-notice.theme-dark .offline-title {
  color: #f5f5f7;
}

.offline-notice.theme-dark .offline-reason {
  color: #b8c7de;
}

.theme-dark .offline-action {
  background: linear-gradient(145deg, rgba(64, 92, 138, 0.74) 0%, rgba(36, 54, 86, 0.84) 100%);
  border-color: rgba(147, 197, 253, 0.36);
  color: #93c5fd;
  box-shadow: inset 0 1.5rpx 0 rgba(255, 255, 255, 0.24), 0 6rpx 16rpx rgba(0, 0, 0, 0.32);
}
</style>
