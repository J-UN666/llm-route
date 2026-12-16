/**
 * 行程地图纯函数：坐标转换、Canvas 投影、视野拟合、图层模型与绘制。
 *
 * 坐标口径：
 * - 后端按段保留源坐标系（校园段 WGS84、城市段 GCJ-02），这里不覆盖源标识；
 * - 地图内部统一用 GCJ-02 作为绘制坐标系：WGS84 段先 `wgs84ToGcj02`，
 *   GCJ-02 段原样使用，最后统一做 Web Mercator 投影并映射到画布像素；
 * - 未知坐标系：该段不绘制轨迹，只保留源坐标系标识与“无轨迹”原因。
 *
 * 本文件不引用 `uni`，便于离线断言；Canvas 由 Vue 组件传入 2D 上下文。
 */

import type { JourneyPlan, JourneyPoint, JourneySegment } from '@/types/journey';
import { boundary, roads, buildings } from '../../../web/data/campus.json';
import chengduBasemap from '../../../web/data/chengdu-basemap.json';
import {
  MAP_INTERNAL_COORDINATE_SYSTEM,
  segmentStyle,
  type SegmentCategory
} from './journey-segment-meta';

export { MAP_INTERNAL_COORDINATE_SYSTEM } from './journey-segment-meta';

export interface LonLat {
  longitude: number;
  latitude: number;
}

export type JourneyMapCoordinateSystem = 'WGS84' | 'GCJ-02' | 'unknown';

export interface JourneyMapDrawSegment {
  sequence: number;
  mode: string;
  modeLabel: string;
  category: SegmentCategory;
  color: string;
  dashed: boolean;
  lineWidth: number;
  /** 源几何的坐标系标识，原样保留（WGS84 / GCJ-02 / 未知）。 */
  sourceCoordinateSystem: string | null;
  /** 实际用于绘制的坐标系（统一为 GCJ-02）。 */
  drawCoordinateSystem: string;
  /** 已转换到内部绘制坐标系的点；不可绘制时为空数组。 */
  points: LonLat[];
  hasGeometry: boolean;
  sourcePointCount: number;
  /** 不可绘制时给详情/地图的“无轨迹”原因；可绘制时为 null。 */
  traceMissingReason: string | null;
}

export type JourneyMapMarkerRole = 'origin' | 'gate' | 'boarding' | 'alighting' | 'destination' | 'walk';
export type JourneyMapSection = 'campus' | 'city' | 'all';

export interface JourneyMapMarker {
  role: JourneyMapMarkerRole;
  /** 用于去重和测试的稳定键。 */
  key: string;
  label: string;
  sequence: number | null;
  color: string;
  sourceCoordinateSystem: string | null;
  points: LonLat;
}

export type JourneyMapState = 'empty' | 'noGeometry' | 'ready';

export interface JourneyMapModel {
  planId: string | null;
  hasPlan: boolean;
  state: JourneyMapState;
  segments: JourneyMapDrawSegment[];
  markers: JourneyMapMarker[];
  hasDrawableGeometry: boolean;
  drawableSegmentCount: number;
  missingGeometryCount: number;
  /** 缺坐标而未绘制的角色提示（起点/出校点/终点），供组件显示。 */
  missingMarkerNotes: string[];
  gateText: string;

  queriedAt: string | null;
  campusDataVersion: string | null;
  departureTime: string | null;
  arrivalTime: string | null;
}

export interface JourneyMapTransform {
  /** 缩放倍率（1 为默认适配视野，范围 0.45 ~ 6）。 */
  zoom?: number;
  /** 旋转角度（度，0 为正北朝上）。 */
  rotationDeg?: number;
  /** 屏幕 X 方向平移偏移（CSS 像素）。 */
  panX?: number;
  /** 屏幕 Y 方向平移偏移（CSS 像素）。 */
  panY?: number;
}

export interface JourneyMapViewport {
  width: number;
  height: number;
  padding: number;
  /** 每 1 个 Web Mercator 世界单位对应多少像素，用于测试与说明。 */
  scale: number;
  centerX: number;
  centerY: number;
  zoom: number;
  rotationDeg: number;
  project(longitude: number, latitude: number): [number, number];
  projectWorld(x: number, y: number): [number, number];
}

export interface JourneyMapDrawReport {
  state: JourneyMapState;
  segmentsDrawn: number;
  dashedSegments: number;
  markersDrawn: number;
  markersWithLabels: number;
  viewport: { width: number; height: number; scale: number } | null;
}

/* ------------------------------------------------------------------ */
/* WGS84 → GCJ-02（与 web/chengdu-map.js、后端 CoordinateConverter 同源） */
/* ------------------------------------------------------------------ */

const AXIS = 6378245.0;
const EE = 0.00669342162296594323;
const PI = Math.PI;

function transformLat(x: number, y: number): number {
  let ret = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * Math.sqrt(Math.abs(x));
  ret += ((20.0 * Math.sin(6.0 * x * PI) + 20.0 * Math.sin(2.0 * x * PI)) * 2.0) / 3.0;
  ret += ((20.0 * Math.sin(y * PI) + 40.0 * Math.sin((y / 3.0) * PI)) * 2.0) / 3.0;
  ret += ((160.0 * Math.sin((y / 12.0) * PI) + 320 * Math.sin((y * PI) / 30.0)) * 2.0) / 3.0;
  return ret;
}

