import { ref } from 'vue';
import type { SegmentCategory } from './journey-segment-meta';

const key = 'zhixing.color-access.v1';
export const colorAccess = ref(false);
try { colorAccess.value = uni.getStorageSync(key) === true; } catch { /* 默认关闭 */ }

export function toggleColorAccess(): void {
  colorAccess.value = !colorAccess.value;
  try { uni.setStorageSync(key, colorAccess.value); } catch {
    uni.showToast({ title: '本次已生效，无法保存偏好', icon: 'none' });
  }
}

const palette = {
  campus: ['#005A91', '#79CEFF'],
  'city-walk': ['#623A91', '#D7B5FF'],
  ride: ['#963F00', '#FFBD70'],
  other: ['#364456', '#E3EAF2']
};

export function routeColor(category: SegmentCategory, dark = false): string {
  return palette[category][dark ? 1 : 0];
}
