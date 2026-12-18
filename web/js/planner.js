(function () {
  'use strict';

  const byId = id => document.getElementById(id);
  const element = (tag, className, text) => {
    const node = document.createElement(tag);
    if (className) node.className = className;
    if (text) node.textContent = text;
    return node;
  };
  const settings = byId('settings');
  const messages = byId('messages');
  const clarifications = byId('clarifications');
  const exampleData = fetch(new URL('data/example-journey.json', location.href))
    .then(response => response.ok ? response.json() : null).catch(() => null);
  const themeStorageKey = 'zhixing.web.theme.v1';

  function applyTheme(next, persist = false) {
    const theme = next === 'dark' ? 'dark' : 'light';
    document.documentElement.dataset.theme = theme;
    const toggle = byId('theme-toggle');
    if (toggle) {
      toggle.setAttribute('aria-pressed', String(theme === 'dark'));
      toggle.setAttribute('aria-label', theme === 'dark' ? '切换到浅色模式' : '切换到深色模式');
    }
    const label = byId('theme-label');
    if (label) label.textContent = theme === 'dark' ? '浅色' : '深色';
    if (persist) {
      try { localStorage.setItem(themeStorageKey, theme); } catch {}
    }
    return theme;
  }

  let initialTheme = 'light';
  try {
    const savedTheme = localStorage.getItem(themeStorageKey);
    if (savedTheme === 'dark' || savedTheme === 'light') initialTheme = savedTheme;
  } catch {}
  applyTheme(initialTheme, false);

  const accessKey = 'zhixing.web.color-access.v1';
  const accessToggle = byId('color-access');
  try { accessToggle.checked = localStorage.getItem(accessKey) === '1'; } catch {}
  const root = document.documentElement;
  root.toggleAttribute('data-color-access', accessToggle.checked);
  accessToggle.addEventListener('change', () => {
    root.toggleAttribute('data-color-access', accessToggle.checked);
    routeMap.refreshColors();
    try { localStorage.setItem(accessKey, accessToggle.checked ? '1' : '0'); } catch {
      byId('access-help').textContent = '本次已生效，浏览器无法保存偏好。步行用虚线，乘车用实线。';
    }
  });

  const routeMap = new window.RouteMap(byId('route-map'), byId('map-status'));
  if (typeof routeMap.setTheme === 'function') routeMap.setTheme(initialTheme);

  function renderMapEngineStatus(info) {
    const badge = byId('map-engine-status');
    const defaultBtn = byId('use-default-map');
    const libreBtn = byId('use-maplibre');
    const offlineBtn = byId('use-offline-map');
    if (badge) {
      badge.textContent = info.active === 'amap'
        ? '高德 2.0 · 服务端配置'
        : info.active === 'maplibre' ? 'OpenFreeMap 在线矢量底图' : '校内离线矢量底图';
    }
    if (defaultBtn && libreBtn && offlineBtn) {
      defaultBtn.setAttribute('aria-pressed', String(info.mode === 'default'));
      libreBtn.setAttribute('aria-pressed', String(info.mode === 'maplibre'));
      offlineBtn.setAttribute('aria-pressed', String(info.mode === 'offline'));
    }
  }

  if (typeof routeMap.onEngineChange === 'function') {
    routeMap.onEngineChange(renderMapEngineStatus);
  }

  for (const [id, mode] of [['use-default-map', 'default'], ['use-maplibre', 'maplibre'], ['use-offline-map', 'offline']]) {
    byId(id).addEventListener('click', async () => {
      const fb = byId('map-config-feedback');
      feedback(fb, '正在切换底图…');
      const info = await routeMap.configureMap(mode);
      if (!info) return;
      const fellBack = info.active === 'canvas' && mode !== 'offline';
      feedback(fb, fellBack ? '在线底图暂不可用，已切换到校内离线底图' : '底图已切换');
    });
  }

  const themeToggle = byId('theme-toggle');
  if (themeToggle) {
    themeToggle.addEventListener('click', () => {
      const next = document.documentElement.dataset.theme === 'dark' ? 'light' : 'dark';
      applyTheme(next, true);
      if (typeof routeMap.setTheme === 'function') routeMap.setTheme(next);
    });
  }

  function setDrawerCollapsed(collapsed) {
    if (collapsed) cancelVoice();
    document.body.classList.toggle('drawer-collapsed', collapsed);
    byId('inspector-panel').inert = collapsed;
    const btn = byId('drawer-toggle');
    if (btn) btn.setAttribute('aria-expanded', String(!collapsed));
    const label = byId('drawer-label');
    if (label) label.textContent = collapsed ? '展开' : '收起';
    setTimeout(() => routeMap.fit(), 290);
  }

  window.matchMedia('(max-width: 860px)').addEventListener('change', event => {
    if (event.matches) setDrawerCollapsed(false);
  });
  const drawerToggle = byId('drawer-toggle');
  if (drawerToggle) {
    drawerToggle.addEventListener('click', () => {
      setDrawerCollapsed(!document.body.classList.contains('drawer-collapsed'));
    });
  }
  const chatSessionKey = 'zhixing.web.conversation.v1';
  const defaultMapSection = 'campus';
  const views = {form: {}, chat: {}, meeting: {}};
  const labels = {CAMPUS_WALK: '校内步行', WALK: '步行', BUS: '公交', METRO: '地铁',
    SUBWAY: '地铁', RAILWAY: '铁路', TAXI: '打车', TAXI_WAIT: '等车'};
  const formatDeparture = new Intl.DateTimeFormat('sv-SE', {timeZone: 'Asia/Shanghai',
    year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hourCycle: 'h23'});
  const formatArrival = new Intl.DateTimeFormat('zh-CN', {timeZone: 'Asia/Shanghai',
    month: 'long', day: 'numeric', hour: '2-digit', minute: '2-digit', hourCycle: 'h23'});
  let mode = 'form';
  let arriveByMode = false;
  let paretoMode = false;
  let assistantView = 'chat';
  let serviceToken = null;
  let serviceInfo = null;
  let personalMode = false;
  let defaultAvailability = null;
  let availabilityUnreachable = false;
  let availabilityRequest = 0;
  let settingsBusy = false;
  let formBusy = false;
  let gateRequest;
  let chatBusy = false;
  let conversation = null;
  let pending = null;

  class ApiError extends Error {
    constructor(message, {code, status, requestId, retryable} = {}) {
      super(message);
      Object.assign(this, {code, status, requestId, retryable});
    }
  }

  function feedback(node, text = '', failed = false) {
    node.textContent = text;
    node.dataset.error = String(failed);
  }

  function explain(error) {
    return error.requestId ? `${error.message}（编号 ${error.requestId}）` : error.message;
  }

  function status(text = '', failed = false, target = mode) {
    Object.assign(views[target], {status: text, failed});
    if (target === mode) feedback(byId('query-status'), text, failed);
  }

  function personalHeaders() {
    if (!personalMode) return {};
    if (!serviceToken || (serviceInfo?.expiresAt && Date.parse(serviceInfo.expiresAt) <= Date.now())) {
      expireService();
      throw new ApiError('个人 Key 已失效，请到「服务设置」重新验证', {code: 'SERVICE_CONFIG_EXPIRED'});
    }
    return {'X-Service-Token': serviceToken};
  }

  async function request(path, {method = 'GET', body, personal = false, headers = {}, signal} = {}) {
    const requestHeaders = {...(personal ? personalHeaders() : {}), ...headers};
    const multipart = body instanceof FormData;
    if (!multipart && body !== undefined) requestHeaders['Content-Type'] = 'application/json';
    let response;
    try {
      response = await fetch(path, {method, headers: requestHeaders, signal, cache: 'no-store',
        redirect: 'error', body: multipart ? body : JSON.stringify(body)});
    } catch (error) {
      if (error.name === 'AbortError') throw error;
      throw new ApiError('无法连接交大智行服务，请重试', {retryable: true});
    }
    if (response.status === 204) return null;
    const payload = await response.json().catch(() => null);
    if (!response.ok || !payload) {
      const error = new ApiError(payload?.message || `服务请求失败（HTTP ${response.status}）`,
        {status: response.status, code: payload?.code, requestId: payload?.requestId,
          retryable: payload?.retryable ?? response.status >= 500});
      if (error.code === 'SERVICE_CONFIG_EXPIRED') expireService();
      throw error;
    }
    return payload;
  }

  function renderServices() {
    byId('service-summary').textContent = !personalMode ? '默认服务' : !serviceInfo
      ? '个人配置待验证' : [serviceInfo.amapVerified && '高德已验证',
        serviceInfo.modelVerified && '模型已验证'].filter(Boolean).join(' · ') || '个人配置待验证';
    byId('settings-mode').textContent = personalMode ? '当前使用个人配置' : '当前使用默认服务';
    byId('amap-status').textContent = serviceInfo?.amapVerified ? '高德已验证' : '未验证';
    byId('model-status').textContent = serviceInfo?.modelVerified ? '模型已验证' : '未验证';
    byId('use-default').hidden = !personalMode;
    byId('remove-amap').hidden = !serviceInfo?.amapVerified;
    byId('remove-model').hidden = !serviceInfo?.modelVerified;
    renderOfflineNotice();
  }

  function renderOfflineNotice() {
    let reason = '';
    if (!navigator.onLine) {
      reason = '设备当前离线。';
    } else if (availabilityUnreachable) {
      reason = '暂时无法连接出行服务。';
    } else if (personalMode) {
      const current = serviceInfo && Date.parse(serviceInfo.expiresAt) > Date.now() ? serviceInfo : null;
      if (!current?.amapVerified) reason = '请先在设置中验证高德 Web 服务 Key。';
      else if (mode === 'chat' && !current.modelVerified) reason = '请先在设置中验证模型 API Key。';
    } else if (defaultAvailability?.demo) {
      reason = '当前使用离线演示服务。';
    } else if (defaultAvailability?.routingConfigured === false) {
      reason = '默认服务尚未配置高德 Web 服务 Key。';
    } else if (mode === 'chat' && defaultAvailability?.modelConfigured === false) {
      reason = '默认服务尚未配置模型 API Key。';
    }
    byId('offline-notice').hidden = !reason;
    byId('offline-reason').textContent = reason;
    byId('show-example').disabled = formBusy;
  }

  async function refreshAvailability() {
    const sequence = ++availabilityRequest;
    if (!navigator.onLine) {
      renderOfflineNotice();
      return;
    }
    let availability = null;
    let unreachable = false;
    try {
      const response = await fetch('/api/service-availability', {cache: 'no-store', signal: AbortSignal.timeout(4000)});
      if (response.ok) availability = await response.json().catch(() => null);
    } catch {
      unreachable = true;
    }
    if (sequence !== availabilityRequest) return;
    const previousDemo = defaultAvailability?.demo === true;
    defaultAvailability = availability;
    availabilityUnreachable = unreachable;
    renderOfflineNotice();
    if (previousDemo !== (availability?.demo === true)) refreshGates();
  }

  function expireService() {
    serviceToken = null;
    serviceInfo = null;
    renderServices();
  }

  function configHeaders() {
    return {'X-Service-Token': serviceToken};
  }

  async function configure(action) {
    if (settingsBusy) return;
    settingsBusy = true;
    const controls = [...settings.querySelectorAll('.dialog-body input, .dialog-body select, .dialog-body button')];
    controls.forEach(control => { control.disabled = true; });
    feedback(byId('config-feedback'), '正在联系服务…');
    try {
      const confirmation = await action();
      feedback(byId('config-feedback'), confirmation);
    } catch (error) {
      feedback(byId('config-feedback'), explain(error), true);
    } finally {
      settingsBusy = false;
      controls.forEach(control => { control.disabled = false; });
      renderServices();
    }
  }

  byId('open-settings').addEventListener('click', async () => {
    cancelVoice();
    settings.showModal();
    if (serviceInfo?.expiresAt && Date.parse(serviceInfo.expiresAt) <= Date.now()) expireService();
    if (defaultAvailability === null && !availabilityUnreachable) await refreshAvailability();
    const demo = defaultAvailability?.demo === true;
    byId('amap-config').hidden = demo;
    byId('model-config').hidden = demo;
    if (demo) {
      feedback(byId('config-feedback'), '离线演示使用固定数据。启用真实服务后可配置个人 Key。');
      return;
    }
    if (!byId('model').options.length) {
      void configure(async () => {
        const {models} = await request('/api/service-config/options');
        byId('model').replaceChildren(...models.map(name => new Option(name, name)));
        return '';
      });
    }
  });

  settings.addEventListener('close', () => {
    byId('amap-key').value = '';
    byId('model-key').value = '';
  });

  for (const service of ['amap', 'model']) {
    byId(`${service}-config`).addEventListener('submit', event => {
      event.preventDefault();
      const input = byId(`${service}-key`);
      const key = input.value.trim();
      input.value = '';
      void configure(async () => {
        if (!serviceToken) {
          const session = await request('/api/service-config/sessions', {method: 'POST'});
          serviceToken = session.ownerToken;
        }
        const body = service === 'amap' ? {key} : {key, model: byId('model').value};
        serviceInfo = await request(`/api/service-config/${service}`,
          {method: 'PUT', headers: configHeaders(), body});
        personalMode = true;
        return '验证成功，已启用个人配置';
      });
    });
    byId(`remove-${service}`).addEventListener('click', () => {
      void configure(async () => {
        serviceInfo = await request(`/api/service-config/${service}`,
          {method: 'DELETE', headers: configHeaders()});
        return '已撤销';
      });
    });
  }

  byId('use-default').addEventListener('click', () => {
    void configure(async () => {
      if (serviceToken) {
        try {
          await request('/api/service-config', {method: 'DELETE', headers: configHeaders()});
        } catch (error) {
          if (error.code !== 'SERVICE_CONFIG_EXPIRED') throw error;
        }
      }
      personalMode = false;
      expireService();
      return '已切换到默认服务';
    });
  });

  if (location.protocol !== 'https:') {
    feedback(byId('config-feedback'), '填写个人 Key 需要从 HTTPS 演示地址打开网页', true);
  }
  renderServices();
  window.addEventListener('offline', refreshAvailability);
  window.addEventListener('online', refreshAvailability);
  window.addEventListener('focus', refreshAvailability);
  void refreshAvailability();

  function placeButton(item) {
    const button = element('button', 'place-option');
    button.type = 'button';
    button.disabled = !item.routingReady;
    button.append(element('strong', '', item.name));
    const detail = [item.address, !item.routingReady && '暂未开放路线'].filter(Boolean);
    if (detail.length) button.append(element('small', 'unemphasized', detail.join(' · ')));
    return button;
  }

  function placePicker(id, scope, onChange) {
    const input = byId(id);
    const list = byId(`${id}-results`);
    const hint = byId(`${id}-feedback`);
    let current = null;
    let timer;
    let abort;
    input.setAttribute('aria-controls', list.id);
    function navigate(event) {
      if (event.isComposing || list.hidden) return;
      if (event.key === 'Escape') {
        event.preventDefault();
        input.focus();
        list.hidden = true;
        feedback(hint, '已收起候选，修改关键词可重新搜索');
        return;
      }
      if (!['ArrowDown', 'ArrowUp'].includes(event.key)) return;
      const choices = [input, ...list.querySelectorAll('button:enabled')];
      const index = choices.indexOf(event.target);
      if (index < 0) return;
      event.preventDefault();
      const direction = event.key === 'ArrowDown' ? 1 : -1;
      choices[(index + direction + choices.length) % choices.length].focus();
    }
    input.addEventListener('keydown', navigate);
    list.addEventListener('keydown', navigate);
    input.addEventListener('input', () => {
      current = null;
      onChange?.();
      search();
    });
    input.addEventListener('focus', () => {
      if (scope === 'CAMPUS' && !current && !input.value.trim() && list.hidden) search();
    });
    function search() {
      clearTimeout(timer);
      abort?.abort();
      list.replaceChildren();
      list.hidden = true;
      feedback(hint);
      const keyword = input.value.trim();
      if (!keyword && scope !== 'CAMPUS') return;
      const controller = new AbortController();
      abort = controller;
      timer = setTimeout(async () => {
        feedback(hint, '正在搜索…');
        try {
          const query = new URLSearchParams({keyword, scope});
          if (!keyword) query.set('routableOnly', 'true');
          const {items} = await request(`/api/places?${query}`,
            {personal: scope === 'CITY', signal: controller.signal});
          if (controller.signal.aborted) return;
          const demoCity = scope === 'CITY' && defaultAvailability?.demo;
          const choices = items.filter(item => item.routingReady && (!demoCity || ['C01', 'C02'].includes(item.id)));
          let message = '没有找到匹配的地点';
          if (choices.length) message = '点击选择，或用方向键选择后按回车确认';
          else if (demoCity) message = '演示模式请选择天府广场或春熙路';
          else if (items.length) message = scope === 'CAMPUS'
            ? '该地点暂未开放步行路线，清空后可查看其他起点' : '该地点暂不可选，请换一个地址';
          feedback(hint, message);
          for (const item of choices) {
            const button = placeButton(item);
            button.addEventListener('click', () => {
              current = item;
              input.value = item.name;
              list.hidden = true;
              feedback(hint, item.address || '已选定');
              onChange?.();
              input.focus();
            });
            const li = element('li');
            li.append(button);
            list.append(li);
          }
          list.hidden = choices.length === 0;
        } catch (error) {
          if (!controller.signal.aborted) feedback(hint, explain(error), true);
        }
      }, keyword ? 270 : 0);
    }
    return {selected: () => current, focus: () => input.focus()};
  }

  const origin = placePicker('origin', 'CAMPUS', () => refreshGates(true));
  const destination = placePicker('destination', 'CITY');
  const campusMeetingOrigin = placePicker('meeting-campus-origin', 'CAMPUS');
  const cityMeetingOrigin = placePicker('meeting-city-origin', 'CITY');
  const meetingDestination = placePicker('meeting-destination', 'CITY');

  function departureTime() {
    return byId('departure').value ? `${byId('departure').value}:00+08:00` : '';
  }

  async function refreshGates(reset = false) {
    gateRequest?.abort();
    const field = byId('exit-gate-field');
    const select = byId('exit-gate');
    const hint = byId('gate-feedback');
    const start = origin.selected();
    const departure = departureTime();
    if (reset || !start) {
      select.replaceChildren(new Option('自动选择最快校门', ''));
    }
    field.hidden = arriveByMode || paretoMode || defaultAvailability?.demo === true;
    select.disabled = field.hidden || !start || !departure;
    feedback(hint);
    if (select.disabled) return;
    const controller = new AbortController();
    gateRequest = controller;
    try {
      const params = new URLSearchParams({originId: start.id, departureTime: departure, atExit: 'true'});
      const {connectors} = await request(`/api/campus/connectors?${params}`, {signal: controller.signal});
      if (controller.signal.aborted) return;
      const chosen = select.value;
      const oldLabel = select.selectedOptions[0]?.dataset.name;
      const gates = new Map(connectors.map(gate => [gate.gateId, gate.gateName]));
      const options = [...gates].map(([id, name]) => {
        const option = new Option(name, id);
        option.dataset.name = name;
        return option;
      });
      // 出发时间改变时保留用户指定的校门，让用户确认是否改门。
      if (chosen && !gates.has(chosen)) {
        const unavailable = new Option(`${oldLabel || chosen}（当前不可用）`, chosen);
        unavailable.dataset.name = oldLabel || chosen;
        options.push(unavailable);
      }
      select.replaceChildren(new Option('自动选择最快校门', ''), ...options);
      select.value = chosen;
    } catch (error) {
      if (!controller.signal.aborted) feedback(hint, `暂时无法更新校门。 ${explain(error)}`, true);
    }
  }

  function nextDeparture() {
    const nextMinute = new Date(Math.ceil((Date.now() + 1000) / 60000) * 60000);
    const parts = Object.fromEntries(formatDeparture.formatToParts(nextMinute).map(part => [part.type, part.value]));
    return `${parts.year}-${parts.month}-${parts.day}T${parts.hour}:${parts.minute}`;
  }

  function setDepartureNow() {
    byId('departure').value = nextDeparture();
  }
  setDepartureNow();
  refreshGates();
  byId('departure').addEventListener('change', () => refreshGates());
  function clearOldRoute() {
    if (!views.form.journey) return;
    showJourney('form', null);
    status('出行条件已修改，请重新查询', false, 'form');
  }
  byId('route-form').addEventListener('input', clearOldRoute);
  byId('departure-now').addEventListener('click', () => {
    clearOldRoute();
    setDepartureNow();
    refreshGates();
  });

  const routeTimes = {departure: byId('departure').value, arrival: ''};
  document.querySelectorAll('input[name="time-mode"]').forEach(input => input.addEventListener('change', () => {
    routeTimes[arriveByMode ? 'arrival' : 'departure'] = byId('departure').value;
    arriveByMode = input.value === 'arrival';
    paretoMode = input.value === 'pareto';
    byId('pareto-hint').hidden = !paretoMode;
    byId('departure').value = routeTimes[arriveByMode ? 'arrival' : 'departure'];
    byId('route-time-label').textContent = arriveByMode ? '最迟到达时间' : '出发时间';
    byId('departure-now').hidden = arriveByMode;
    byId('route-time-hint').hidden = !arriveByMode;
    byId('arrival-preference').hidden = !arriveByMode && !paretoMode;
    byId('plan-button').textContent = arriveByMode ? '查询最晚出发' : '查询路线';
    void refreshGates();
    status('', false, 'form');
    showJourney('form', null);
  }));

  function beijingTime(value) {
    return value ? formatDeparture.format(new Date(value)) : '未提供';
  }


  function minutes(seconds) {
    return Number.isFinite(seconds) ? `约 ${Math.max(1, Math.round(seconds / 60))} 分钟` : '耗时未提供';
  }

  function distance(value) {
    return Number.isFinite(value) ? value >= 1000 ? `${(value / 1000).toFixed(1)} 公里`
      : `${Math.round(value)} 米` : '距离未提供';
  }

  function showJourney(target, journey) {
    Object.assign(views[target], {journey, meeting: null, selected: 0, section: defaultMapSection});
    if (target === mode) {
      renderJourney();
      if (journey?.plans?.length) {
        const opts = byId('route-options');
        if (opts && !opts.hidden) {
          requestAnimationFrame(() => opts.scrollIntoView({behavior: window.matchMedia('(prefers-reduced-motion: reduce)').matches ? 'instant' : 'smooth', block: 'nearest'}));
        }
      }
    }
  }

  function renderJourney() {
    const {journey, meeting, selected, section} = views[mode];
    if (meeting || mode === 'meeting') {
      renderMeeting();
      return;
    }
    const plans = (journey?.plans || []).map(item => item.route ? {...item.route, travelMode: item.mode} : item);
    const plan = plans[selected];
    byId('results-heading').textContent = '路线方案';
    byId('route-options').hidden = plans.length === 0;
    byId('itinerary').hidden = !plan;
    byId('map-sections').hidden = !plan;
    byId('meeting-route-sides').hidden = true;
    byId('provider').textContent = journey?.provider === 'AMAP' ? '高德地图'
      : journey?.provider === 'DEMO' ? '离线示例' : journey?.provider || '';
    byId('plan-list').replaceChildren(...plans.map((item, index) => {
      const button = element('button', 'plan-card');
      button.type = 'button';
      button.setAttribute('aria-pressed', String(index === selected));
      const title = journey.latestDeparture && index === 0 ? '最晚出发' : labels[item.travelMode] || `方案 ${index + 1}`;
      button.append(element('span', '', `${title} · ${item.gateExitPoint?.name || '校门待定'}`),
        element('strong', '', minutes(item.totalDurationSeconds)));
      if (item.travelMode) {
        button.append(element('span', '', `全程 ${distance(item.totalDistanceMeters)}`));
        const wait = item.segments.find(step => step.mode === 'TAXI_WAIT');
        if (wait) button.append(element('span', '', `含预估等车 ${minutes(wait.durationSeconds)}`));
      } else {
        const transfer = item.transferCount == null ? '换乘未提供' : `换乘 ${item.transferCount} 次`;
        button.append(element('span', '', `步行 ${distance(item.totalWalkingMeters)} · ${transfer}`));
      }
      if (item.costYuan != null) button.append(element('span', '', `约 ${item.costYuan} 元`));
      if (journey.latestDeparture) {
        button.append(element('span', '', `出发 ${beijingTime(item.departureTime)} · 预计到达 ${beijingTime(item.arrivalTime)}`));
      }
      button.addEventListener('click', () => {
        views[mode].selected = index;
        renderJourney();
        byId('plan-list').children[index]?.focus({preventScroll: true});
      });
      return button;
    }));
    renderWarnings(journey?.warnings || []);
    document.querySelectorAll('[data-section]').forEach(button => {
      button.setAttribute('aria-pressed', String(button.dataset.section === section));
    });
    routeMap.setPlan(plan, section || defaultMapSection);
    renderSteps(plan);
  }

  function renderWarnings(warnings) {
    byId('route-warnings').hidden = warnings.length === 0;
    byId('route-warnings').replaceChildren(...warnings.map(warning => element('li', '', warning)));
  }

  function showMeeting(target, reply, goal) {
    const options = goal && (reply.campusPlan || reply.cityPlan) ? [{...reply, restaurant: goal}]
      : reply.restaurants || [];
    Object.assign(views[target], {journey: null, meeting: {options, warnings: reply.warnings || []},
      selected: 0, side: options[0]?.campusPlan ? 'campus' : 'city'});
    if (target === mode) renderJourney();
  }

  function meetingDuration(seconds) {
    if (!Number.isFinite(seconds)) return '耗时未提供';
    const wholeMinutes = Math.floor(seconds / 60);
    const remainder = seconds % 60;
    if (!wholeMinutes) return `${remainder} 秒`;
    return remainder ? `${wholeMinutes} 分 ${remainder} 秒` : `${wholeMinutes} 分钟`;
  }

  function meetingCard(item, index, view) {
    const button = element('button', 'plan-card meeting-card');
    button.type = 'button';
    button.setAttribute('aria-pressed', String(index === view.selected));
    button.append(element('strong', '', item.restaurant.name));
    if (item.restaurant.address) button.append(element('span', '', item.restaurant.address));
    for (const [label, plan] of [['校园出发', item.campusPlan], ['城市出发', item.cityPlan]]) {
      button.append(element('span', '', `${label} · ${plan ? meetingDuration(plan.totalDurationSeconds) : '暂无方案'}`));
    }
    if (Number.isFinite(item.durationDifferenceSeconds)) {
      button.append(element('span', 'meeting-gap', `耗时相差 ${meetingDuration(item.durationDifferenceSeconds)}`));
    }
    const arrival = Math.max(Date.parse(item.campusPlan?.arrivalTime), Date.parse(item.cityPlan?.arrivalTime));
    if (Number.isFinite(arrival)) {
      button.append(element('span', '', `预计 ${formatArrival.format(arrival)} 到齐`));
    }
    if (Number.isFinite(item.distanceDifferenceMeters)) {
      button.append(element('span', '', `里程相差 ${distance(item.distanceDifferenceMeters)}`));
    }
    button.addEventListener('click', () => {
      view.selected = index;
      renderJourney();
      byId('plan-list').children[index]?.focus();
    });
    return button;
  }

  function renderMeeting() {
    const view = views[mode];
    const {options = [], warnings = []} = view.meeting || {};
    const item = options[view.selected];
    if (item && !item[`${view.side}Plan`]) view.side = item.campusPlan ? 'campus' : 'city';
    const plan = item?.[`${view.side}Plan`];
    byId('results-heading').textContent = '会合方案';
    byId('provider').textContent = view.meeting ? '高德地铁与步行' : '';
    byId('route-options').hidden = options.length === 0 && warnings.length === 0;
    byId('plan-list').replaceChildren(...options.map((item, index) => meetingCard(item, index, view)));
    renderWarnings(warnings);
    byId('map-sections').hidden = true;
    byId('meeting-route-sides').hidden = !item;
    document.querySelectorAll('[data-meeting-side]').forEach(button => {
      const side = button.dataset.meetingSide;
      button.disabled = !item?.[`${side}Plan`];
      button.setAttribute('aria-pressed', String(Boolean(plan) && side === view.side));
    });
    byId('itinerary').hidden = !plan;
    routeMap.setPlan(plan, plan ? 'all' : defaultMapSection);
    renderSteps(plan);
  }

  byId('copy-trip').addEventListener('click', async () => {
    const steps = byId('route-steps');
    const note = byId('copy-feedback');
    const text = [steps.dataset.summary, steps.innerText].join('\n');
    try {
      await navigator.clipboard.writeText(text);
      feedback(note, '已复制当前方案的行程分段');
    } catch {
      window.getSelection()?.selectAllChildren(steps);
      feedback(note, '无法访问剪贴板，请手动复制已选分段', true);
    }
  });

  function renderSteps(plan) {
    const target = byId('route-steps');
    target.replaceChildren();
    feedback(byId('copy-feedback'));
    if (!plan) return;
    target.dataset.summary = [
      '交大智行 · ' + byId('provider').textContent,
      [plan.gateExitPoint?.name, plan.destinationPoint?.name].filter(Boolean).join(' → '),
      beijingTime(plan.departureTime) + ' 出发 · 全程 ' + minutes(plan.totalDurationSeconds)
    ].filter(Boolean).join('\n');
    const ordered = [...plan.segments].sort((a, b) => a.sequence - b.sequence);
    const campus = ordered.filter(step => step.mode === 'CAMPUS_WALK');
    const city = ordered.filter(step => step.mode !== 'CAMPUS_WALK');
    const legs = [];
    const startsOnCampus = campus.length > 0 || Boolean(plan.gateExitPoint);
    if (startsOnCampus) legs.push(['校内到校门', campus]);
    legs.push([`${startsOnCampus ? '校门' : '起点'}到${plan.destinationPoint?.name || '目的地'}`, city]);
    for (const [title, group] of legs) {
      const list = element('ol');
      for (const step of group) {
        const description = step.description || step.lineName || labels[step.mode] || '行程分段';
        const item = element('li', '', description);
        const stops = step.boardingStation && step.alightingStation
          ? `${step.boardingStation} → ${step.alightingStation}` : null;
        const details = [stops && !description.includes(stops) && stops,
          Number.isFinite(step.durationSeconds) && minutes(step.durationSeconds),
          Number.isFinite(step.distanceMeters) && distance(step.distanceMeters)].filter(Boolean);
        if (details.length) item.append(element('small', '', details.join(' · ')));
        list.append(item);
      }
      const leg = element('section', 'leg');
      leg.append(element('h3', '', title));
      leg.append(group.length ? list : element('p', 'unemphasized', '暂无分段信息'));
      target.append(leg);
    }
  }

  document.querySelectorAll('[data-section]').forEach(button => button.addEventListener('click', () => {
    views[mode].section = button.dataset.section;
    renderJourney();
  }));
  document.querySelectorAll('[data-meeting-side]').forEach(button => button.addEventListener('click', () => {
    views[mode].side = button.dataset.meetingSide;
    renderJourney();
  }));
  byId('zoom-in').addEventListener('click', () => routeMap.zoom(0.65));
  byId('zoom-out').addEventListener('click', () => routeMap.zoom(-0.65));
  byId('fit-map').addEventListener('click', () => routeMap.fit());

  function selectLatestPlans(plans, preference) {
    const metrics = plan => [-Date.parse(plan.departureTime), plan.totalDurationSeconds,
      plan.costYuan, plan.totalWalkingMeters, plan.transferCount]
      .map(value => Number.isFinite(value) ? value : Infinity);
    const unique = new Map();
    for (const plan of plans) {
      const values = metrics(plan);
      const key = values.join('|');
      if (!unique.has(key)) unique.set(key, {plan, values});
    }
    const candidates = [...unique.values()];
    const front = candidates.filter(({values}) => !candidates.some(other =>
      other.values.every((value, index) => value <= values[index])
      && other.values.some((value, index) => value < values[index])));
    const order = preference === 'LESS_WALKING' ? [3, 4, 1, 2]
      : preference === 'FEWER_TRANSFERS' ? [4, 3, 1, 2] : [1, 4, 3, 2];
    const compare = (a, b, dimensions) => {
      for (const index of dimensions) {
        if (a.values[index] < b.values[index]) return -1;
        if (a.values[index] > b.values[index]) return 1;
      }
      return 0;
    };
    if (!front.length) return [];
    const latestFirst = [...front].sort((a, b) => compare(a, b, [0, ...order]));
    const selected = [latestFirst[0]];
    front.sort((a, b) => compare(a, b, [...order, 0]));
    // Require a meaningful difference in at least one displayed route metric.
    const thresholds = [Infinity, 120, 0.5, 150, 1];
    for (const candidate of front) {
      if (selected.length === 3) break;
      if (selected.every(existing => candidate.values.some((value, index) =>
        Number.isFinite(value) && Number.isFinite(existing.values[index])
        && Math.abs(value - existing.values[index]) >= thresholds[index]))) {
        selected.push(candidate);
      }
    }
    return selected.map(item => item.plan);
  }

  async function estimateSearchStart({originId, destinationId, preference, arriveBy}) {
    const minute = 60_000;
    const deadline = Date.parse(arriveBy);
    const probeTime = Math.ceil((Date.now() + 1000) / minute) * minute;
    if (probeTime >= deadline) return null;

    const probe = await request('/api/journeys', {method: 'POST', personal: true, body: {
      originId, destinationId, preference, departureTime: new Date(probeTime).toISOString()
    }});
    const durations = probe.plans.map(plan => plan.totalDurationSeconds)
      .filter(seconds => Number.isFinite(seconds) && seconds > 0);
    if (!durations.length) return null;

    // Start up to ten minutes later than the estimate to allow for a faster connection.
    const estimatedDeparture = deadline - Math.min(...durations) * 1000;
    const estimate = estimatedDeparture + 10 * minute;
    const nextMinute = Math.ceil((Date.now() + 1000) / minute) * minute;
    return {
      estimatedDeparture,
      provider: probe.provider,
      searchFrom: new Date(Math.min(deadline, Math.max(nextMinute, estimate))).toISOString()
    };
  }

  byId('show-example').addEventListener('click', async () => {
    const example = await exampleData;
    if (formBusy) return;
    if (mode !== 'form') switchView('form');
    if (!example) {
      status('示例文件加载失败，请刷新页面后重试。', true, 'form');
      return;
    }
    void routeMap.configureMap('offline', {persist: false});
    showJourney('form', example);
    status('图书馆 → 天府广场 · 离线示例', false, 'form');
  });

  byId('route-form').addEventListener('submit', async event => {
    event.preventDefault();
    if (formBusy) return;
    const start = origin.selected();
    const end = destination.selected();
    if (!start || !end) {
      status(`请从候选中选定${start ? '城市终点' : '校园起点'}`, true, 'form');
      (start ? destination : origin).focus();
      return;
    }
    const body = {originId: start.id, destinationId: end.id,
      [arriveByMode ? 'arriveBy' : 'departureTime']: `${byId('departure').value}:00+08:00`,
      preference: document.querySelector('input[name="preference"]:checked').value};
    formBusy = true;
    renderOfflineNotice();
    byId('form-fields').disabled = true;
    status(arriveByMode ? '正在查询最晚出发时间…' : '正在查询路线…', false, 'form');
    showJourney('form', null);
    try {
      if (arriveByMode) {
        if (Date.parse(body.arriveBy) <= Date.now()) {
          status('最迟到达时间已过，请选择一个未来的时间。', true, 'form');
          return;
        }
        status('正在估算全程耗时…', false, 'form');
        let estimate;
        try {
          estimate = await estimateSearchStart(body);
        } catch {
          // The deadline search can still succeed if the preliminary query fails.
        }
        if (estimate) body.searchFrom = estimate.searchFrom;
        status('正在查询最晚出发时间…', false, 'form');
        const result = await request('/api/journeys/latest-departure', {method: 'POST', personal: true, body});
        const candidates = result.samples.flatMap(sample => sample.plans);
        const plans = selectLatestPlans(candidates, body.preference);
        const warnings = [...new Set(result.samples.flatMap(sample => sample.warnings))];
        const latest = result.latestFeasibleDeparture;
        const summary = latest
          ? `最晚出发 ${beijingTime(latest)}（北京时间）`
          : estimate && estimate.estimatedDeparture < Date.now()
            ? `预计需在 ${beijingTime(estimate.estimatedDeparture)} 前出发（北京时间）`
            : result.laterSamplesVerified
              ? '查询时段内暂无准时路线'
              : '部分时刻查询失败，暂无法确认准时路线';
        const coverage = !result.laterSamplesVerified && (latest || estimate?.estimatedDeparture < Date.now())
          ? '。部分时刻查询结果不完整'
          : '';
        const provider = defaultAvailability?.demo ? 'DEMO' : estimate?.provider;
        showJourney('form', {plans, warnings, provider, latestDeparture: true});
        const lastSample = result.samples.at(-1);
        const range = lastSample
          ? `。查询时段 ${beijingTime(lastSample.departureTime)} 至 ${beijingTime(result.samples[0].departureTime)}，间隔 ${result.stepMinutes} 分钟`
          : '';
        status(summary + coverage + range, false, 'form');
        return;
      }
      if (paretoMode) {
        const result = await request('/api/journeys', {method: 'POST', personal: true, body: {...body, ranking: 'PARETO'}});
        showJourney('form', result);
        status(result.plans.length ? 'Pareto 智能排序 · 公交地铁' : '暂无可用路线', false, 'form');
        return;
      }
      const journey = await queryRoutes({originId: start.id, destinationId: end.id,
        departureTime: departureTime(), gateId: byId('exit-gate').disabled ? null : byId('exit-gate').value || null});
      showJourney('form', journey);
      status(journey.status === 'NO_ROUTE' ? journey.warnings?.join('；') || '当前暂无可用路线' : '', false, 'form');
    } catch (error) {
      status(explain(error), true, 'form');
    } finally {
      formBusy = false;
      byId('form-fields').disabled = false;
      renderOfflineNotice();
    }
  });

  async function queryRoutes(body) {
    if (!defaultAvailability?.demo) {
      try {
        return await request('/api/journeys/by-mode', {method: 'POST', personal: true, body});
      } catch (error) {
        if (error.status !== 404 || error.code) throw error;
        if (body.gateId) throw new ApiError('离线演示使用默认校门，请改选自动');
      }
    }
    const {originId, destinationId, departureTime} = body;
    return request('/api/journeys', {method: 'POST', personal: true,
      body: {originId, destinationId, departureTime, preference: 'RECOMMENDED'}});
  }

  const meetingForm = byId('meeting-form');
  const meetingFields = byId('meeting-fields');
  const meetingGoalInput = byId('meeting-destination');
  const meetingCategory = byId('meeting-category');
  const meetingAction = () => meetingForm.querySelector('input[name="meeting-action"]:checked').value;

  meetingForm.addEventListener('input', () => {
    if (views.meeting.meeting || views.meeting.status) {
      showJourney('meeting', null);
      status('', false, 'meeting');
    }
  });
  meetingForm.addEventListener('change', event => {
    if (event.target.name !== 'meeting-action') return;
    const comparing = meetingAction() === 'compare';
    byId('meeting-category-field').hidden = comparing;
    meetingCategory.disabled = comparing;
    byId('meeting-destination-field').hidden = !comparing;
    meetingGoalInput.disabled = !comparing;
    meetingGoalInput.required = comparing;
    byId('meeting-submit').textContent = comparing ? '对比双方路线' : '推荐会合地点';
  });

  meetingForm.addEventListener('submit', async event => {
    event.preventDefault();
    if (meetingFields.disabled) return;
    if (defaultAvailability?.demo) {
      status('双人会合需要真实高德服务，离线演示可体验普通路线和多轮问路。', true, 'meeting');
      return;
    }
    const action = meetingAction();
    const campus = campusMeetingOrigin.selected();
    const city = cityMeetingOrigin.selected();
    const goal = action === 'compare' ? meetingDestination.selected() : null;
    if (!campus || !city || (action === 'compare' && !goal)) {
      const [picker, label] = !campus ? [campusMeetingOrigin, '校园起点']
        : !city ? [cityMeetingOrigin, '城市起点'] : [meetingDestination, '共同目的地'];
      status(`请从候选中选定${label}`, true, 'meeting');
      picker.focus();
      return;
    }

    const departure = byId('meeting-departure').value || nextDeparture();
    const body = {campusOriginId: campus.id, cityOriginId: city.id, departureTime: `${departure}:00+08:00`};
    if (goal) body.destinationId = goal.id;
    else body.category = meetingCategory.value;
    meetingFields.disabled = true;
    showJourney('meeting', null);
    status(goal ? '正在查询双方的地铁与步行路线…' : '正在搜索会合地点并比较双方耗时…', false, 'meeting');
    try {
      const reply = await request(`/api/decision-making/${action}`, {method: 'POST', personal: true, body});
      showMeeting('meeting', reply, goal);
      const message = ({
        BEST_EFFORT: '耗时差超过 10 分钟，已显示最接近的一处。',
        NO_CANDIDATES: '附近未找到此类会合地点。',
        NO_ROUTES: '未找到双方都可达的地铁与步行路线。',
        NO_ROUTE: '这个时段暂无可用的地铁与步行路线。',
        PARTIAL: '这个时段仅查到一方的路线。'
      })[reply.status];
      status(message, false, 'meeting');
    } catch (error) {
      status(explain(error), true, 'meeting');
    } finally {
      meetingFields.disabled = false;
    }
  });

  function rememberConversation() {
    try {
      if (conversation) sessionStorage.setItem(chatSessionKey, JSON.stringify(conversation));
      else sessionStorage.removeItem(chatSessionKey);
    } catch (error) {
      // Continue with the current tab if the browser disables session storage.
    }
  }

  function chatHeaders() {
    return {'X-Conversation-Token': conversation.ownerToken};
  }

  function chatPath() {
    return `/api/assistant/conversations/${encodeURIComponent(conversation.conversationId)}`;
  }

  function chatControls(busy) {
    chatBusy = busy;
    byId('new-chat').disabled = busy;
    byId('chat-send').disabled = busy;
    byId('chat-voice').disabled = busy;
    byId('chat-retry').hidden = busy || !pending;
    messages.querySelectorAll('button').forEach(button => { button.disabled = busy; });
    clarifications.querySelectorAll('button:not([data-unavailable])').forEach(button => { button.disabled = busy; });
  }

  function appendMessage(role, text, historicRequest) {
    const bubble = element('div', `message ${role === 'user' ? 'user' : 'assistant'}`, text);
    if (historicRequest) {
      const button = element('button', 'button text-button', '查看这次路线');
      button.type = 'button';
      button.addEventListener('click', () => void showHistory(historicRequest));
      bubble.append(button);
    }
    messages.append(bubble);
    messages.scrollTop = messages.scrollHeight;
  }

  async function showHistory(requestId) {
    if (chatBusy) return;
    chatControls(true);
    try {
      const journey = await request(`${chatPath()}/journeys/${encodeURIComponent(requestId)}`,
        {headers: chatHeaders()});
      showJourney('chat', journey);
      status('正在查看历史路线', false, 'chat');
    } catch (error) {
      status(explain(error), true, 'chat');
    } finally {
      chatControls(false);
    }
  }

  function renderChoices(items = []) {
    clarifications.replaceChildren();
    for (const item of items) {
      if (!item.confirmationId) continue;
      const heading = element('strong', '', ({
        ORIGIN: '请选择起点',
        MEETING_CAMPUS_ORIGIN: '请选择校园起点',
        MEETING_CITY_ORIGIN: '请选择城市起点'
      })[item.field] || '请选择终点');
      const list = element('ul', 'places');
      for (const candidate of item.candidates) {
        const button = placeButton(candidate);
        button.toggleAttribute('data-unavailable', !candidate.routingReady);
        button.addEventListener('click', () => {
          const confirmation = {confirmationId: item.confirmationId, placeId: candidate.id};
          void turn({confirmation}, `选择 ${candidate.name}`);
        });
        const li = element('li');
        li.append(button);
        list.append(li);
      }
      clarifications.append(heading, list);
    }
  }

  async function restoreConversation() {
    if (!conversation) return;
    try {
      const snapshot = await request(chatPath(), {headers: chatHeaders()});
      conversation.stateVersion = snapshot.stateVersion;
      rememberConversation();
      messages.replaceChildren();
      for (const message of snapshot.messages) {
        appendMessage(message.role, message.content, message.role === 'assistant' && message.journeyRequestId);
      }
      renderChoices(snapshot.clarifications);
      showAssistantResult(snapshot.latest);
    } catch (error) {
      if (error.status === 404) {
        conversation = null;
        rememberConversation();
        return;
      }
      throw error;
    }
  }

  function showAssistantResult(reply) {
    if (reply?.meeting) showMeeting('chat', reply.meeting);
    else showJourney('chat', reply?.journey || null);
  }

  function displayReply(reply, input, label, sessionActive) {
    renderChoices(sessionActive ? reply.clarifications : []);
    appendMessage('user', label);
    appendMessage('assistant', reply.answer, sessionActive && reply.journeyRequestId);
    if (input.message && byId('message').value.trim() === input.message) byId('message').value = '';
    showAssistantResult(reply);
    const note = sessionActive ? '' : '当前使用单轮查询。要补充或修改条件，请重新发送完整问题。';
    status(reply.error ? explain(reply.error) : note, Boolean(reply.error), 'chat');
  }

  function newRequestId() {
    if (typeof crypto.randomUUID === 'function') return crypto.randomUUID();
    const bytes = crypto.getRandomValues(new Uint8Array(16));
    bytes[6] = (bytes[6] & 0x0f) | 0x40;
    bytes[8] = (bytes[8] & 0x3f) | 0x80;
    const hex = Array.from(bytes, value => value.toString(16).padStart(2, '0')).join('');
    return [hex.slice(0, 8), hex.slice(8, 12), hex.slice(12, 16), hex.slice(16, 20), hex.slice(20)].join('-');
  }

  async function turn(input, label, retry = false) {
    if (chatBusy) return;
    chatControls(true);
    status('正在查询…', false, 'chat');
    showJourney('chat', null);
    try {
      if (!conversation) {
        try {
          conversation = await request('/api/assistant/conversations', {method: 'POST'});
        } catch (error) {
          if (error.code !== 'CONVERSATION_STORE_UNAVAILABLE' || !input.message) throw error;
          status('正在单轮查询…', false, 'chat');
          const reply = await request('/api/assistant/query', {method: 'POST', personal: true, body: input});
          displayReply(reply, input, label, false);
          return;
        }
        rememberConversation();
      }
      if (!retry) {
        pending = {body: {...input, conversationId: conversation.conversationId,
          stateVersion: conversation.stateVersion, clientRequestId: newRequestId()}, label};
      }
      const reply = await request('/api/assistant/query',
        {method: 'POST', personal: true, headers: chatHeaders(), body: pending.body});
      conversation.stateVersion = reply.stateVersion;
      rememberConversation();
      displayReply(reply, pending.body, pending.label, true);
      pending = null;
    } catch (error) {
      if (!error.retryable) pending = null;
      if (error.status === 409) {
        await restoreConversation().catch(() => {});
      }
      status(explain(error), true, 'chat');
    } finally {
      chatControls(false);
    }
  }

  const cancelVoice = setupVoiceInput({
    request, chatControls,
    unavailable: () => personalMode ? !serviceInfo?.modelVerified
      : defaultAvailability?.demo || defaultAvailability?.modelConfigured === false
  });

  byId('chat-form').addEventListener('submit', event => {
    event.preventDefault();
    if (chatBusy) return;
    byId('voice-status').textContent = '';
    const message = byId('message').value.trim();
    if (message) void turn({message}, message);
  });
  byId('chat-retry').addEventListener('click', () => {
    if (pending) void turn(null, null, true);
  });
  byId('new-chat').addEventListener('click', async () => {
    if (chatBusy) return;
    chatControls(true);
    try {
      if (conversation) await request(`${chatPath()}/close`, {method: 'POST', headers: chatHeaders()});
      conversation = null;
      pending = null;
      rememberConversation();
      messages.replaceChildren();
      renderChoices([]);
      showJourney('chat', null);
      status('', false, 'chat');
      byId('voice-status').textContent = '';
      byId('message').value = '';
      byId('message').focus();
    } catch (error) {
      status(explain(error), true, 'chat');
    } finally {
      chatControls(false);
    }
  });

  function switchView(next) {
    if (next !== 'chat') cancelVoice();
    if (document.body.classList.contains('drawer-collapsed')) setDrawerCollapsed(false);
    mode = next;
    document.querySelectorAll('[data-mode]').forEach(button => {
      button.setAttribute('aria-pressed', String(button.dataset.mode === (mode === 'form' ? 'form' : 'chat')));
    });
    document.querySelectorAll('[data-assistant-view]').forEach(button => {
      button.setAttribute('aria-pressed', String(button.dataset.assistantView === assistantView));
    });
    byId('route-form').hidden = mode !== 'form';
    byId('assistant-panel').hidden = mode === 'form';
    byId('chat-panel').hidden = mode !== 'chat';
    byId('meeting-form').hidden = mode !== 'meeting';
    feedback(byId('query-status'), views[mode].status, views[mode].failed);
    renderOfflineNotice();
    renderJourney();
  }

  document.querySelectorAll('[data-mode]').forEach(button => button.addEventListener('click', () => {
    switchView(button.dataset.mode === 'form' ? 'form' : assistantView);
  }));
  document.querySelectorAll('[data-assistant-view]').forEach(button => button.addEventListener('click', () => {
    assistantView = button.dataset.assistantView;
    switchView(assistantView);
  }));

  try {
    const saved = JSON.parse(sessionStorage.getItem(chatSessionKey) || 'null');
    if (saved?.conversationId && saved?.ownerToken) conversation = saved;
  } catch (error) {
    // A missing or invalid saved conversation starts a new one.
  }
  if (conversation) {
    chatControls(true);
    void restoreConversation().catch(error => status(explain(error), true, 'chat'))
      .finally(() => chatControls(false));
  }

})();