function transformLng(x: number, y: number): number {
  let ret = 300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * Math.sqrt(Math.abs(x));
  ret += ((20.0 * Math.sin(6.0 * x * PI) + 20.0 * Math.sin(2.0 * x * PI)) * 2.0) / 3.0;
  ret += ((20.0 * Math.sin(x * PI) + 40.0 * Math.sin((x / 3.0) * PI)) * 2.0) / 3.0;
  ret += ((150.0 * Math.sin((x / 12.0) * PI) + 300.0 * Math.sin((x / 30.0) * PI)) * 2.0) / 3.0;
  return ret;
}

function outOfChina(longitude: number, latitude: number): boolean {
  return !(longitude > 73.66 && longitude < 135.05 && latitude > 3.86 && latitude < 53.55);
}

/**
 * WGS84 → GCJ-02。中国范围外按后端约定原值返回；
 * 调用方仍需通过 `coordinateSystemKind` 保留源坐标系标识。
 */
export function wgs84ToGcj02(longitude: number, latitude: number): [number, number] {
  if (!Number.isFinite(longitude) || !Number.isFinite(latitude)) {
    return [longitude, latitude];
  }
  if (outOfChina(longitude, latitude)) {
    return [longitude, latitude];
  }
  let dLat = transformLat(longitude - 105.0, latitude - 35.0);
  let dLng = transformLng(longitude - 105.0, latitude - 35.0);
  const radLat = (latitude / 180.0) * PI;
  let magic = Math.sin(radLat);
  magic = 1 - EE * magic * magic;
  const sqrtMagic = Math.sqrt(magic);
  dLat = (dLat * 180.0) / (((AXIS * (1 - EE)) / (magic * sqrtMagic)) * PI);
  dLng = (dLng * 180.0) / ((AXIS / sqrtMagic) * Math.cos(radLat) * PI);
  return [longitude + dLng, latitude + dLat];
}

/** 与后端一致的坐标系识别；未知标识不做猜测。 */
export function coordinateSystemKind(coordinateSystem: string | null | undefined): JourneyMapCoordinateSystem {
  const value = (coordinateSystem || '').trim().toUpperCase().replace(/\s+/g, '');
  if (value === 'WGS84' || value === 'WGS-84') return 'WGS84';
  if (value === 'GCJ-02' || value === 'GCJ02') return 'GCJ-02';
  return 'unknown';
}

function isValidCoordinate(longitude: number, latitude: number): boolean {
  return (
    Number.isFinite(longitude) &&
    Number.isFinite(latitude) &&
    longitude >= -180 &&
    longitude <= 180 &&
    latitude >= -90 &&
    latitude <= 90
  );
}

/** 把源坐标点转换到内部绘制坐标系；未知坐标系返回 null（不猜）。 */
export function toInternalPoint(
  longitude: number,
  latitude: number,
  coordinateSystem: string | null | undefined
): LonLat | null {
  if (!isValidCoordinate(longitude, latitude)) return null;
  const kind = coordinateSystemKind(coordinateSystem);
  if (kind === 'unknown') return null;
  if (kind === 'WGS84') {
    const [lng, lat] = wgs84ToGcj02(longitude, latitude);
    return isValidCoordinate(lng, lat) ? { longitude: lng, latitude: lat } : null;
  }
  return { longitude, latitude };
}

/* ------------------------------------------------------------------ */
/* 方案 → 地图模型                                                      */
/* ------------------------------------------------------------------ */

const MARKER_STYLES: Record<JourneyMapMarkerRole, { color: string; prefix: string }> = {
  origin: { color: '#1b5e20', prefix: '起点' },
  gate: { color: '#d84315', prefix: '出校点' },
  boarding: { color: '#1565c0', prefix: '上车站' },
  alighting: { color: '#00838f', prefix: '下车站' },
  walk: { color: '#a75d10', prefix: '步行接驳' },
  destination: { color: '#b71c1c', prefix: '终点' }
};

interface ParsedSourcePoint {
  longitude: number;
  latitude: number;
}

function parseGeometryCoordinates(segment: JourneySegment): { valid: ParsedSourcePoint[]; invalid: number } {
  const coordinates = segment.geometry ? segment.geometry.coordinates : null;
  if (!Array.isArray(coordinates)) {
    return { valid: [], invalid: 0 };
  }
  const valid: ParsedSourcePoint[] = [];
  let invalid = 0;
  for (const pair of coordinates) {
    if (!Array.isArray(pair) || pair.length < 2) {
      invalid += 1;
      continue;
    }
    const [longitude, latitude] = pair;
    if (typeof longitude !== 'number' || typeof latitude !== 'number' || !isValidCoordinate(longitude, latitude)) {
      invalid += 1;
      continue;
    }
    valid.push({ longitude, latitude });
  }
  return { valid, invalid };
}

function segmentSourceCoordinateSystem(segment: JourneySegment): string | null {
  return segment.geometry?.coordinateSystem || segment.coordinateSystem || null;
}

/** 分段轨迹可用性判定结果；详情与地图共用，避免同一段出现“有轨迹/无轨迹”不一致。 */
export type SegmentTraceState =
  | 'drawable'
  | 'missing-geometry'
  | 'invalid-coordinates'
  | 'unsupported-coordinate-system'
  | 'conversion-missing';

export interface SegmentTraceAvailability {
  state: SegmentTraceState;
  drawable: boolean;
  sourceCoordinateSystem: string | null;
  /** 源几何中的有效坐标点数（未转换）。 */
  sourcePointCount: number;
  /** 内部 GCJ-02 坐标系下可绘制的点数。 */
  internalPointCount: number;
  /** 转换到内部绘制坐标系后的点；不可绘制时为空数组。 */
  points: LonLat[];
  /** 不可绘制原因（不含“无轨迹：”前缀）；可绘制时为 null。 */
  reason: string | null;
}

