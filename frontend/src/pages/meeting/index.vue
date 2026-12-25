<template>
  <view class="meeting" :class="{ accessible: colorAccess, dark:isDark}">
    <view class="panel">
      <view class="tabs">
        <button :class="{chosen:!compare}" :aria-pressed="!compare" @tap="compare=false">推荐地点</button>
        <button :class="{chosen:compare}" :aria-pressed="compare" @tap="compare=true">指定地点</button>
      </view>
      <PlacePicker class="origin-picker" v-model="campusText" scope="CAMPUS" label="校园起点" :dark="isDark"
        @select="campus=$event" @clear="campus=null" />
      <PlacePicker class="destination-picker" v-model="cityText" scope="CITY" label="城市起点" :dark="isDark"
        @select="city=$event" @clear="city=null" />
      <PlacePicker class="goal-picker" v-if="compare" v-model="goalText" scope="CITY" label="共同目的地" :dark="isDark"
        @select="goal=$event" @clear="goal=null" />
      <view v-if="!compare" class="tabs">
        <button v-for="item in categories" :key="item.id" :class="{chosen:category===item.id}"
          :aria-pressed="category===item.id" @tap="category=item.id">{{ item.name }}</button>
      </view>
      <text>共同出发时间 · 北京时间</text>
      <view class="tabs">
        <picker mode="date" :value="date" @change="date=$event.detail.value">{{ date }} ⌄</picker>
        <picker mode="time" :value="time" @change="time=$event.detail.value">{{ time }} ⌄</picker>
      </view>
      <button class="chosen" :disabled="busy" :loading="busy" @tap="submit">{{ busy ? '查询中' : compare ? '比较双方路线' : '推荐会合地点' }}</button>
      <text v-if="notice" aria-live="polite">{{ notice }}</text>
    </view>
    <button v-for="(option,i) in options" :key="option.restaurant.id" class="option"
      :class="{active:i===index}" :aria-pressed="i===index" @tap="choose(i)">
      <view>{{ colorAccess && i === index ? '✓ ' : '' }}{{ option.restaurant.name }}</view>
      <view>校园 {{ duration(option.campusPlan) }} · 城市 {{ duration(option.cityPlan) }}</view>
      <view v-if="option.durationDifferenceSeconds != null">相差 {{ gap(option.durationDifferenceSeconds) }}</view>
      <view v-if="arrival(option)">预计到齐 {{ arrival(option) }}</view>
      <view v-if="option.distanceDifferenceMeters != null">里程相差 {{ formatWalkingValue(option.distanceDifferenceMeters) }}</view>
      <view v-if="option.restaurant.address">{{ option.restaurant.address }}</view>
    </button>
    <view v-if="plan" class="panel">
      <view class="tabs">
        <button :disabled="!selected.campusPlan" :class="{chosen:fromCampus}" :aria-pressed="fromCampus" @tap="fromCampus=true">校园出发</button>
        <button :disabled="!selected.cityPlan" :class="{chosen:!fromCampus}" :aria-pressed="!fromCampus" @tap="fromCampus=false">城市出发</button>
      </view>
      <JourneyDetail :plan="plan" :dark="isDark" />
      <JourneyMap :plan="plan" :dark="isDark" />
    </view>
  </view>
</template>
<script setup lang="ts">
import { colorAccess } from '@/services/color-access';
import {ref, computed, watch} from 'vue';
import {onShow} from '@dcloudio/uni-app';
import PlacePicker from '@/components/PlacePicker.vue';
import JourneyDetail from '@/components/JourneyDetail.vue';
import JourneyMap from '@/components/JourneyMap.vue';
import {isDark, syncNavBar} from '@/services/theme';
import {formatBeijingDateTime, getBeijingNow, buildDepartureTime, toJourneyUiError, getServiceAvailability} from '@/services/api';
import {postPlan} from '@/services/planning';
import {formatDurationMinutes, formatWalkingValue} from '@/services/journey-format';
import type {JourneyPlan, PlaceCandidate} from '@/types/journey';

