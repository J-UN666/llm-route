// MediaRecorder produces different containers on Safari and Chrome. Decode locally
// and resample to mono 16 kHz PCM so a 30-second turn stays below 1 MiB.
async function speechWav(blob) {
  const context = new OfflineAudioContext(1, 1, 16000);
  const buffer = await context.decodeAudioData(await blob.arrayBuffer());
  const samples = buffer.getChannelData(0);
  const bytes = new ArrayBuffer(44 + samples.length * 2);
  const view = new DataView(bytes);
  const tag = (offset, value) => {
    for (let i = 0; i < value.length; i++) view.setUint8(offset + i, value.charCodeAt(i));
  };
  tag(0, 'RIFF');
  view.setUint32(4, bytes.byteLength - 8, true);
  tag(8, 'WAVEfmt ');
  view.setUint32(16, 16, true);
  view.setUint16(20, 1, true);
  view.setUint16(22, 1, true);
  view.setUint32(24, 16000, true);
  view.setUint32(28, 32000, true);
  view.setUint16(32, 2, true);
  view.setUint16(34, 16, true);
  tag(36, 'data');
  view.setUint32(40, bytes.byteLength - 44, true);
  samples.forEach((sample, i) => {
    view.setInt16(44 + i * 2, Math.round(Math.max(-1, Math.min(1, sample)) * 32767), true);
  });
  return new Blob([bytes], {type: 'audio/wav'});
}

function setupVoiceInput({request, chatControls, unavailable}) {
  const button = document.getElementById('chat-voice');
  const cancel = document.getElementById('voice-cancel');
  const status = document.getElementById('voice-status');
  const input = document.getElementById('message');
  let active;

  function finish(message = '') {
    if (active) {
      clearTimeout(active.timer);
      active.controller.abort();
      active.stream?.getTracks().forEach(track => track.stop());
      active = null;
      chatControls(false);
    }
    input.readOnly = false;
    cancel.hidden = true;
    button.textContent = '语音输入';
    button.removeAttribute('aria-pressed');
    status.textContent = message;
  }

  function stop() {
    if (active?.recorder?.state !== 'recording') return;
    clearTimeout(active.timer);
    active.stopped = true;
    active.recorder.stop();
    active.stream.getTracks().forEach(track => track.stop());
    button.disabled = true;
    button.textContent = '识别中';
    status.textContent = '正在识别语音…';
    cancel.focus({preventScroll: true});
  }

  async function recognize(session, chunks) {
    if (active !== session) return;
    if (!session.stopped || performance.now() - session.started < 350) {
      finish('录音中断或太短，请重试');
      return;
    }
    try {
      const wav = await speechWav(new Blob(chunks));
      if (active !== session) return;
      const body = new FormData();
      body.append('file', wav, 'speech.wav');
      session.timer = setTimeout(() => finish('识别超时，请重试'), 40000);
      const result = await request('/api/assistant/transcribe', {
        method: 'POST', body, personal: true, signal: session.controller.signal
      });
      if (active !== session) return;
      const text = result.text?.trim();
      if (!text) return finish('没听清，请再试一次');
      const draft = input.value.trim();
      const combined = draft ? draft + ' ' + text : text;
      if (combined.length > input.maxLength) return finish('超过 500 字，请缩短后重试');
      input.value = combined;
      finish(draft ? '已追加语音文字，请确认后发送' : '');
      if (draft) input.focus();
      else input.form.requestSubmit();
    } catch (error) {
      if (active === session) finish(error.name === 'EncodingError' ? '录音无法解码，请重试' : error.message);
    }
  }

  button.addEventListener('click', async () => {
    if (active) return stop();
    if (unavailable()) return finish('请先在服务设置中启用 DeepSeek，离线演示不支持语音');
    if (!navigator.mediaDevices?.getUserMedia || !window.MediaRecorder || !window.OfflineAudioContext) {
      return finish('请用支持录音的浏览器，通过 HTTPS 或 localhost 访问');
    }
    const session = {controller: new AbortController()};
    active = session;
    chatControls(true);
    input.readOnly = true;
    cancel.hidden = false;
    status.textContent = '正在请求麦克风权限…';
    try {
      const stream = await navigator.mediaDevices.getUserMedia({audio: true});
      if (active !== session) return stream.getTracks().forEach(track => track.stop());
      session.stream = stream;
      const recorder = session.recorder = new MediaRecorder(stream);
      const chunks = [];
      recorder.ondataavailable = event => chunks.push(event.data);
      recorder.onerror = () => { if (active === session) finish('录音失败，请检查麦克风'); };
      recorder.onstop = () => void recognize(session, chunks);
      recorder.start();
      session.started = performance.now();
      session.timer = setTimeout(stop, 30000);
      button.disabled = false;
      button.textContent = input.value.trim() ? '停止并追加' : '停止并发送';
      button.setAttribute('aria-pressed', 'true');
      status.textContent = '正在录音，最长 30 秒。停止后由 DeepSeek 转写。';
      button.focus();
    } catch (error) {
      if (active === session) finish(error.name === 'NotAllowedError'
        ? '请在浏览器设置中允许使用麦克风' : '无法录音，请检查麦克风或改用文字');
    }
  });

  function abort() {
    if (active) finish('已取消语音输入');
  }
  cancel.addEventListener('click', () => { abort(); button.focus(); });
  document.addEventListener('keydown', event => { if (event.key === 'Escape') abort(); });
  document.addEventListener('visibilitychange', () => { if (document.hidden) abort(); });
  window.addEventListener('pagehide', abort);
  return abort;
}