/**
 * 判定一段轨迹能否按内部 GCJ-02 坐标系绘制。
 * 详情与地图都通过该函数得出结论：缺失几何、有效点不足、坐标系不支持、
 * 转换后可用点不足时统一为无轨迹，避免地图拒绝绘制而详情仍显示“有轨迹”。
 */
export function resolveSegmentTrace(segment: JourneySegment): SegmentTraceAvailability {
  const sourceCoordinateSystem = segmentSourceCoordinateSystem(segment);
  const parsed = parseGeometryCoordinates(segment);
  const sourcePointCount = parsed.valid.length;
  const base = {
    sourceCoordinateSystem,
    sourcePointCount,
    internalPointCount: 0
  };

  if (!segment.geometry || !Array.isArray(segment.geometry.coordinates)) {
    return { ...base, state: 'missing-geometry', drawable: false, points: [], reason: '接口未返回该段几何' };
  }
  if (sourcePointCount < 2) {
    return {
      ...base,
      state: 'invalid-coordinates',
      drawable: false,
      points: [],
      reason: sourcePointCount === 0 ? '几何没有有效坐标点' : `几何坐标不足（有效 ${sourcePointCount} 点）`
    };
  }
  if (coordinateSystemKind(sourceCoordinateSystem) === 'unknown') {
    return {
      ...base,
      state: 'unsupported-coordinate-system',
      drawable: false,
      points: [],
      reason: `坐标系 ${sourceCoordinateSystem || '未提供'} 暂不支持绘制`
    };
  }

  const points = parsed.valid
    .map((point) => toInternalPoint(point.longitude, point.latitude, sourceCoordinateSystem))
    .filter((point): point is LonLat => point !== null);
  if (points.length < 2) {
    return {
      ...base,
      state: 'conversion-missing',
      drawable: false,
      points: [],
      reason: '坐标转换后可用点不足 2 个'
    };
  }
  return {
    ...base,
    state: 'drawable',
    drawable: true,
    points,
    internalPointCount: points.length,
    reason: null
  };
}

function buildDrawSegment(segment: JourneySegment): JourneyMapDrawSegment {
  const style = segmentStyle(segment.mode);
  const trace = resolveSegmentTrace(segment);

  return {
    sequence: segment.sequence,
    mode: segment.mode,
    modeLabel: style.modeLabel,
    category: style.category,
    color: style.color,
    dashed: style.dashed,
    lineWidth: style.lineWidth,
    sourceCoordinateSystem: trace.sourceCoordinateSystem,
    drawCoordinateSystem: MAP_INTERNAL_COORDINATE_SYSTEM,
    points: trace.drawable ? trace.points : [],
    hasGeometry: trace.drawable,
    sourcePointCount: trace.sourcePointCount,
    traceMissingReason: trace.reason
  };
}

const MARKER_MISSING_NOTES: Array<{ role: JourneyMapMarkerRole; text: string }> = [
  { role: 'origin', text: '起点坐标未提供' },
  { role: 'gate', text: '出校点坐标未提供' },
  { role: 'destination', text: '终点坐标未提供' }
];

function buildMissingMarkerNotes(markers: JourneyMapMarker[], section: JourneyMapSection, hasGate: boolean): string[] {
  const roles = new Set(markers.map((marker) => marker.role));
  return MARKER_MISSING_NOTES.filter((item) =>
    !roles.has(item.role) && !(section === 'campus' && item.role === 'destination')
      && !(section === 'city' && item.role === 'origin')
      && (hasGate || item.role !== 'gate')
  ).map((item) => item.text);
}

function buildMarker(
  role: JourneyMapMarkerRole,
  label: string,
  sequence: number | null,
  point: JourneyPoint | null,
  sourceCoordinateSystem: string | null
): JourneyMapMarker | null {
  if (!point || typeof point.longitude !== 'number' || typeof point.latitude !== 'number') {
    return null;
  }
  const internal = toInternalPoint(
    point.longitude,
    point.latitude,
    point.coordinateSystem || sourceCoordinateSystem
  );
  if (!internal) return null;
  const style = MARKER_STYLES[role];
  const displayLabel = label.trim().length > 0 ? label.trim() : style.prefix;
  return {
    role,
    key: `${role}:${displayLabel}:${internal.longitude.toFixed(6)}:${internal.latitude.toFixed(6)}`,
    label: `${style.prefix}·${displayLabel}`,
    sequence,
    color: style.color,
    sourceCoordinateSystem: point.coordinateSystem || sourceCoordinateSystem,
    points: internal
  };
}

function pointFromGeometry(segment: JourneyMapDrawSegment, atStart: boolean): JourneyMapMarker['points'] | null {
  if (segment.points.length < 2) return null;
  return atStart ? segment.points[0] : segment.points[segment.points.length - 1];
}

function pushMarker(markers: JourneyMapMarker[], marker: JourneyMapMarker | null): void {
  if (!marker) return;
  // 同一站点的下车、换乘和无轨迹步行端点共用一个标记，保留分段明细。
  const locationKey = (item: JourneyMapMarker) => item.key.slice(item.key.indexOf(':') + 1);
  const index = markers.findIndex(existing => locationKey(existing) === locationKey(marker));
  if (index < 0) {
    markers.push(marker);
    return;
  }
  const previous = markers[index];
  if (previous.role === 'walk' || (previous.role === 'alighting' && marker.role === 'boarding')
      || (marker.role === 'destination' && previous.role !== 'origin' && previous.role !== 'gate')) {
    markers[index] = marker;
  } else if (previous.role !== marker.role && ['origin', 'gate', 'destination'].includes(marker.role)) {
    markers.push(marker);
  }
}

