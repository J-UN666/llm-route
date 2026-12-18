<template>
  <view
    class="journey-map"
    :class="{ accessible: colorAccess,  'journey-map-empty': !model.hasPlan, 'theme-dark': dark }"
    :data-plan-id="model.planId || ''"
    :data-canvas-state="model.state"
    :data-dpr="dpr"
    :data-canvas-css="canvasCssText"
    :data-canvas-buffer="canvasBufferText"
    :data-draw-segments="drawReport ? drawReport.segmentsDrawn : 0"
    :data-draw-markers="drawReport ? drawReport.markersDrawn : 0"
  >
    <view class="jm-head">
      <view class="jm-head-main">
        <text class="jm-title">方案地图</text>
      </view>
    </view>

    <!-- 空计划：失败/无方案时明确清空，不保留上一次方案的线条、站点或校门 -->
    <view v-if="!model.hasPlan" class="jm-empty">
      <text class="jm-empty-ico">▱</text>
      <text class="jm-empty-title">地图已清空</text>
      <text class="jm-empty-text">当前没有可显示的路线。</text>
      <text class="jm-empty-text">查询并选择方案后显示地图。</text>
    </view>

    <template v-else>
      <view v-if="hasCampusSegment" class="jm-sections">
        <button v-for="tab in sections" :key="tab.id" :class="{ 'jm-active': section === tab.id }"
          :aria-pressed="section === tab.id" @tap="section = tab.id">{{ tab.label }}</button>
      </view>
      <view v-if="showNative" class="jm-native-box">
        <map v-if="hasNativeDarkStyle" :id="mapId" :key="mapId + '-styled'" class="jm-map"
          :longitude="nativeCenter.longitude" :latitude="nativeCenter.latitude"
          :scale="scale" :min-scale="3" :max-scale="20"
          :rotate="nativeRotate" :skew="0"
          :subkey="TENCENT_MAP_SUBKEY" :layer-style="nativeLayerStyle"
          :polyline="polylines" :markers="nativeMarkers"
          :enable-scroll="true" :enable-zoom="true" :enable-rotate="true" :enable-overlooking="true"
          :show-scale="true" :show-location="false"
          @updated="mapRendered" @regionchange="onNativeRegionChange" @error="fallback('底图加载失败')" />
        <map v-else :id="mapId" :key="mapId" class="jm-map"
          :longitude="nativeCenter.longitude" :latitude="nativeCenter.latitude"
          :scale="scale" :min-scale="3" :max-scale="20"
          :rotate="nativeRotate" :skew="0"
          :polyline="polylines" :markers="nativeMarkers"
          :enable-scroll="true" :enable-zoom="true" :enable-rotate="true" :enable-overlooking="true"
          :show-scale="true" :show-location="false"
          @updated="mapRendered" @regionchange="onNativeRegionChange" @error="fallback('底图加载失败')" />
        <view class="jm-controls">
          <button aria-label="放大地图" @tap="zoomNative(1)">＋</button>
          <button aria-label="缩小地图" @tap="zoomNative(-1)">−</button>
          <button aria-label="逆时针旋转地图" @tap="rotateNative(-30)">⟲</button>
          <button aria-label="顺时针旋转地图" @tap="rotateNative(30)">⟳</button>
          <button v-if="displayRotate > 0" @tap="resetNorth">正北 {{ displayRotate }}°</button>
          <button @tap="recenterNative">回到本段</button>
          <button @tap="fallback('')">离线底图</button>
        </view>
      </view>
      <view v-show="!showNative" class="jm-offline-box">
        <view
          class="jm-canvas-wrap"
          @touchstart="onCanvasTouchStart"
          @touchmove="onCanvasTouchMove"
          @touchend="onCanvasTouchEnd"
          @touchcancel="onCanvasTouchEnd"
        >
          <canvas id="journey-map-canvas" type="2d" class="jm-canvas"></canvas>
          <view v-if="model.state === 'noGeometry'" class="jm-overlay-badge">
            <text class="jm-overlay-text">无轨迹 · 仅显示已知端点</text>
          </view>
          <view v-if="drawError" class="jm-overlay-error">
            <text class="jm-overlay-text">{{ drawError }}</text>
          </view>
        </view>
        <view class="jm-controls">
          <button aria-label="放大地图" @tap="zoomCanvas(1.35)">＋</button>
          <button aria-label="缩小地图" @tap="zoomCanvas(1 / 1.35)">−</button>
          <button aria-label="逆时针旋转地图" @tap="rotateCanvas(-30)">⟲</button>
          <button aria-label="顺时针旋转地图" @tap="rotateCanvas(30)">⟳</button>
          <button v-if="canvasRotateDisplay > 0" @tap="resetCanvasNorth">正北 {{ canvasRotateDisplay }}°</button>
          <button @tap="resetCanvasView">回到本段</button>
          <button v-if="canUseNative && online && fitPoints.length" @tap="openOnlineMap">
            腾讯底图
          </button>
        </view>
        <text class="jm-meta-line jm-canvas-caption">{{ canvasCaption }}</text>
      </view>

      <view class="jm-legend">
        <view v-for="item in legendItems" :key="item.categoryLabel" class="jm-legend-item">
          <view class="jm-legend-line" :style="legendLineStyle(item)"></view>
          <text class="jm-legend-label">{{ item.categoryLabel }}</text>
        </view>
      </view>

      <view class="jm-markers">
        <text class="jm-markers-label">途经点</text>
        <text class="jm-markers-text">{{ markerSummary }}</text>
      </view>

      <view class="jm-meta">
        <text class="jm-meta-line">查询时间 {{ queriedAtText }}</text>
        <text v-if="hasCampusSegment" class="jm-meta-line">出校点 {{ model.gateText }}</text>
        <text v-if="model.hasDrawableGeometry" class="jm-meta-line">
          轨迹 {{ model.drawableSegmentCount }}/{{ model.segments.length }} 段 · 标记 {{ model.markers.length }} 个
        </text>
        <text v-else class="jm-meta-line jm-meta-warn">
          当前视图无可用轨迹，显示已知点位。
        </text>
        <text v-if="model.missingGeometryCount > 0" class="jm-meta-line jm-meta-warn">
          {{ model.missingGeometryCount }} 段缺少轨迹，可继续查看分段说明。
        </text>
      </view>
    </template>
  </view>
