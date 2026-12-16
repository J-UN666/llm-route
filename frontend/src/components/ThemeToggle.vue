<template>
  <button
    class="theme-toggle"
    :class="{ 'is-dark': isDark }"
    hover-class="theme-edge-pressed"
    :hover-stay-time="70"
    :aria-label="isDark ? '切换为浅色模式' : '切换为深色模式'"
    @tap.stop="onToggle"
  >
    <view class="theme-edge-orb">
      <text class="theme-edge-ico">{{ isDark ? '☀' : '☾' }}</text>
    </view>
    <text class="theme-edge-label">{{ isDark ? '浅色' : '深色' }}</text>
  </button>
</template>

<script setup lang="ts">
import { isDark, toggleAppTheme } from '@/services/theme';

function onToggle(): void {
  toggleAppTheme();
}
</script>

<style scoped>
.theme-toggle {
  margin: 0;
  display: flex;
  align-items: center;
  flex-shrink: 0;
  gap: 8rpx;
  padding: 6rpx 16rpx 6rpx 8rpx;
  border-radius: 999rpx;
  background: linear-gradient(
    145deg,
    rgba(255, 255, 255, 0.86) 0%,
    rgba(244, 248, 255, 0.68) 58%,
    rgba(232, 240, 252, 0.78) 100%
  );
  border: 1rpx solid rgba(255, 255, 255, 0.94);
  box-shadow:
    inset 0 2rpx 0 rgba(255, 255, 255, 0.96),
    inset 1rpx 0 0 rgba(255, 255, 255, 0.82),
    -4rpx 10rpx 28rpx rgba(15, 23, 42, 0.14),
    0 2rpx 8rpx rgba(15, 23, 42, 0.06);
  backdrop-filter: blur(22px) saturate(190%);
  -webkit-backdrop-filter: blur(22px) saturate(190%);
  transition: transform 0.16s ease, opacity 0.16s ease;
}

.theme-toggle::after {
  border: none;
}

.theme-edge-pressed {
  transform: scale(0.95);
  opacity: 0.92;
}

.theme-edge-orb {
  width: 44rpx;
  height: 44rpx;
  border-radius: 50%;
  background: linear-gradient(155deg, #1d2433 0%, #37435c 100%);
  box-shadow: inset 0 1rpx 0 rgba(255, 255, 255, 0.32), 0 4rpx 10rpx rgba(15, 23, 42, 0.22);
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.theme-edge-ico {
  font-size: 24rpx;
  line-height: 1;
  color: #f8fafc;
}

.theme-edge-label {
  font-size: 22rpx;
  font-weight: 700;
  letter-spacing: 0.4rpx;
  color: #1d1d1f;
  line-height: 1;
}

/* ---------- Dark Liquid Glass ---------- */
.theme-toggle.is-dark {
  background: linear-gradient(
    145deg,
    rgba(68, 76, 98, 0.72) 0%,
    rgba(36, 42, 58, 0.64) 58%,
    rgba(22, 26, 36, 0.80) 100%
  );
  border-color: rgba(255, 255, 255, 0.22);
  box-shadow:
    inset 0 1.5rpx 0 rgba(255, 255, 255, 0.34),
    inset 1rpx 0 0 rgba(255, 255, 255, 0.18),
    -6rpx 12rpx 32rpx rgba(0, 0, 0, 0.48),
    0 2rpx 8rpx rgba(0, 0, 0, 0.30);
}

.theme-toggle.is-dark .theme-edge-orb {
  background: linear-gradient(155deg, #ffd60a 0%, #ff9f0a 100%);
  box-shadow: inset 0 1rpx 0 rgba(255, 255, 255, 0.55), 0 4rpx 14rpx rgba(255, 184, 0, 0.36);
}

.theme-toggle.is-dark .theme-edge-ico {
  color: #1c1400;
}

.theme-toggle.is-dark .theme-edge-label {
  color: #f5f5f7;
}
</style>