/** 从方案构造地图模型；plan 为 null 或 undefined 时返回明确空模型。 */
export function buildJourneyMapModel(
  plan: JourneyPlan | null | undefined, section: JourneyMapSection = 'all'
): JourneyMapModel {
  if (!plan) {
    return {
      planId: null,
      hasPlan: false,
      state: 'empty',
      segments: [],
      markers: [],
      hasDrawableGeometry: false,
      drawableSegmentCount: 0,
      missingGeometryCount: 0,
      missingMarkerNotes: [],
      gateText: '未提供',

      queriedAt: null,
      campusDataVersion: null,
      departureTime: null,
      arrivalTime: null
    };
  }

  const rawSegments = Array.isArray(plan.segments) ? [...plan.segments].sort((a, b) => a.sequence - b.sequence) : [];
  const segments = rawSegments.map(buildDrawSegment);
  const markers: JourneyMapMarker[] = [];

  const campusIndex = segments.findIndex((segment) => segment.category === 'campus');
  const campusSegment = rawSegments[campusIndex];
  const hasGate = Boolean(campusSegment || plan.gateId || plan.gateExitPoint);
  const originIndex = hasGate ? campusIndex : 0;
  const originSegment = rawSegments[originIndex];
  const originName = originSegment?.fromPoint?.name || (hasGate ? '校园起点' : '城市起点');
  const lastIndex = segments.length - 1;
  const lastSegment = segments[lastIndex]?.category !== 'campus' ? rawSegments[lastIndex] : null;

  // 优先使用起点所在分段提供的坐标或轨迹首点。
  let originMarker = buildMarker(
    'origin',
    originName,
    originSegment?.sequence ?? null,
    originSegment?.fromPoint ?? null,
    originSegment ? segmentSourceCoordinateSystem(originSegment) : null
  );
  const originTrace = segments[originIndex];
  if (!originMarker && originTrace) {
    const fallback = pointFromGeometry(originTrace, true);
    if (fallback) {
      originMarker = {
        role: 'origin',
        key: `origin:${originName}:${fallback.longitude.toFixed(6)}:${fallback.latitude.toFixed(6)}`,
        label: `起点·${originName}`,
        sequence: originSegment?.sequence ?? null,
        color: MARKER_STYLES.origin.color,
        sourceCoordinateSystem: originTrace.sourceCoordinateSystem,
        points: fallback
      };
    }
  }
  if (section !== 'city') pushMarker(markers, originMarker);

  // 出校点：plan.gateExitPoint；缺失时退回校园段 toPoint。
  const gatePoint = plan.gateExitPoint || campusSegment?.toPoint || null;
  const gateName = (plan.gateExitPoint && plan.gateExitPoint.name) || plan.gateId || '未提供';
  pushMarker(
    markers,
    buildMarker('gate', gateName, null, gatePoint, campusSegment ? segmentSourceCoordinateSystem(campusSegment) : null)
  );

  // 上下车站：只取实际乘车段；点名优先 segment 字段，坐标优先 fromPoint/toPoint。
  let previousRide = false;
  for (const [index, segment] of rawSegments.entries()) {
    if (section === 'campus') break;
    const drawSegment = segments[index];
    if (drawSegment.category === 'city-walk' && !drawSegment.hasGeometry) {
      for (const point of [segment.fromPoint, segment.toPoint]) {
        if (point) {
          pushMarker(markers, buildMarker('walk', point.name || '已知步行端点', segment.sequence,
            point, segmentSourceCoordinateSystem(segment)));
        }
      }
    }
    if (drawSegment.category !== 'ride') continue;
    const fromName =
      segment.boardingStation ||
      (segment.fromPoint && segment.fromPoint.name) ||
      (segment.lineName ? `${segment.lineName} 上车站` : '未提供');
    const toName =
      segment.alightingStation ||
      (segment.toPoint && segment.toPoint.name) ||
      (segment.lineName ? `${segment.lineName} 下车站` : '未提供');

    let boarding = buildMarker('boarding', fromName, segment.sequence, segment.fromPoint, segmentSourceCoordinateSystem(segment));
    let alighting = buildMarker('alighting', toName, segment.sequence, segment.toPoint, segmentSourceCoordinateSystem(segment));
    if (!boarding || !alighting) {
      const startPoint = pointFromGeometry(drawSegment, true);
      const endPoint = pointFromGeometry(drawSegment, false);
      if (!boarding && startPoint) {
        boarding = {
          role: 'boarding',
          key: `boarding:${fromName}:${startPoint.longitude.toFixed(6)}:${startPoint.latitude.toFixed(6)}`,
          label: `上车站·${fromName}`,
          sequence: segment.sequence,
          color: MARKER_STYLES.boarding.color,
          sourceCoordinateSystem: drawSegment.sourceCoordinateSystem,
          points: startPoint
        };
      }
      if (!alighting && endPoint) {
        alighting = {
          role: 'alighting',
          key: `alighting:${toName}:${endPoint.longitude.toFixed(6)}:${endPoint.latitude.toFixed(6)}`,
          label: `下车站·${toName}`,
          sequence: segment.sequence,
          color: MARKER_STYLES.alighting.color,
          sourceCoordinateSystem: drawSegment.sourceCoordinateSystem,
          points: endPoint
        };
      }
    }
    if (boarding && previousRide) {
      boarding.label = `换乘·${fromName}`;
    }
    pushMarker(markers, boarding);
    pushMarker(markers, alighting);
    previousRide = true;
  }

  const destinationPoint = plan.destinationPoint || lastSegment?.toPoint || null;
  const destinationMarker = buildMarker(
    'destination',
    destinationPoint?.name || '城市终点',
    lastSegment ? lastSegment.sequence : null,
    destinationPoint,
    lastSegment ? segmentSourceCoordinateSystem(lastSegment) : null
  );
  if (section !== 'campus') pushMarker(markers, destinationMarker);

  const visibleSegments = section === 'all' ? segments : segments.filter((segment) =>
    (segment.category === 'campus') === (section === 'campus')
  );
  const drawableSegmentCount = visibleSegments.filter((segment) => segment.hasGeometry).length;
  const missingGeometryCount = visibleSegments.length - drawableSegmentCount;
  const hasDrawableGeometry = drawableSegmentCount > 0;

  return {
    planId: plan.planId || null,
    hasPlan: true,
    state: hasDrawableGeometry ? 'ready' : 'noGeometry',
    segments: visibleSegments,
    markers,
    hasDrawableGeometry,
    drawableSegmentCount,
    missingGeometryCount,
    missingMarkerNotes: buildMissingMarkerNotes(markers, section, hasGate),
    gateText: gateName,

    queriedAt: plan.queriedAt || null,
    campusDataVersion: plan.campusDataVersion || null,
    departureTime: plan.departureTime || null,
    arrivalTime: plan.arrivalTime || null
  };
}

