import { onHide, onShow, onUnload } from '@dcloudio/uni-app';
import { ref } from 'vue';
import { ApiRequestError, getServiceAvailability } from './api';

export function useOfflineExampleNotice(requiresModel = false) {
  const notice = ref('');
  let sequence = 0;

  async function refresh(isConnected: boolean): Promise<void> {
    const request = ++sequence;
    if (!isConnected) {
      notice.value = '设备当前离线。';
      return;
    }
    try {
      const availability = await getServiceAvailability();
      if (request !== sequence) return;
      notice.value = availability.demo ? '当前使用离线演示服务。'
        : availability.routingConfigured === false ? '请在服务设置中配置高德 Web 服务 Key。'
          : requiresModel && availability.modelConfigured === false ? '请在服务设置中配置模型 API Key。' : '';
    } catch (error) {
      if (request !== sequence) return;
      notice.value = error instanceof ApiRequestError && error.code.startsWith('NETWORK_') ? '暂时无法连接出行服务。' : '';
    }
  }

  function networkChanged({ isConnected }: { isConnected: boolean }): void {
    void refresh(isConnected);
  }

  function stop(): void {
    sequence += 1;
    uni.offNetworkStatusChange?.(networkChanged);
  }

  onShow(() => {
    const probe = ++sequence;
    uni.onNetworkStatusChange(networkChanged);
    uni.getNetworkType({
      success: ({ networkType }) => { if (probe === sequence) void refresh(networkType !== 'none'); },
      fail: () => { if (probe === sequence) void refresh(true); }
    });
  });
  onHide(stop);
  onUnload(stop);
  return notice;
}

let openOnReturn = false;

export function requestOfflineExample(): void {
  openOnReturn = true;
  uni.navigateBack({ fail: () => uni.reLaunch({ url: '/pages/index/index' }) });
}

export function takeOfflineExampleRequest(): boolean {
  const requested = openOnReturn;
  openOnReturn = false;
  return requested;
}
