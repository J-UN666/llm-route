import type { JourneyPlan, JourneyRequest, JourneyResponse } from '@/types/journey';
import { ApiRequestError, getServiceAvailability, requestJson, personalHeaders, planJourney, getBeijingNow, formatBeijingDateTime } from './api';

export function postPlan<T>(path: string, data: Record<string, unknown>): Promise<T> {
  return requestJson<T>({ path, data, method: 'POST', timeout: 90000, header: personalHeaders() });
}

export async function gatesFor(originId: string, departureTime: string) {
  const path = '/api/campus/connectors?atExit=true&originId=' + encodeURIComponent(originId)
    + '&departureTime=' + encodeURIComponent(departureTime);
  const { connectors } = await requestJson<{connectors: {gateId: string; gateName: string}[]}>({path, method:'GET'});
  return Array.from(new Map(connectors.map(g => [g.gateId, g.gateName])), ([id, name]) => ({id, name}));
}

interface Modes {
  requestId: string;
  provider: string;
  warnings: string[];
  plans: { mode: 'TAXI' | 'METRO' | 'WALK'; route: JourneyPlan }[];
}
interface Latest {
  requestId: string;
  latestFeasibleDeparture: string | null;
  laterSamplesVerified: boolean;
  stepMinutes: number;
  samples: { plans: JourneyPlan[]; warnings: string[] }[];
}

function result(requestId: string, provider: string, plans: JourneyPlan[], warnings: string[]): JourneyResponse {
  return {requestId, provider, plans, warnings, status: plans.length ? 'SUCCEEDED' : 'NO_ROUTE',
    queriedAt: plans[0]?.queriedAt ?? null, campusDataVersion: plans[0]?.campusDataVersion ?? ''};
}

export async function queryPlan(request: JourneyRequest): Promise<JourneyResponse> {
  const {originId, destinationId, departureTime, preference, gateId, kind} = request;
  if (kind === 'modes') {
    if ((await getServiceAvailability()).demo) {
      throw new ApiRequestError({code:'LIVE_REQUIRED', message:'多方式需要真实高德服务', retryable:false,
        serverMessage:'多方式需要真实高德服务，离线演示请选公交。'});
    }
    const reply = await postPlan<Modes>('/api/journeys/by-mode', {originId, destinationId, departureTime, gateId});
    const labels = {TAXI:'打车', METRO:'地铁', WALK:'步行'};
    return result(reply.requestId, reply.provider, reply.plans.map(({route, mode}) =>
      ({...route, label: labels[mode], planId: mode + '-' + route.planId})), reply.warnings);
  }
  if (kind !== 'latest') return planJourney(request);

  // 从预计出发时刻往后留十分钟，避免有限采样全部落在无法准时到达的时段。
  const deadline = Date.parse(departureTime);
  let searchFrom: string | undefined;
  let provider = '';
  try {
    const probe = await planJourney({originId, destinationId, preference, departureTime:getBeijingNow().iso});
    provider = probe.provider;
    const seconds = Math.min(...probe.plans.map(p => p.totalDurationSeconds || Infinity));
    if (Number.isFinite(seconds)) {
      const start = Math.max(Date.parse(getBeijingNow().iso), Math.floor((deadline - seconds * 1000) / 60000) * 60000 + 600000);
      searchFrom = new Date(Math.min(deadline, start)).toISOString();
    }
  } catch { /* 预估不可用时从截止时间开始采样。 */ }
  const reply = await postPlan<Latest>('/api/journeys/latest-departure',
    {originId, destinationId, preference, arriveBy:departureTime, searchFrom});
  const plans: JourneyPlan[] = [];
  const warnings = new Set<string>();
  if (!reply.laterSamplesVerified) warnings.add('部分时刻查询失败，最晚出发时间待确认。');
  for (const sample of reply.samples) {
    sample.warnings.forEach(w => warnings.add(w));
    const plan = sample.plans[0];
    if (plan && plans.length < 3) plans.push({...plan, planId: plans.length + '-' + plan.planId,
      label: formatBeijingDateTime(plan.departureTime).slice(-5) + ' 出发'});
  }
  if (!plans.length) warnings.add('采样时段内未找到准时到达的路线。');
  return result(reply.requestId, provider, plans, [...warnings]);
}