/* ------------------------------------------------------------------ */
/* 视野拟合与 Canvas 绘制                                               */
/* ------------------------------------------------------------------ */

const WORLD_METERS_AT_EQUATOR = 40075016.686;
/** 单点或极短线段时的最小视野（米）。 */
const MIN_VIEW_METERS = 120;

/** Web Mercator 世界坐标（[0,1] 区间）；纬度先钳制到墨卡托有效范围。 */
function projectToWorld(longitude: number, latitude: number): { x: number; y: number } {
  const clampedLat = Math.max(-85.05112878, Math.min(85.05112878, latitude));
  const x = (longitude + 180) / 360;
  const sin = Math.sin((clampedLat * PI) / 180);
  const y = 0.5 - Math.log((1 + sin) / (1 - sin)) / (4 * PI);
  return { x, y };
}

/**
 * 按方案全部可用点（轨迹 + 标记）拟合视野。
 * 画布宽高为 CSS 像素；返回的 `project` 直接给出画布像素坐标。
 */
export function fitJourneyMapViewport(
  model: JourneyMapModel,
  width: number,
  height: number,
  padding = 26,
  transform?: JourneyMapTransform
): JourneyMapViewport | null {
  if (!Number.isFinite(width) || !Number.isFinite(height) || width <= 0 || height <= 0) {
    return null;
  }
  const points: LonLat[] = [];
  for (const segment of model.segments) {
    points.push(...segment.points);
  }
  for (const marker of model.markers) {
    points.push(marker.points);
  }
  if (points.length === 0) return null;

  let minX = Infinity;
  let maxX = -Infinity;
  let minY = Infinity;
  let maxY = -Infinity;
  let minLat = Infinity;
  let maxLat = -Infinity;
  for (const point of points) {
    const world = projectToWorld(point.longitude, point.latitude);
    minX = Math.min(minX, world.x);
    maxX = Math.max(maxX, world.x);
    minY = Math.min(minY, world.y);
    maxY = Math.max(maxY, world.y);
    minLat = Math.min(minLat, point.latitude);
    maxLat = Math.max(maxLat, point.latitude);
  }
  if (!Number.isFinite(minX) || !Number.isFinite(minY)) return null;

  const centerLat = Number.isFinite(minLat + maxLat) ? (minLat + maxLat) / 2 : 30.66;
  const metersPerWorldUnit =
    WORLD_METERS_AT_EQUATOR * Math.max(0.1, Math.cos((Math.max(-80, Math.min(80, centerLat)) * PI) / 180));
  const minWorldSpan = MIN_VIEW_METERS / metersPerWorldUnit;

  const spanX = Math.max(maxX - minX, minWorldSpan);
  const spanY = Math.max(maxY - minY, minWorldSpan);
  const safePadding = Math.max(0, Math.min(padding, Math.min(width, height) / 4));
  const usableWidth = width - safePadding * 2;
  const usableHeight = height - safePadding * 2;
  const baseScale = Math.min(usableWidth / spanX, usableHeight / spanY);
  if (!Number.isFinite(baseScale) || baseScale <= 0) return null;

  const zoom = clamp(typeof transform?.zoom === 'number' && Number.isFinite(transform.zoom) ? transform.zoom : 1, 0.45, 6);
  const rotationDeg =
    typeof transform?.rotationDeg === 'number' && Number.isFinite(transform.rotationDeg)
      ? ((transform.rotationDeg % 360) + 360) % 360
      : 0;
  const panX = typeof transform?.panX === 'number' && Number.isFinite(transform.panX) ? transform.panX : 0;
  const panY = typeof transform?.panY === 'number' && Number.isFinite(transform.panY) ? transform.panY : 0;
  const scale = baseScale * zoom;
  const rad = (rotationDeg * PI) / 180;
  const cosA = Math.cos(rad);
  const sinA = Math.sin(rad);

  const centerX = (minX + maxX) / 2;
  const centerY = (minY + maxY) / 2;
  function projectWorld(x: number, y: number): [number, number] {
    const dx = (x - centerX) * scale;
    // Web Mercator 世界坐标和 Canvas 的 Y 轴均向南增大。
    const dy = (y - centerY) * scale;
    return [dx * cosA - dy * sinA + width / 2 + panX,
      dx * sinA + dy * cosA + height / 2 + panY];
  }

  return {
    width,
    height,
    padding: safePadding,
    scale,
    centerX,
    centerY,
    zoom,
    rotationDeg,
    projectWorld,
    project(longitude: number, latitude: number): [number, number] {
      const world = projectToWorld(longitude, latitude);
      return projectWorld(world.x, world.y);
    }
  };
}