interface Option {
  restaurant: {id:string; name:string; address?:string|null};
  campusPlan: JourneyPlan|null;
  cityPlan: JourneyPlan|null;
  distanceDifferenceMeters?: number|null;
  durationDifferenceSeconds: number|null;
}
type Reply = {status:string; warnings?:string[]};
const categories = [{id:'HOT_POT',name:'火锅店'}, {id:'COFFEE',name:'咖啡馆'}, {id:'MALL',name:'商场'}];
const compare = ref(false), category = ref('COFFEE');
const campusText = ref(''), cityText = ref(''), goalText = ref('');
const campus = ref<PlaceCandidate|null>(null), city = ref<PlaceCandidate|null>(null), goal = ref<PlaceCandidate|null>(null);
function gap(seconds:number) {
  const minutes = Math.floor(seconds / 60), remainder = seconds % 60;
  if (!minutes) return remainder + ' 秒';
  return remainder ? minutes + ' 分 ' + remainder + ' 秒' : minutes + ' 分钟';
}
function arrival(o:Option) {
  const a = o.campusPlan?.arrivalTime, b = o.cityPlan?.arrivalTime;
  return a && b ? formatBeijingDateTime(Date.parse(a) > Date.parse(b) ? a : b) : '';
}
const now = getBeijingNow(new Date(Date.now()+300000));
const date = ref(now.date), time = ref(now.time);
const busy = ref(false), notice = ref(''), options = ref<Option[]>([]);
const index = ref(0), fromCampus = ref(true);
const selected = computed(() => options.value[index.value]);
const plan = computed(() => fromCampus.value ? selected.value?.campusPlan : selected.value?.cityPlan);
const duration = (p:JourneyPlan|null) => p ? formatDurationMinutes(p.totalDurationSeconds) : '暂无路线';
onShow(() => syncNavBar());
let revision = 0;
watch([compare, category, campus, city, goal, date, time], () => {
  if (!compare.value && goal.value) {
    goal.value = null;
    goalText.value = '';
  }
  revision++;
  options.value = [];
  notice.value = '';
  busy.value = false;
});
function choose(i:number) {
  index.value = i;
  fromCampus.value = !!options.value[i]?.campusPlan;
}
async function submit() {
  if (busy.value) return;
  const target = compare.value ? goal.value : null;
  if (!campus.value || !city.value || (compare.value && !target)) {
    notice.value = '请从候选列表选定所有地点';
    return;
  }
  const departureTime = buildDepartureTime(date.value, time.value);
  if (!departureTime || Date.parse(departureTime) <= Date.now()) {
    notice.value = '请选择晚于现在的共同出发时间';
    return;
  }
  const body = {campusOriginId:campus.value.id, cityOriginId:city.value.id, departureTime};
  const token = ++revision;
  busy.value = true;
  options.value = [];
  notice.value = '';
  try {
    const availability = await getServiceAvailability();
    if (token !== revision) return;
    if (availability.demo) {
      notice.value = '双人会合需要真实高德服务，请切换启动模式。';
      return;
    }
    const reply = target
      ? await postPlan<Reply & Omit<Option,'restaurant'>>('/api/decision-making/compare', {...body,destinationId:target.id})
      : await postPlan<Reply & {restaurants:Option[]}>('/api/decision-making/recommend', {...body,category:category.value});
    if (token !== revision) return;
    if ('restaurants' in reply) options.value = reply.restaurants;
    else if (target && (reply.campusPlan || reply.cityPlan)) options.value = [{...reply,restaurant:target}];
    choose(0);
    const hints:Record<string,string> = {PARTIAL:'仅查到一方路线', BEST_EFFORT:'耗时差超过 10 分钟，已显示最接近的地点'};
    notice.value = [hints[reply.status], ...(reply.warnings || [])].filter(Boolean).join(' · ')
      || (options.value.length ? '' : '没有合适的会合方案，请调整时间或地点。');
  } catch (error) {
    if (revision === token) notice.value = toJourneyUiError(error).hint;
  } finally {
    if (revision === token) busy.value = false;
  }
}
</script>
<style scoped>
.meeting{min-height:100vh;padding:24rpx;background:#f2f5fa;color:#152944;font-size:28rpx}
.panel,.option{background:#fff;border-radius:32rpx;padding:26rpx;margin-bottom:24rpx;display:flex;flex-direction:column;gap:20rpx}
.tabs{display:flex;gap:12rpx}
button,picker{font-size:28rpx;border-radius:20rpx;line-height:1.5;padding:22rpx 8rpx;background:#edf3fb;color:inherit;text-align:center;flex:1;margin:0}
button::after{border:none}
.option{width:100%;text-align:left;gap:6rpx}
.active{box-shadow:inset 0 0 0 4rpx #368bf0}
.dark{background:#14171f;color:#edf5ff}
.dark .panel,.dark .option{background:#212838}
.dark .tabs button,.dark picker{background:#354158}
.meeting button.chosen,.dark .tabs button.chosen{background:#115cc4;color:white}
button[disabled]{opacity:.6}
.accessible .chosen { background: #005A91 !important; color: #fff !important; font-weight: 700; text-decoration: underline; }
</style>