</template>

<script setup lang="ts">
import { colorAccess, routeColor } from '@/services/color-access';
/** 绘制当前行程。WGS84 段转换为 GCJ-02 后统一投影；缺失轨迹仅展示已有部分。 */

import { computed, getCurrentInstance, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import type { JourneyPlan } from '@/types/journey';
import { formatBeijingDateTime } from '@/services/api';
import {
  drawJourneyMap,
  fitJourneyMapViewport,
  buildJourneyMapModel,
  type JourneyMapDrawReport,
  type JourneyMapSection,
  type LonLat
} from '@/services/journey-map';
import { segmentStyle } from '@/services/journey-segment-meta';

interface JourneyMapProps {
  /** 页面当前选中的方案；失败或无方案时为 null，此时清空图层。 */
  plan: JourneyPlan | null;
  /** 是否使用深色模式。 */
  dark?: boolean;
  offline?: boolean;
}

const props = withDefaults(defineProps<JourneyMapProps>(), {
  dark: false
});

const instance = getCurrentInstance();
const sections: Array<{ id: JourneyMapSection; label: string }> = [
  { id: 'campus', label: '① 校内到校门' },
  { id: 'city', label: '② 校门到目的地' },
  { id: 'all', label: '全程' }
];
const section = ref<JourneyMapSection>('campus');
const hasCampusSegment = computed(() => props.plan?.segments.some(segment => segment.mode === 'CAMPUS_WALK') ?? false);
const model = computed(() => {
  const result = buildJourneyMapModel(props.plan, section.value);
  if (!colorAccess.value) return result;
  for (const segment of result.segments) {
    segment.color = routeColor(segment.category, props.dark);
    segment.dashed = segment.category === 'campus' || segment.category === 'city-walk';
  }
  for (const marker of result.markers) {
    marker.color = routeColor(marker.role === 'origin' ? 'campus' :
      marker.role === 'destination' ? 'ride' : 'city-walk', props.dark);
  }
  return result;
});
let nativeAvailable = false;
let devtools = false;
let hasDevtoolsAppId = false;
// #ifdef MP-WEIXIN
nativeAvailable = true;
devtools = (uni.getDeviceInfo?.() || uni.getSystemInfoSync()).platform === 'devtools';
if (devtools) {
  try {
    const appId = uni.getAccountInfoSync?.().miniProgram.appId || '';
    hasDevtoolsAppId = /^wx[0-9a-f]{16}$/i.test(appId);
  } catch {
    // 游客模式无法读取正式 AppID。
  }
}
// #endif
const online = ref(true);
const fallbackReason = ref('');
const useOffline = ref(false);
const scale = ref(15);
const nativeRotate = ref(0);
const displayRotate = ref(0);
const revision = ref(0);
const mapId = computed(() => `journey-native-map-${revision.value}`);
let renderTimer: ReturnType<typeof setTimeout> | undefined;
let fittedMapId = '';
let liveCenter: LonLat | null = null;
let liveScale: number | null = null;
let liveRotate = 0;

const polylines = computed(() => model.value.segments.filter((segment) => segment.hasGeometry).map((segment) => ({
  points: segment.points, color: segment.color, width: segment.lineWidth, dottedLine: segment.dashed,
  ...(colorAccess.value ? { borderWidth: 2, borderColor: props.dark ? '#11141C' : '#FFFFFF' } : {})
})));

const fitPoints = computed<LonLat[]>(() => {
  const points = [...model.value.markers.map((marker) => marker.points),
    ...polylines.value.flatMap((line) => line.points)];
  if (points.length < 2) return points;
  let west = Infinity, south = Infinity, east = -Infinity, north = -Infinity;
  for (const point of points) {
    west = Math.min(west, point.longitude);
    east = Math.max(east, point.longitude);
    south = Math.min(south, point.latitude);
    north = Math.max(north, point.latitude);
  }
  const southwest = { longitude: west, latitude: south };
  return west === east && south === north ? [southwest] : [southwest, { longitude: east, latitude: north }];
});

const center = computed<LonLat>(() => {
  const a = fitPoints.value[0] || { longitude: 103.987, latitude: 30.766 };
  const b = fitPoints.value[1] || a;
  return { longitude: (a.longitude + b.longitude) / 2, latitude: (a.latitude + b.latitude) / 2 };
});

const nativeCenter = ref<LonLat>({ longitude: 103.987, latitude: 30.766 });

function estimateInitialScale(points: LonLat[]): number {
  if (points.length < 2) return 16;
  const lonSpan = Math.abs(points[1].longitude - points[0].longitude);
  const latSpan = Math.abs(points[1].latitude - points[0].latitude);
  const span = Math.max(lonSpan, latSpan);
  if (span <= 0.008) return 16;
  if (span <= 0.02) return 14;
  if (span <= 0.06) return 13;
  if (span <= 0.14) return 11;
  if (span <= 0.30) return 10;
  return 9;
}

const nativeMarkers = computed(() => {
  const grouped = new Map<string, typeof model.value.markers>();
  for (const marker of model.value.markers) {
    const { longitude, latitude } = marker.points;
    const position = `${longitude.toFixed(5)},${latitude.toFixed(5)}`;
    const previous = grouped.get(position) || [];
    grouped.set(position, [...previous, marker]);
  }
  return Array.from(grouped.values(), (group, id) => ({
    ...group[0].points, id: id + 1, iconPath: '/static/route-pin.png', width: 16, height: 16,
    anchor: { x: 0.5, y: 0.5 },
    callout: {
      content: group.map((marker) => marker.label).join('\n'),
      color: props.dark ? '#f5f5f7' : group[0].color,
      bgColor: props.dark ? '#1c1f26' : '#ffffff',
      borderRadius: 10, padding: 6, fontSize: 11,
      display: group.some((marker) => ['origin', 'gate', 'destination'].includes(marker.role)) ? 'ALWAYS' : 'BYCLICK'
    }
  }));
});

const TENCENT_MAP_SUBKEY = typeof import.meta.env.VITE_TENCENT_MAP_SUBKEY === 'string'
  ? import.meta.env.VITE_TENCENT_MAP_SUBKEY.trim()
  : '';
const TENCENT_LIGHT_STYLE = Number(import.meta.env.VITE_TENCENT_MAP_LIGHT_STYLE || 1) || 1;
const TENCENT_DARK_STYLE = Number(import.meta.env.VITE_TENCENT_MAP_DARK_STYLE || 0) || 0;
const hasNativeDarkStyle = Boolean(TENCENT_MAP_SUBKEY && TENCENT_DARK_STYLE > 0);

const nativeLayerStyle = computed(() => (props.dark ? TENCENT_DARK_STYLE : TENCENT_LIGHT_STYLE));

const preferNativeMap = ref(false);
// 模拟器默认保留随包底图，带正式 AppID 的项目可手动验证腾讯瓦片。
const canUseNative = computed(() => nativeAvailable && (!devtools || hasDevtoolsAppId) && !props.offline);
const preferCanvas = computed(() => devtools || (props.dark && !hasNativeDarkStyle && section.value === 'campus'));
const showNative = computed(
  () => canUseNative.value && online.value && !useOffline.value &&
    (!preferCanvas.value || preferNativeMap.value) && fitPoints.value.length > 0
);
const canvasCaption = computed(() => {
  const source = section.value === 'campus'
    ? '犀浦校区离线底图 · © OpenStreetMap 贡献者'
    : '成都主要道路与河流 · OpenFreeMap / © OpenMapTiles / © OpenStreetMap 贡献者';
  return fallbackReason.value ? `${fallbackReason.value} · ${source}` : source;
});

function clearRenderTimer(): void {
  clearTimeout(renderTimer);
  renderTimer = undefined;
}

function fitNativeBounds(): void {
  const points = fitPoints.value;
  if (!showNative.value || points.length === 0) return;
  const context = uni.createMapContext(mapId.value, instance?.proxy);
  if (points.length > 1) {
    context.includePoints({ points, padding: [76, 56, 48, 56] });
  } else {
    nativeCenter.value = { ...points[0] };
    scale.value = 16;
  }
}

let lastButtonTransformAt = 0;

function mapRendered(event: { target?: { id?: string } }): void {
  const id = mapId.value;
  if (event.target?.id && event.target.id !== id) return;
  clearRenderTimer();
  if (fittedMapId !== id) {
    fittedMapId = id;
    setTimeout(() => {
      if (showNative.value && mapId.value === id) fitNativeBounds();
    }, 120);
  }
}

function onNativeRegionChange(event: {
  type?: string;
  causedBy?: string;
  detail?: { rotate?: number; scale?: number; causedBy?: string };
}): void {
  if (event.type !== 'end') return;
  const id = mapId.value;
  const isRecentButton = Date.now() - lastButtonTransformAt < 900;
  const causedBy = event.causedBy || event.detail?.causedBy || '';
  if (!isRecentButton && causedBy !== 'update') {
    if (typeof event.detail?.rotate === 'number' && Number.isFinite(event.detail.rotate)) {
      const normalized = ((Math.round(event.detail.rotate) % 360) + 360) % 360;
      liveRotate = normalized;
      displayRotate.value = normalized;
    }
    if (typeof event.detail?.scale === 'number' && Number.isFinite(event.detail.scale)) {
      liveScale = event.detail.scale;
    }
  }
  const ctx = uni.createMapContext(id, instance?.proxy) as any;
  ctx.getCenterLocation?.({
    success: (res: { longitude: number; latitude: number }) => {
      if (id === mapId.value && Number.isFinite(res.longitude) && Number.isFinite(res.latitude)) {
        liveCenter = { longitude: res.longitude, latitude: res.latitude };
      }
    }
  });
}

function fallback(reason: string): void {
  fallbackReason.value = reason;
  useOffline.value = true;
}

function networkChanged(status: { isConnected: boolean }): void {
  online.value = status.isConnected;
  if (!status.isConnected) fallback('网络已断开');
  else if (fallbackReason.value === '网络已断开') fallbackReason.value = '';
}

function resetView(): void {
  nativeCenter.value = { ...center.value };
  scale.value = estimateInitialScale(fitPoints.value);
  nativeRotate.value = 0;
  displayRotate.value = 0;
  liveCenter = null;
  liveScale = null;
  liveRotate = 0;
  fittedMapId = '';
  resetCanvasTransform();
  revision.value += 1;
}

function recenterNative(): void {
  nativeRotate.value = 0;
  displayRotate.value = 0;
  liveRotate = 0;
  nativeCenter.value = { ...center.value };
  scale.value = estimateInitialScale(fitPoints.value);
  fitNativeBounds();
}

function openOnlineMap(): void {
  fallbackReason.value = '';
  useOffline.value = false;
  preferNativeMap.value = true;
  resetView();
}

function zoomNative(delta: number): void {
  const id = mapId.value;
  lastButtonTransformAt = Date.now();
  if (liveCenter) nativeCenter.value = { ...liveCenter };
  uni.createMapContext(id, instance?.proxy).getScale({
    success: async ({ scale: current }) => {
      if (!showNative.value || id !== mapId.value) return;
      const base = Number.isFinite(current) ? current : (liveScale ?? scale.value);
      const next = Math.max(3, Math.min(20, Math.round(base) + delta));
      if (next === scale.value && Math.round(base) !== next) {
        scale.value = base;
        await nextTick();
      }
      if (showNative.value && id === mapId.value) {
        scale.value = next;
        liveScale = next;
      }
    },
    fail: () => {
      if (showNative.value && id === mapId.value) {
        const next = Math.max(3, Math.min(20, Math.round(scale.value) + delta));
        scale.value = next;
        liveScale = next;
      }
    }
  });
}

function rotateNative(deltaDeg: number): void {
  if (!showNative.value) return;
  lastButtonTransformAt = Date.now();
  if (liveCenter) nativeCenter.value = { ...liveCenter };
  const base = liveRotate;
  const next = ((Math.round(base + deltaDeg) % 360) + 360) % 360;
  nativeRotate.value = next;
  displayRotate.value = next;
  liveRotate = next;
}

function resetNorth(): void {
  if (!showNative.value) return;
  lastButtonTransformAt = Date.now();
  if (liveCenter) nativeCenter.value = { ...liveCenter };
  nativeRotate.value = 0;
  displayRotate.value = 0;
  liveRotate = 0;
}

/* ------------------ Canvas 2D 离线/深色矢量底图（支持拖动/缩放/旋转） ------------------ */

const canvasZoom = ref(1);
const canvasRotate = ref(0);
const canvasPanX = ref(0);
const canvasPanY = ref(0);
const canvasRotateDisplay = computed(() => ((Math.round(canvasRotate.value) % 360) + 360) % 360);

let cachedCanvasField: any = null;
let touchMode: 'none' | 'pan' | 'pinch' = 'none';
let touchStartX = 0;
let touchStartY = 0;
let touchStartPanX = 0;
let touchStartPanY = 0;
let pinchStartDist = 0;
let pinchStartAngle = 0;
let pinchStartMidX = 0;
let pinchStartMidY = 0;
let pinchStartZoom = 1;
let pinchStartRotate = 0;

function resetCanvasTransform(): void {
  canvasZoom.value = 1;
  canvasRotate.value = 0;
  canvasPanX.value = 0;
  canvasPanY.value = 0;
}

function readTouchPoint(touch: any): { x: number; y: number } {
  const x = typeof touch.x === 'number' ? touch.x : typeof touch.clientX === 'number' ? touch.clientX : touch.pageX || 0;
  const y = typeof touch.y === 'number' ? touch.y : typeof touch.clientY === 'number' ? touch.clientY : touch.pageY || 0;
  return { x, y };
}

function repaintCachedCanvas(): void {
  if (showNative.value || !model.value.hasPlan) return;
  if (cachedCanvasField && cachedCanvasField.node && Number(cachedCanvasField.width) > 0) {
    paintCanvas(model.value, cachedCanvasField);
  } else {
    void drawCurrentPlan();
  }
}

function zoomCanvas(factor: number): void {
  canvasZoom.value = Math.max(0.45, Math.min(6, Number((canvasZoom.value * factor).toFixed(3))));
  repaintCachedCanvas();
}

function rotateCanvas(deltaDeg: number): void {
  canvasRotate.value = ((canvasRotate.value + deltaDeg) % 360 + 360) % 360;
  repaintCachedCanvas();
}

function resetCanvasNorth(): void {
  canvasRotate.value = 0;
  repaintCachedCanvas();
}

function resetCanvasView(): void {
  resetCanvasTransform();
  repaintCachedCanvas();
}

function onCanvasTouchStart(event: any): void {
  const touches = event?.touches || [];
  if (touches.length === 1) {
    const p = readTouchPoint(touches[0]);
    touchMode = 'pan';
    touchStartX = p.x;
    touchStartY = p.y;
    touchStartPanX = canvasPanX.value;
    touchStartPanY = canvasPanY.value;
  } else if (touches.length >= 2) {
    const p1 = readTouchPoint(touches[0]);
    const p2 = readTouchPoint(touches[1]);
    touchMode = 'pinch';
    pinchStartDist = Math.max(10, Math.hypot(p2.x - p1.x, p2.y - p1.y));
    pinchStartAngle = Math.atan2(p2.y - p1.y, p2.x - p1.x);
    pinchStartMidX = (p1.x + p2.x) / 2;
    pinchStartMidY = (p1.y + p2.y) / 2;
    pinchStartZoom = canvasZoom.value;
    pinchStartRotate = canvasRotate.value;
    touchStartPanX = canvasPanX.value;
    touchStartPanY = canvasPanY.value;
  }
}

function onCanvasTouchMove(event: any): void {
  const touches = event?.touches || [];
  if (touchMode === 'pan' && touches.length === 1) {
    const p = readTouchPoint(touches[0]);
    canvasPanX.value = touchStartPanX + (p.x - touchStartX);
    canvasPanY.value = touchStartPanY + (p.y - touchStartY);
    repaintCachedCanvas();
  } else if (touches.length >= 2) {
    const p1 = readTouchPoint(touches[0]);
    const p2 = readTouchPoint(touches[1]);
    if (touchMode !== 'pinch') {
      onCanvasTouchStart(event);
      return;
    }
    const dist = Math.max(10, Math.hypot(p2.x - p1.x, p2.y - p1.y));
    const angle = Math.atan2(p2.y - p1.y, p2.x - p1.x);
    const midX = (p1.x + p2.x) / 2;
    const midY = (p1.y + p2.y) / 2;
    canvasZoom.value = Math.max(0.45, Math.min(6, pinchStartZoom * (dist / pinchStartDist)));
    const deltaDeg = ((angle - pinchStartAngle) * 180) / Math.PI;
    canvasRotate.value = ((pinchStartRotate + deltaDeg) % 360 + 360) % 360;
    canvasPanX.value = touchStartPanX + (midX - pinchStartMidX);
    canvasPanY.value = touchStartPanY + (midY - pinchStartMidY);
    repaintCachedCanvas();
  }
}

function onCanvasTouchEnd(event: any): void {
  const touches = event?.touches || [];
  if (touches.length === 1) {
    onCanvasTouchStart(event);
  } else {
    touchMode = 'none';
  }
}

const canvasCssText = ref('—');
const canvasBufferText = ref('—');
const dpr = ref(1);
const drawError = ref('');
const drawReport = ref<JourneyMapDrawReport | null>(null);

let drawToken = 0;

const queriedAtText = computed(() =>
  model.value.queriedAt ? formatBeijingDateTime(model.value.queriedAt) : '未提供'
);

const legendItems = computed(() => Array.from(new Map(model.value.segments.map((segment) => {
  const style = segmentStyle(segment.mode);
  return [style.categoryLabel, { ...style, color: segment.color, dashed: segment.dashed }];
})).values()));

function legendLineStyle(item: { color: string; dashed: boolean }): Record<string, string> {
  return {
    borderTop: `${colorAccess.value ? 7 : 4}rpx ${item.dashed ? 'dashed' : 'solid'} ${item.color}`
  };
}

const markerSummary = computed(() => {
  const notes = model.value.missingMarkerNotes;
  const base =
    model.value.markers.length === 0
      ? '无可用坐标点位'
      : model.value.markers.map((marker) => marker.label).join(' · ');
  return notes.length > 0 ? `${base}（${notes.join('、')}）` : base;
});

function resetDrawState(): void {
  canvasCssText.value = '—';
  canvasBufferText.value = '—';
  drawReport.value = null;
  drawError.value = '';
}

function readPixelRatio(): number {
  try {
    const info = uni.getWindowInfo ? uni.getWindowInfo() : uni.getSystemInfoSync();
    const ratio = info && typeof info.pixelRatio === 'number' ? info.pixelRatio : 1;
    return Math.min(3, Math.max(1, ratio));
  } catch (error) {
    console.warn('[交大智行] 读取设备像素比失败，按 1 处理', error);
    return 1;
  }
}

function queryCanvasNode(): Promise<any> {
  return new Promise((resolve) => {
    try {
      const wxApi = (globalThis as any).wx;
      const query: any =
        wxApi && typeof wxApi.createSelectorQuery === 'function'
          ? wxApi.createSelectorQuery()
          : (uni.createSelectorQuery() as any);
      const proxy: any = instance && instance.proxy;
      const scope = proxy && proxy.$scope ? proxy.$scope : proxy;
      if (scope) {
        query.in(scope);
      }
      query.select('#journey-map-canvas').fields({ node: true, size: true });
      query.exec((result: any) => {
        resolve(result && result[0] ? result[0] : null);
      });
    } catch (error) {
      console.warn('[交大智行] Canvas 节点查询失败', error);
      resolve(null);
    }
  });
}

function paintCanvas(currentModel: ReturnType<typeof buildJourneyMapModel>, field: any): void {
  const canvas = field.node as any;
  const ctx = canvas.getContext ? (canvas.getContext('2d') as CanvasRenderingContext2D | null) : null;
  if (!ctx) {
    drawError.value = '当前环境不支持 Canvas 2D 上下文';
    return;
  }

  const cssWidth = Math.round(Number(field.width) || 0);
  const cssHeight = Math.round(Number(field.height) || 0);
  if (cssWidth <= 0 || cssHeight <= 0) {
    drawError.value = `Canvas 尺寸无效（${cssWidth}×${cssHeight}）`;
    return;
  }

  const pixelRatio = readPixelRatio();
  dpr.value = pixelRatio;
  const targetWidth = Math.round(cssWidth * pixelRatio);
  const targetHeight = Math.round(cssHeight * pixelRatio);
  const resized = canvas.width !== targetWidth || canvas.height !== targetHeight;
  if (resized) {
    canvas.width = targetWidth;
    canvas.height = targetHeight;
  }
  ctx.setTransform(1, 0, 0, 1, 0, 0);
  ctx.scale(pixelRatio, pixelRatio);

  canvasCssText.value = `${cssWidth}×${cssHeight}`;
  canvasBufferText.value = `${canvas.width}×${canvas.height}`;

  const renderFrame = () => {
    const viewport = fitJourneyMapViewport(currentModel, cssWidth, cssHeight, 26, {
      zoom: canvasZoom.value,
      rotationDeg: canvasRotate.value,
      panX: canvasPanX.value,
      panY: canvasPanY.value
    });
    const report = drawJourneyMap(ctx, currentModel, viewport, props.dark ? 'dark' : 'light', section.value);
    drawReport.value = report;
    drawError.value = '';
  };

  try {
    renderFrame();
    if (resized) {
      // WeChat Canvas 2D commits native surface resize asynchronously on first mount;
      // re-query context and repaint after surface commit so the first render is never blank.
      const capturedToken = drawToken;
      setTimeout(async () => {
        if (capturedToken !== drawToken || showNative.value) return;
        const fresh = await queryCanvasNode();
        if (capturedToken !== drawToken || showNative.value) return;
        const targetField = fresh && fresh.node && Number(fresh.width) > 0 ? fresh : field;
        cachedCanvasField = targetField;
        const freshCtx = targetField.node?.getContext?.('2d') as CanvasRenderingContext2D | null;
        if (!freshCtx) return;
        freshCtx.setTransform(1, 0, 0, 1, 0, 0);
        freshCtx.scale(pixelRatio, pixelRatio);
        try {
          const viewport = fitJourneyMapViewport(currentModel, cssWidth, cssHeight, 26, {
            zoom: canvasZoom.value,
            rotationDeg: canvasRotate.value,
            panX: canvasPanX.value,
            panY: canvasPanY.value
          });
          drawReport.value = drawJourneyMap(freshCtx, currentModel, viewport, props.dark ? 'dark' : 'light', section.value);
          drawError.value = '';
        } catch {}
      }, 280);
    }
  } catch (error) {
    drawReport.value = null;
    drawError.value = '地图绘制失败，请切换方案或重新查询';
    console.warn('[交大智行] 地图绘制失败', error);
  }
}

async function drawCurrentPlan(): Promise<void> {
  const token = ++drawToken;
  const currentModel = model.value;
  if (showNative.value || !currentModel.hasPlan) {
    cachedCanvasField = null;
    resetDrawState();
    return;
  }

  await nextTick();
  if (token !== drawToken) return;

  for (let attempt = 0; attempt < 5; attempt += 1) {
    if (attempt === 0) {
      await new Promise((resolve) => setTimeout(resolve, 120));
      if (token !== drawToken) return;
    }
    const field = await queryCanvasNode();
    if (token !== drawToken) return;
    if (field && field.node && Number(field.width) > 0 && Number(field.height) > 0) {
      cachedCanvasField = field;
      paintCanvas(currentModel, field);
      return;
    }
    await new Promise((resolve) => setTimeout(resolve, 180));
    if (token !== drawToken) return;
  }

  drawError.value = '未取到 Canvas 节点，无法绘制轨迹';
}

function renderMap(): void {
  clearRenderTimer();
  void drawCurrentPlan();
  if (showNative.value) {
    renderTimer = setTimeout(() => fallback('底图加载超时'), 8000);
  }
}

watch(() => props.plan, () => { section.value = hasCampusSegment.value ? 'campus' : 'all'; }, { immediate: true });
watch([() => props.plan, section], () => {
  preferNativeMap.value = false;
  resetView();
}, { immediate: true });
watch(showNative, (next, prev) => {
  if (!next && prev) {
    cachedCanvasField = null;
  }
});
watch([model, showNative, mapId], renderMap, { flush: 'post' });
watch(
  () => props.dark,
  () => {
    if (!showNative.value) void drawCurrentPlan();
  },
  { flush: 'post' }
);

onMounted(() => {
  renderMap();
  if (nativeAvailable) {
    uni.getNetworkType({ success: (result) => networkChanged({ isConnected: result.networkType !== 'none' }) });
    uni.onNetworkStatusChange(networkChanged);
  }
});

onBeforeUnmount(() => {
  drawToken += 1;
  cachedCanvasField = null;
  clearRenderTimer();
  if (nativeAvailable) uni.offNetworkStatusChange?.(networkChanged);
});
</script>

<style scoped>
.journey-map {
  margin-top: 22rpx;
  padding: 24rpx;
  border-radius: 28rpx;
  border: 1rpx solid rgba(15, 23, 42, 0.07);
  background: rgba(255, 255, 255, 0.92);
  box-shadow: 0 6rpx 20rpx rgba(15, 23, 42, 0.05);
}

.journey-map-empty {
  background: rgba(255, 255, 255, 0.78);
}

.jm-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.jm-title {
  font-size: 30rpx;
  font-weight: 700;
  color: #1d1d1f;
}

.jm-empty {
  margin-top: 16rpx;
  padding: 36rpx 24rpx;
  border-radius: 20rpx;
  background: #f5f5f7;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8rpx;
  text-align: center;
}

.jm-empty-ico {
  font-size: 40rpx;
  color: #8e8e93;
}

.jm-empty-title {
  font-size: 27rpx;
  font-weight: 600;
  color: #1d1d1f;
}

.jm-empty-text {
  font-size: 22rpx;
  color: #6e6e73;
}

.jm-sections, .jm-controls {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8rpx;
  margin: 16rpx 0;
}

.jm-sections {
  padding: 6rpx;
  border-radius: 999rpx;
  background: linear-gradient(145deg, rgba(255, 255, 255, 0.72) 0%, rgba(235, 240, 248, 0.56) 100%);
  border: 1rpx solid rgba(15, 23, 42, 0.07);
  box-shadow: inset 0 1rpx 0 rgba(255, 255, 255, 0.90), 0 4rpx 14rpx rgba(15, 23, 42, 0.05);
  backdrop-filter: blur(18px) saturate(160%);
  -webkit-backdrop-filter: blur(18px) saturate(160%);
}

.jm-sections button {
  flex: 1;
  margin: 0;
  padding: 10rpx 12rpx;
  font-size: 22rpx;
  font-weight: 600;
  line-height: 1.4;
  border-radius: 999rpx;
  background: transparent;
  color: #6e6e73;
}

.jm-sections button::after,
.jm-controls button::after {
  border: none;
}

.jm-sections .jm-active {
  color: #ffffff;
  background: linear-gradient(160deg, rgba(44, 152, 255, 0.95) 0%, rgba(0, 114, 232, 0.95) 100%);
  border: 1rpx solid rgba(255, 255, 255, 0.34);
  box-shadow: inset 0 1.5rpx 0 rgba(255, 255, 255, 0.45), 0 6rpx 16rpx rgba(0, 122, 255, 0.32);
}

/* Liquid Glass Pill Buttons for Map Controls */
.jm-controls button {
  margin: 0;
  padding: 11rpx 20rpx;
  font-size: 22rpx;
  font-weight: 600;
  line-height: 1.35;
  border-radius: 999rpx;
  color: #1d1d1f;
  background: linear-gradient(145deg, rgba(255, 255, 255, 0.88) 0%, rgba(240, 245, 252, 0.68) 100%);
  border: 1rpx solid rgba(255, 255, 255, 0.92);
  box-shadow: inset 0 1.5rpx 0 rgba(255, 255, 255, 0.96), 0 6rpx 16rpx rgba(15, 23, 42, 0.08);
  backdrop-filter: blur(18px) saturate(175%);
  -webkit-backdrop-filter: blur(18px) saturate(175%);
}

.jm-map,
.jm-canvas-wrap {
  position: relative;
  width: 100%;
  height: 460rpx;
  border-radius: 24rpx;
  overflow: hidden;
  border: 1rpx solid rgba(15, 23, 42, 0.08);
  background: #f4f3ee;
}

.jm-canvas {
  width: 100%;
  height: 460rpx;
  display: block;
}

.jm-overlay-badge,
.jm-overlay-error {
  position: absolute;
  left: 16rpx;
  bottom: 16rpx;
  padding: 8rpx 16rpx;
  border-radius: 999rpx;
  background: rgba(255, 255, 255, 0.90);
  border: 1rpx solid rgba(15, 23, 42, 0.08);
}

.jm-overlay-error {
  background: rgba(255, 59, 48, 0.14);
  border-color: rgba(255, 59, 48, 0.32);
}

.jm-overlay-text {
  font-size: 21rpx;
  font-weight: 600;
  color: #1d1d1f;
}

.jm-legend {
  margin-top: 14rpx;
  display: flex;
  flex-wrap: wrap;
  gap: 16rpx;
}

.jm-legend-item {
  display: flex;
  align-items: center;
  gap: 8rpx;
}

.jm-legend-line {
  width: 30rpx;
  height: 0;
}

.jm-legend-label {
  font-size: 21rpx;
  color: #6e6e73;
}

.jm-markers {
  margin-top: 14rpx;
  padding: 14rpx 16rpx;
  border-radius: 16rpx;
  background: #f5f5f7;
  display: flex;
  flex-direction: column;
  gap: 4rpx;
}

.jm-markers-label {
  font-size: 20rpx;
  font-weight: 600;
  color: #8e8e93;
}

.jm-markers-text {
  font-size: 22rpx;
  color: #1d1d1f;
  line-height: 1.5;
}

.jm-meta {
  margin-top: 14rpx;
  display: flex;
  flex-direction: column;
  gap: 4rpx;
}

.jm-meta-line {
  font-size: 20rpx;
  color: #8e8e93;
}

.jm-canvas-caption {
  display: block;
  margin-top: -6rpx;
  margin-bottom: 10rpx;
}

.jm-meta-warn {
  color: #995500;
}

/* ---------- Dark Mode ---------- */
.journey-map.theme-dark {
  border-color: rgba(255, 255, 255, 0.10);
  background: #222630;
  box-shadow: 0 8rpx 24rpx rgba(0, 0, 0, 0.34);
}

.journey-map.theme-dark .jm-title,
.journey-map.theme-dark .jm-empty-title,
.journey-map.theme-dark .jm-markers-text,
.journey-map.theme-dark .jm-overlay-text {
  color: #f5f5f7;
}

.journey-map.theme-dark .jm-empty,
.journey-map.theme-dark .jm-markers {
  background: rgba(255, 255, 255, 0.06);
}

.journey-map.theme-dark .jm-sections {
  background: linear-gradient(145deg, rgba(52, 58, 74, 0.56) 0%, rgba(28, 32, 42, 0.70) 100%);
  border-color: rgba(255, 255, 255, 0.14);
  box-shadow: inset 0 1rpx 0 rgba(255, 255, 255, 0.16), 0 6rpx 18rpx rgba(0, 0, 0, 0.32);
}

.journey-map.theme-dark .jm-sections button {
  color: #98989d;
}

.journey-map.theme-dark .jm-sections .jm-active {
  color: #ffffff;
}

.journey-map.theme-dark .jm-controls button {
  color: #f5f5f7;
  background: linear-gradient(145deg, rgba(68, 76, 98, 0.68) 0%, rgba(34, 40, 54, 0.72) 100%);
  border-color: rgba(255, 255, 255, 0.20);
  box-shadow: inset 0 1.5rpx 0 rgba(255, 255, 255, 0.28), 0 8rpx 20rpx rgba(0, 0, 0, 0.36);
}

.journey-map.theme-dark .jm-map,
.journey-map.theme-dark .jm-canvas-wrap {
  border-color: rgba(255, 255, 255, 0.14);
  background: #11161f;
}

.journey-map.theme-dark .jm-overlay-badge {
  background: rgba(28, 32, 42, 0.92);
  border-color: rgba(255, 255, 255, 0.16);
}

.journey-map.theme-dark .jm-empty-text,
.journey-map.theme-dark .jm-legend-label,
.journey-map.theme-dark .jm-markers-label,
.journey-map.theme-dark .jm-meta-line {
  color: #98989d;
}

.journey-map.theme-dark .jm-meta-warn {
  color: #ffd60a;
}
.accessible .jm-sections .jm-active { background: #005A91 !important; color: #fff !important; font-weight: 700; text-decoration: underline; }
</style>