function clamp(value: number, min: number, max: number): number {
  return Math.max(min, Math.min(max, value));
}

function campusPath(points: number[][]): [number, number][] {
  return points.map(([longitude, latitude]) => wgs84ToGcj02(longitude, latitude));
}

const offlineCampus = {
  boundary: boundary.map(campusPath),
  roads: roads.map(([points]) => campusPath(points as number[][])),
  buildings: buildings.map(({ r }) => campusPath(r))
};

function projectCityPoint(longitude: number, latitude: number) {
  return projectToWorld(...wgs84ToGcj02(longitude, latitude));
}

function projectCityLines(lines: number[][]) {
  const [originLongitude, originLatitude] = chengduBasemap.origin;
  const precision = chengduBasemap.precision;
  return lines.map((line) => {
    // 离线线段使用差分整数编码，缩小小程序包体。
    let longitude = originLongitude * precision;
    let latitude = originLatitude * precision;
    const points: Array<ReturnType<typeof projectCityPoint>> = [];
    for (let index = 0; index < line.length; index += 2) {
      longitude += line[index];
      latitude += line[index + 1];
      points.push(projectCityPoint(longitude / precision, latitude / precision));
    }
    return points;
  });
}

const offlineCity = {
  waterways: projectCityLines(chengduBasemap.waterways),
  roads: projectCityLines(chengduBasemap.roads),
  expressways: projectCityLines(chengduBasemap.expressways),
  labels: chengduBasemap.labels.map(([label, longitude, latitude, rank]) => ({
    label: String(label), rank: Number(rank), ...projectCityPoint(Number(longitude), Number(latitude))
  }))
};

function drawCityBasemap(ctx: CanvasRenderingContext2D, viewport: JourneyMapViewport, dark: boolean): void {
  function drawLines(lines: typeof offlineCity.roads, color: string, width: number): void {
    ctx.beginPath();
    for (const line of lines) {
      const first = line[0];
      ctx.moveTo(...viewport.projectWorld(first.x, first.y));
      for (let index = 1; index < line.length; index += 1) {
        const point = line[index];
        ctx.lineTo(...viewport.projectWorld(point.x, point.y));
      }
    }
    ctx.strokeStyle = color;
    ctx.lineWidth = width;
    ctx.stroke();
  }

  ctx.save();
  ctx.lineJoin = 'round';
  ctx.lineCap = 'round';
  drawLines(offlineCity.waterways, dark ? '#3d687d' : '#8ab8cf', 1.55);
  drawLines(offlineCity.roads, dark ? '#454d60' : '#c6c1b4', 1.05);
  drawLines(offlineCity.expressways, dark ? '#75624d' : '#ceac78', 1.5);

  const occupied = new Set<string>();
  ctx.textAlign = 'center';
  ctx.textBaseline = 'middle';
  for (const label of offlineCity.labels) {
    const [x, y] = viewport.projectWorld(label.x, label.y);
    if (x < 38 || x > viewport.width - 38 || y < 12 || y > viewport.height - 12) continue;
    const slot = `${Math.floor(x / 75)}:${Math.floor(y / 34)}`;
    if (occupied.has(slot)) continue;
    occupied.add(slot);
    ctx.font = label.rank <= 5 ? 'bold 12px sans-serif' : '10px sans-serif';
    ctx.strokeStyle = dark ? '#11161f' : '#f4f3ee';
    ctx.lineWidth = 2.8;
    ctx.fillStyle = dark ? '#b6bec9' : '#5a605e';
    ctx.strokeText(label.label, x, y);
    ctx.fillText(label.label, x, y);
  }
  ctx.restore();
}

function drawCampusBasemap(ctx: CanvasRenderingContext2D, viewport: JourneyMapViewport, dark: boolean): void {
  function trace(points: [number, number][], closed = false): void {
    const [first, ...rest] = points;
    ctx.moveTo(...viewport.project(...first));
    for (const point of rest) ctx.lineTo(...viewport.project(...point));
    if (closed) ctx.closePath();
  }

  ctx.save();
  ctx.lineJoin = 'round';
  ctx.lineCap = 'round';

  ctx.beginPath();
  for (const ring of offlineCampus.boundary) trace(ring, true);
  ctx.fillStyle = dark ? '#162923' : '#e2f0df';
  ctx.strokeStyle = dark ? '#2f5e4d' : '#96ba99';
  ctx.lineWidth = 1.2;
  ctx.fill();
  ctx.stroke();

  // Dual-pass cased campus roads for Apple Maps crispness in both light & dark modes
  ctx.beginPath();
  for (const road of offlineCampus.roads) trace(road);
  ctx.strokeStyle = dark ? '#0d121a' : '#d5d1c6';
  ctx.lineWidth = 3.2;
  ctx.stroke();

  ctx.beginPath();
  for (const road of offlineCampus.roads) trace(road);
  ctx.strokeStyle = dark ? '#344056' : '#ffffff';
  ctx.lineWidth = 1.8;
  ctx.stroke();

  ctx.beginPath();
  for (const ring of offlineCampus.buildings) trace(ring, true);
  ctx.fillStyle = dark ? '#242d3e' : '#eee9df';
  ctx.strokeStyle = dark ? '#3e4b64' : '#ccc3b4';
  ctx.lineWidth = 0.8;
  ctx.fill();
  ctx.stroke();
  ctx.restore();
}

