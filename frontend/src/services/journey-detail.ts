/**
 * 路线详情纯函数：把后端 `JourneyPlan` 转为按 `sequence` 排列的分段视图模型。
 *
 * 约定：
 * - 只读取后端字段，不重算路线、距离或耗时；缺失值保持“未提供”，不用 0 冒充；
 * - 每段保留 mode、说明、站点/线路、已知距离与耗时；
 * - 几何缺失/坐标不足/坐标系不支持时仍返回完整文字详情，并标记“无轨迹”；
 * - 不引用 `uni`，便于离线断言。
 */

import type { JourneyPlan, JourneySegment } from '@/types/journey';
import {
  formatKnownMeters,
  formatKnownSeconds,
  segmentStyle,
  type SegmentCategory
} from './journey-segment-meta';
import { resolveSegmentTrace } from './journey-map';

export interface JourneyDetailSegment {
  sequence: number;
  mode: string;
  modeLabel: string;
  category: SegmentCategory;
  categoryLabel: string;
  color: string;
  description: string;
  lineText: string | null;
  stationText: string | null;
  distanceText: string;
  durationText: string;
  hasGeometry: boolean;
}

export interface JourneyDetailModel {
  planId: string | null;
  hasPlan: boolean;
  /** plan 为 null 时给页面的明确空态文案。 */
  emptyText: string;
  segments: JourneyDetailSegment[];
  missingGeometryCount: number;
  sequenceComplete: boolean;
}

const EMPTY_TEXT = '选定路线后可查看各段行程。';

function textOrNull(value: string | null | undefined): string | null {
  if (typeof value !== 'string') return null;
  const trimmed = value.trim();
  return trimmed.length > 0 ? trimmed : null;
}

function buildSegmentDescription(segment: JourneySegment, label: string): string {
  const description = textOrNull(segment.description);
  if (description) return description;
  const from = (segment.fromPoint && segment.fromPoint.name) || segment.boardingStation || '起点';
  const to = (segment.toPoint && segment.toPoint.name) || segment.alightingStation || '终点';
  return `${label}：${from} → ${to}`;
}

function buildLineText(segment: JourneySegment): string | null {
  const label = textOrNull(segment.lineName);
  const direction = textOrNull(segment.direction);
  if (!label) return null;
  return direction ? `线路 ${label} · ${direction}` : `线路 ${label}`;
}

function buildStationText(segment: JourneySegment): string | null {
  const boarding = textOrNull(segment.boardingStation) || null;
  const alighting = textOrNull(segment.alightingStation) || null;
  if (boarding && alighting) return `上车站 ${boarding} → 下车站 ${alighting}`;
  if (boarding) return `上车站 ${boarding}`;
  if (alighting) return `下车站 ${alighting}`;
  return null;
}

function buildDetailSegment(segment: JourneySegment): JourneyDetailSegment {
  const style = segmentStyle(segment.mode);
  // 与地图共用同一套可绘制判定：坐标系不支持、几何缺失、点不足都统一为“无轨迹”，
  // 避免地图拒绝绘制而详情仍显示“有轨迹·地图按 GCJ-02 绘制”。
  const trace = resolveSegmentTrace(segment);
  return {
    sequence: segment.sequence,
    mode: segment.mode,
    modeLabel: style.modeLabel,
    category: style.category,
    categoryLabel: style.categoryLabel,
    color: style.color,
    description: buildSegmentDescription(segment, style.modeLabel),
    lineText: buildLineText(segment),
    stationText: buildStationText(segment),
    distanceText: formatKnownMeters(segment.distanceMeters),
    durationText: formatKnownSeconds(segment.durationSeconds),
    hasGeometry: trace.drawable
  };
}

/** 从方案构造详情模型；plan 为 null/undefined 时返回明确空态。 */
export function buildJourneyDetailModel(plan: JourneyPlan | null | undefined): JourneyDetailModel {
  if (!plan) {
    return {
      planId: null,
      hasPlan: false,
      emptyText: EMPTY_TEXT,
      segments: [],
      missingGeometryCount: 0,
      sequenceComplete: false
    };
  }

  const rawSegments = Array.isArray(plan.segments) ? plan.segments : [];
  const segments = [...rawSegments].sort((a, b) => a.sequence - b.sequence).map(buildDetailSegment);
  const sequenceComplete =
    segments.length > 0 && segments.every((segment, index) => segment.sequence === index + 1);

  return {
    planId: plan.planId || null,
    hasPlan: true,
    emptyText: '',
    segments,
    missingGeometryCount: segments.filter((segment) => segment.mode !== 'TAXI_WAIT' && !segment.hasGeometry).length,
    sequenceComplete
  };
}
