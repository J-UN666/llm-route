import { ref } from 'vue';
import { API_BASE_URL, DEMO_MODE, personalHeaders } from './api';

// WeChat shares one recorder across pages. Install listeners only once and
// keep a cancelled recording isolated until the native stop event arrives.
type Capture = {
  cancelled: boolean;
  started: () => void;
  stopped: (path: string) => void;
  failed: () => void;
};
let recorder: UniApp.RecorderManager | undefined;
let capture: Capture | undefined;

function getRecorder() {
  if (recorder) return recorder;
  const manager = uni.getRecorderManager();
  manager.onStart(() => {
    if (capture?.cancelled) manager.stop();
    else capture?.started();
  });
  manager.onStop(({ tempFilePath }) => {
    const current = capture;
    capture = undefined;
    if (current && !current.cancelled) current.stopped(tempFilePath);
  });
  manager.onError(() => {
    const current = capture;
    capture = undefined;
    if (current && !current.cancelled) current.failed();
  });
  recorder = manager;
  return manager;
}

export function useVoiceInput(accept: (text: string) => string) {
  const phase = ref<'idle' | 'starting' | 'recording' | 'recognizing'>('idle');
  const hint = ref('');
  let upload: UniApp.UploadTask | undefined;
  let generation = 0;

  function finish(message: string) {
    generation++;
    phase.value = 'idle';
    upload = undefined;
    hint.value = message;
  }

  function cancel() {
    if (phase.value === 'idle') return;
    const task = upload;
    const stop = phase.value === 'recording';
    if (capture) capture.cancelled = true;
    finish('已取消语音输入');
    task?.abort();
    if (stop) recorder?.stop();
  }

  function recognize(filePath: string) {
    const id = generation;
    phase.value = 'recognizing';
    hint.value = '正在识别语音…';
    try {
      upload = uni.uploadFile({
        url: API_BASE_URL + '/api/assistant/transcribe',
        filePath, name: 'file', header: personalHeaders(), timeout: 40000,
        success(response) {
          if (id !== generation) return;
          try {
            const result = JSON.parse(response.data);
            if (response.statusCode !== 200 || !result.text?.trim()) {
              finish(result.message || '没听清，请再试一次');
              return;
            }
            finish('');
            hint.value = accept(result.text.trim());
          } catch {
            finish('语音识别失败，请重试');
          }
        },
        fail() {
          if (id === generation) finish('无法上传录音，请检查网络或改用文字');
        }
      });
    } catch {
      finish('无法上传录音，请检查服务设置');
    }
  }

  function toggle() {
    if (phase.value === 'recording') {
      phase.value = 'recognizing';
      hint.value = '正在结束录音…';
      recorder?.stop();
      return;
    }
    if (phase.value !== 'idle') return;
    if (DEMO_MODE) return finish('离线演示不支持语音，请使用文字输入');
    if (capture) return finish('麦克风正在使用中，请稍后重试');
    phase.value = 'starting';
    hint.value = '正在请求麦克风权限…';
    try {
      const manager = getRecorder();
      capture = {
        cancelled: false,
        started() {
          phase.value = 'recording';
          hint.value = '正在录音，最长 30 秒。停止后由 DeepSeek 转写。';
        },
        stopped: recognize,
        failed: () => finish('录音失败，请在微信设置中允许使用麦克风后重试')
      };
      manager.start({ duration: 30000, sampleRate: 16000, numberOfChannels: 1, format: 'wav' });
    } catch {
      capture = undefined;
      finish('无法启动麦克风，请改用文字输入');
    }
  }

  return { phase, hint, toggle, cancel };
}