function drawRoundedPill(
  ctx: CanvasRenderingContext2D,
  x: number,
  y: number,
  w: number,
  h: number,
  r: number
): void {
  const radius = Math.min(r, w / 2, h / 2);
  ctx.beginPath();
  ctx.moveTo(x + radius, y);
  ctx.arcTo(x + w, y, x + w, y + h, radius);
  ctx.arcTo(x + w, y + h, x, y + h, radius);
  ctx.arcTo(x, y + h, x, y, radius);
  ctx.arcTo(x, y, x + w, y, radius);
  ctx.closePath();
}

function drawCircleMarker(
  ctx: CanvasRenderingContext2D,
  x: number,
  y: number,
  color: string,
  label: string,
  labelAbove: boolean,
  labelSlot: number,
  viewWidth: number,
  viewHeight: number,
  dark = false,
  rotationDeg = 0
): { filled: boolean; labeled: boolean } {
  ctx.save();
  ctx.globalAlpha = 0.22;
  ctx.beginPath();
  ctx.arc(x, y, 10, 0, Math.PI * 2);
  ctx.fillStyle = color;
  ctx.fill();
  ctx.restore();

  ctx.save();
  ctx.beginPath();
  ctx.arc(x, y, 6.2, 0, Math.PI * 2);
  ctx.fillStyle = dark ? '#1c1f26' : '#ffffff';
  ctx.fill();
  ctx.beginPath();
  ctx.arc(x, y, 4.3, 0, Math.PI * 2);
  ctx.fillStyle = color;
  ctx.fill();
  ctx.lineWidth = 1.6;
  ctx.strokeStyle = '#ffffff';
  ctx.stroke();
  ctx.restore();

  const dir = labelAbove ? -1 : 1;
  const canvasWidth = viewWidth > 0 ? viewWidth : ctx.canvas ? ctx.canvas.width : 0;
  const canvasHeight = viewHeight > 0 ? viewHeight : ctx.canvas ? ctx.canvas.height : 0;
  const pillH = 20;
  const labelY = clamp(
    y + dir * (19 + labelSlot * 22),
    pillH / 2 + 4,
    canvasHeight > 0 ? canvasHeight - pillH / 2 - 4 : y + dir * 19
  );
  ctx.save();
  ctx.font = '600 10.5px -apple-system, BlinkMacSystemFont, "PingFang SC", sans-serif';
  ctx.textAlign = 'center';
  ctx.textBaseline = 'middle';
  const measured = typeof ctx.measureText === 'function' ? ctx.measureText(label).width : label.length * 10.5;
  const pillW = Math.min(measured + 16, canvasWidth > 0 ? canvasWidth - 12 : measured + 16);
  const halfWidth = pillW / 2;
  const compassReservedRight = labelY < 48 && Math.abs(rotationDeg % 360) > 0.5 ? 48 : 4;
  const maxLabelCenterX = canvasWidth - halfWidth - compassReservedRight;
  const labelX =
    canvasWidth > 0 && pillW + 8 <= canvasWidth
      ? clamp(x, halfWidth + 4, Math.max(halfWidth + 4, maxLabelCenterX))
      : canvasWidth > 0
        ? canvasWidth / 2
        : x;

  drawRoundedPill(ctx, labelX - halfWidth, labelY - pillH / 2, pillW, pillH, 10);
  ctx.fillStyle = dark ? 'rgba(28, 32, 42, 0.92)' : 'rgba(255, 255, 255, 0.94)';
  ctx.fill();
  ctx.lineWidth = 0.8;
  ctx.strokeStyle = dark ? 'rgba(255, 255, 255, 0.16)' : 'rgba(15, 23, 42, 0.10)';
  ctx.stroke();

  ctx.fillStyle = dark ? '#f5f5f7' : '#1d1d1f';
  ctx.fillText(label, labelX, labelY + 0.5);
  ctx.restore();
  return { filled: true, labeled: true };
}

/**
 * 在 2D 上下文绘制模型。`viewport` 为 null 时只铺背景并提示无可用坐标。
 * 上下文应已按 devicePixelRatio 做过 `scale(dpr, dpr)`，参数使用 CSS 像素。
 */
