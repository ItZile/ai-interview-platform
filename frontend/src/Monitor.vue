<script setup lang="ts">
import { computed, ref, watch, onBeforeUnmount } from 'vue'
import { useInterview, message } from './store'
import Chart from './Chart.vue'
interface Stage {
  circuit: string
  calls: number
  followers: number
  locks: number
  waits: number
  hit: number
  lock_hit: number
  miss: number
  lock_timeout: number
  p50?: number
  p95?: number
  p99?: number
}
interface Snapshot {
  score: Stage
  questions: Stage
  inserted: number
  duplicate: number
  failed: number
  time: string
}
const s = useInterview()
const stage = ref<'score' | 'questions'>('score'),
  samples = ref<Snapshot[]>([])
const error = ref(''),
  busy = ref(false)
const current = computed(() => samples.value.at(-1))
const data = computed(() => current.value?.[stage.value])
const rate = computed(() => {
  const d = data.value!
  return d.hit + d.locks ? ((d.hit * 100) / (d.hit + d.locks)).toFixed(1) + '%' : '—'
})
const option = computed(() => ({
  animation: false,
  grid: { left: 40, right: 15, top: 24, bottom: 32 },
  xAxis: { type: 'category', data: samples.value.map((x) => x.time) },
  yAxis: { type: 'value', minInterval: 1 },
  series: [
    {
      type: 'line',
      color: '#4167fd',
      areaStyle: { opacity: 0.09 },
      data: samples.value.map((x) => x[stage.value].followers),
    },
    {
      type: 'bar',
      color: '#20b896',
      barMaxWidth: 30,
      data: samples.value.map((x) => x[stage.value].waits),
    },
  ],
}))
async function refresh() {
  if (!s.token || busy.value || document.hidden) return
  busy.value = true
  error.value = ''
  const token = s.token
  try {
    const r = await s.request('/interview/metrics', { cache: 'no-store' })
    const snap = await r.json()
    if (!snap.score) throw Error('监控数据暂不可用')
    if (s.token !== token) return
    samples.value = [
      ...samples.value.slice(-11),
      { ...snap, time: new Date().toLocaleTimeString('zh-CN') },
    ]
  } catch (e) {
    error.value = message(e)
  } finally {
    busy.value = false
  }
}
watch(
  () => s.token,
  () => {
    samples.value = []
    refresh()
  },
  { immediate: true },
)
const interval = setInterval(refresh, 10000)
onBeforeUnmount(() => clearInterval(interval))
</script>
<template>
  <div class="page-head">
    <h1>服务监控</h1>
    <button class="secondary" @click="s.authorize(refresh)" :disabled="busy">
      {{ s.token ? '刷新数据' : '登录查看' }}
    </button>
  </div>
  <p class="sub">当前应用实例 · 每 10 秒刷新 · 计数从服务启动开始累计，分位数取近期样本</p>
  <p class="status">{{ error }}</p>
  <template v-if="current && data">
    <div class="inline selector">
      <button class="secondary" :class="{ chosen: stage === 'score' }" @click="stage = 'score'">
        答案评分
      </button>
      <button class="secondary" :class="{ chosen: stage === 'questions' }" @click="stage = 'questions'">
        简历出题
      </button>
      <span>更新于 {{ current.time }}</span>
    </div>
    <div class="cards">
      <div class="panel">
        模型调用尝试<strong id="attempts">{{ data.calls }}</strong>
      </div>
      <div class="panel">
        缓存直接命中率<strong>{{ rate }}</strong>
      </div>
      <div class="panel">
        本地请求合并<strong>{{ data.followers }}</strong>
      </div>
      <div class="panel">
        熔断器状态<strong>{{ data.circuit }}</strong>
      </div>
      <div class="panel wide">
        <h2>请求合并与锁等待</h2>
        <p class="sub"><b>蓝线</b> 进程内等待者累计数　<span>绿柱</span> 分布式锁等待累计数</p>
        <Chart :option="option" label="本页最近 12 次累计采样" />
      </div>
      <div class="panel">
        <h2>缓存与锁</h2>
        <p>直接命中 {{ data.hit }}</p>
        <p>尝试加锁 {{ data.locks }}</p>
        <p>进入等待 {{ data.waits }}</p>
        <p>锁内命中 {{ data.lock_hit }}</p>
        <p>等待超时 {{ data.lock_timeout }}</p>
      </div>
      <div class="panel">
        <h2>调用耗时</h2>
        <p v-for="k in ['p50', 'p95', 'p99'] as const" :key="k">
          {{ k.toUpperCase() }}　{{ data[k] == null ? '暂无样本' : data[k] + ' ms' }}
        </p>
      </div>
      <div class="panel wide">
        <h2>异步评分写入</h2>
        <p>新增 {{ current.inserted }}　复用 {{ current.duplicate }}　失败 {{ current.failed }}</p>
      </div>
      <div class="panel wide">
        <h2>统计口径</h2>
        <p>
          直接命中率按首次查询统计，不含进程内合并。调用尝试包含重试，不等同于计费次数。追问不在本页统计范围内。
        </p>
      </div>
    </div>
  </template>
</template>
<style scoped>
.selector {
  margin: 24px 0 18px;
  justify-content: start;
  flex-wrap: wrap;
}
.selector span {
  margin-left: auto;
}
.chosen {
  color: white;
  background: var(--blue);
}
.cards {
  display: grid;
  gap: 16px;
  grid-template-columns: repeat(4, minmax(0, 1fr));
}
.wide {
  grid-column: span 2;
}
.panel {
  font-size: 14px;
  color: #536887;
  padding: 23px;
}
.panel p {
  margin-top: 14px;
}
.panel h2 {
  color: var(--ink);
  font-size: 18px;
}
strong {
  font-size: clamp(18px, 2vw, 28px);
  display: block;
  color: var(--blue);
  margin-top: 8px;
  overflow-wrap: anywhere;
}
b {
  color: var(--blue);
}
.sub span {
  color: #0a997d;
}
@media (max-width: 880px) {
  .cards {
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 10px;
  }
  .panel {
    padding: 15px;
  }
}
</style>
