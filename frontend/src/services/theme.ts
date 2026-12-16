import { computed, ref } from 'vue';

export type AppTheme = 'light' | 'dark';

const THEME_STORAGE_KEY = 'zhixing.theme.v1';

function readStoredTheme(): AppTheme {
  try {
    const saved = uni.getStorageSync(THEME_STORAGE_KEY);
    if (saved === 'dark' || saved === 'light') return saved;
  } catch {
    // Ignore storage read errors and fall back to light theme.
  }
  return 'light';
}

export const appTheme = ref<AppTheme>(readStoredTheme());
export const isDark = computed(() => appTheme.value === 'dark');

export function syncNavBar(theme: AppTheme = appTheme.value): void {
  const dark = theme === 'dark';
  if (typeof uni.setNavigationBarColor === 'function') {
    uni.setNavigationBarColor({
      frontColor: dark ? '#ffffff' : '#000000',
      backgroundColor: dark ? '#14171f' : '#f2f2f7',
      animation: { duration: 180, timingFunc: 'easeInOut' }
    });
  }
  if (typeof uni.setBackgroundColor === 'function') {
    uni.setBackgroundColor({
      backgroundColor: dark ? '#0b0f17' : '#f2f2f7',
      backgroundColorTop: dark ? '#0b0f17' : '#f2f2f7',
      backgroundColorBottom: dark ? '#0b0f17' : '#f2f2f7'
    });
  }
}

export function setAppTheme(next: AppTheme): void {
  appTheme.value = next;
  try {
    uni.setStorageSync(THEME_STORAGE_KEY, next);
  } catch {
    // Ignore storage write errors.
  }
  syncNavBar(next);
}

export function toggleAppTheme(): AppTheme {
  const next: AppTheme = appTheme.value === 'dark' ? 'light' : 'dark';
  setAppTheme(next);
  return next;
}