export function drawJourneyMap(
  ctx: CanvasRenderingContext2D,
  model: JourneyMapModel,
  viewport: JourneyMapViewport | null,
  theme: 'light' | 'dark' = 'light',
  section: JourneyMapSection = 'campus'
): JourneyMapDrawReport {
  const dark = theme === 'dark';
  const width = viewport ? viewport.width : ctx.canvas ? ctx.canvas.width : 0;
  const height = viewport ? viewport.height : ctx.canvas ? ctx.canvas.height : 0;
  ctx.clearRect(0, 0, width, height);
  ctx.fillStyle = dark ? '#11161f' : '#f4f3ee';
  ctx.fillRect(0, 0, width, height);

  // 网格为校区覆盖范围之外的路线提供背景。
  if (width > 0 && height > 0) {
    ctx.save();
    ctx.strokeStyle = dark ? 'rgba(148, 163, 184, 0.10)' : 'rgba(148, 144, 132, 0.14)';
    ctx.lineWidth = 1;
    const step = 32;
    ctx.beginPath();
    for (let gx = step; gx < width; gx += step) {
      ctx.moveTo(gx + 0.5, 0);
      ctx.lineTo(gx + 0.5, height);
    }
    for (let gy = step; gy < height; gy += step) {
      ctx.moveTo(0, gy + 0.5);
      ctx.lineTo(width, gy + 0.5);
    }
    ctx.stroke();
    ctx.restore();
  }

  if (!viewport) {
    ctx.save();
    ctx.fillStyle = dark ? '#98989d' : '#6e6e73';
    ctx.font = '13px -apple-system, sans-serif';
    ctx.textAlign = 'center';
    ctx.textBaseline = 'middle';
    ctx.fillText('没有可用的轨迹坐标', width / 2, height / 2);
    ctx.restore();
    return {
      state: model.state,
      segmentsDrawn: 0,
      dashedSegments: 0,
      markersDrawn: 0,
      markersWithLabels: 0,
      viewport: null
    };
  }

  if (section !== 'campus') drawCityBasemap(ctx, viewport, dark);
  if (section !== 'city') drawCampusBasemap(ctx, viewport, dark);

  let segmentsDrawn = 0;
  let dashedSegments = 0;
  for (const segment of model.segments) {
    if (!segment.hasGeometry || segment.points.length < 2) continue;
    const first = viewport.project(segment.points[0].longitude, segment.points[0].latitude);

    const tracePath = () => {
      ctx.beginPath();
      ctx.moveTo(first[0], first[1]);
      for (let index = 1; index < segment.points.length; index += 1) {
        const point = segment.points[index];
        const projected = viewport.project(point.longitude, point.latitude);
        ctx.lineTo(projected[0], projected[1]);
      }
    };

    // Soft Apple-style ambient route halo + crisp contrast casing
    ctx.save();
    tracePath();
    ctx.lineCap = 'round';
    ctx.lineJoin = 'round';
    if (segment.dashed && typeof ctx.setLineDash === 'function') {
      ctx.setLineDash([7, 6]);
    } else if (typeof ctx.setLineDash === 'function') {
      ctx.setLineDash([]);
    }
    ctx.lineWidth = segment.lineWidth + 3.4;
    ctx.strokeStyle = dark ? 'rgba(17, 20, 28, 0.88)' : 'rgba(255, 255, 255, 0.94)';
    ctx.stroke();
    ctx.restore();

    ctx.save();
    tracePath();
    if (segment.dashed && typeof ctx.setLineDash === 'function') {
      ctx.setLineDash([7, 6]);
      dashedSegments += 1;
    } else if (typeof ctx.setLineDash === 'function') {
      ctx.setLineDash([]);
    }
    ctx.lineWidth = segment.lineWidth + 0.6;
    ctx.lineCap = 'round';
    ctx.lineJoin = 'round';
    ctx.strokeStyle = segment.color;
    ctx.stroke();
    ctx.restore();
    segmentsDrawn += 1;
  }

  let markersDrawn = 0;
  let markersWithLabels = 0;
  const labelSlots = new Map<string, number>();
  for (const marker of model.markers) {
    const [x, y] = viewport.project(marker.points.longitude, marker.points.latitude);
    const above = marker.role === 'origin' || marker.role === 'boarding';
    const groupKey = `${above ? 'a' : 'b'}:${Math.round(x / 20)}:${Math.round(y / 20)}`;
    const slot = labelSlots.get(groupKey) || 0;
    labelSlots.set(groupKey, slot + 1);
    const result = drawCircleMarker(
      ctx,
      x,
      y,
      marker.color,
      marker.label,
      above,
      slot,
      viewport.width,
      viewport.height,
      dark,
      viewport.rotationDeg
    );
    if (result.filled) markersDrawn += 1;
    if (result.labeled) markersWithLabels += 1;
  }

  // Draw a crisp compass indicator in the top-right corner when rotated
  if (Math.abs(viewport.rotationDeg % 360) > 0.5 && width > 64 && height > 64) {
    const cx = width - 26;
    const cy = 26;
    const rad = (viewport.rotationDeg * PI) / 180;
    ctx.save();
    ctx.beginPath();
    ctx.arc(cx, cy, 16, 0, Math.PI * 2);
    ctx.fillStyle = dark ? 'rgba(28, 32, 42, 0.88)' : 'rgba(255, 255, 255, 0.92)';
    ctx.fill();
    ctx.lineWidth = 1;
    ctx.strokeStyle = dark ? 'rgba(255, 255, 255, 0.20)' : 'rgba(15, 23, 42, 0.12)';
    ctx.stroke();

    ctx.translate(cx, cy);
    ctx.rotate(rad);
    // North red needle
    ctx.beginPath();
    ctx.moveTo(0, -10);
    ctx.lineTo(4, 1);
    ctx.lineTo(-4, 1);
    ctx.closePath();
    ctx.fillStyle = '#ff3b30';
    ctx.fill();
    // South neutral needle
    ctx.beginPath();
    ctx.moveTo(0, 10);
    ctx.lineTo(4, -1);
    ctx.lineTo(-4, -1);
    ctx.closePath();
    ctx.fillStyle = dark ? '#8e8e93' : '#c7c7cc';
    ctx.fill();
    ctx.restore();
  }

  return {
    state: model.state,
    segmentsDrawn,
    dashedSegments,
    markersDrawn,
    markersWithLabels,
    viewport: { width: viewport.width, height: viewport.height, scale: viewport.scale }
  };
}
