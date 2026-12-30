<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { useInterview, message, type Entry } from './store'
import { saveReport } from './archive'
import { summarize } from './report'
import ScoreCard from './ScoreCard.vue'
import Chart from './Chart.vue'
const s = useInterview()
const router = useRouter()
const route = useRoute()
const review = computed(() => route.path === '/review')
const entries = computed(() =>
  review.value ? (s.archive?.entries ?? []) : s.saved.filter((e): e is Entry => !!e),
)
const started = computed(() => (review.value ? (s.archive?.started ?? 0) : s.started))
const report = computed(() => (entries.value.length ? summarize(entries.value, started.value) : null))
const notice = ref(''),
  saving = ref(false)
watch(review, () => {
  notice.value = ''
})
function save() {
  if (
    !confirm(
      '将当前已评分的题目、回答和收藏保存至 MySQL？保存会覆盖本轮已有报告。本浏览器会保留随机访问标识，退出后在同一浏览器重新登录仍可查看。请勿在公共设备上保存。',
    )
  )
    return
  s.authorize(async () => {
    saving.value = true
    try {
      await saveReport({
        session: review.value ? s.archive!.session : s.session,
        started: started.value,
        entries: entries.value,
      })
      notice.value = '已保存至练习记录中的历史报告。'
    } catch (e) {
      notice.value = message(e)
    } finally {
      saving.value = false
    }
  })
}
const radar = computed(() => ({
  animation: false,
  radar: {
    radius: '62%',
    center: ['50%', '53%'],
    splitNumber: 5,
    axisName: { color: '#465979', fontSize: 13 },
    nameGap: 9,
    splitArea: { areaStyle: { color: ['#f3f6ff', '#fbfcff'] } },
    indicator: report.value?.means.map((m) => ({ name: m.label + '\n' + m.value.toFixed(1), max: 10 })),
  },
  series: [
    {
      type: 'radar',
      color: '#4167ff',
      areaStyle: { opacity: 0.22 },
      data: [report.value?.means.map((m) => m.value)],
    },
  ],
}))
const bars = computed(() => ({
  animation: false,
  grid: { left: 34, top: 26, right: 4, bottom: 28 },
  xAxis: {
    type: 'category',
    data: entries.value.map((e) => 'Q' + (e.index + 1)),
    axisTick: { show: false },
    axisLine: { show: false },
  },
  yAxis: { type: 'value', max: 100, splitLine: { lineStyle: { color: '#e8eef9', type: 'dashed' } } },
  series: [
    {
      type: 'bar',
      barMaxWidth: 42,
      itemStyle: { borderRadius: [6, 6, 0, 0] },
      label: { show: true, position: 'top', color: '#35496c' },
      data: report.value?.points.map((value, i) => ({
        value,
        itemStyle: { color: i === report.value?.weakest ? '#9470f3' : '#4269f7' },
      })),
    },
  ],
}))
function toggleFavorite(entry: Entry) {
  entry.favorite = !entry.favorite
  notice.value = '点击保存报告以同步收藏。'
}
function retry(entry: Entry) {
  if (s.busy) return
  if (review.value) {
    if (s.session && !confirm('开始单题重练？本轮草稿将清空。')) return
    s.start([entry.question], '历史报告重练')
    router.push('/')
    return
  }
  s.current = entry.index
  s.item.answer = ''
  s.item.error = ''
  router.push('/')
}
</script>
<template>
  <div class="page-head">
    <h1>{{ review ? '历史报告' : '面试报告' }}</h1>
    <button
      v-if="report"
      id="saveReport"
      class="secondary"
      style="margin-left: auto"
      @click="save"
      :disabled="saving || s.busy"
    >
      保存报告
    </button>
    <RouterLink class="secondary" :to="review ? '/history?saved=1' : '/'">返回</RouterLink>
  </div>
  <p id="archiveStatus" role="status" class="sub">{{ notice }}</p>
  <div v-if="!report" class="panel empty">
    <h2>还没有评分</h2>
    <RouterLink class="primary" to="/">去练习</RouterLink>
  </div>
  <template v-else>
    <section class="panel overview">
      <div
        class="ring"
        :style="{ background: 'conic-gradient(#4265fa ' + report.total + '%,#e8edfd 0)' }"
      >
        <div>
          <b>{{ report.total }}</b>综合得分
        </div>
      </div>
      <div>
        <div class="eyebrow">
          {{ s.mode === 'MOCK' ? '本地模拟' : '真实模型' }} · {{ entries.length }}
          {{ review ? '' : '/ ' + s.items.length }} 题已评分
        </div>
        <h2>
          {{
            report.best === report.focus
              ? '三项能力得分持平'
              : report.best + '表现较好，建议加强' + report.focus
          }}
        </h2>
        <p class="sub">
          本轮用时 {{ report.duration }} · 回答 {{ report.chars }} 字 · 每题三项等权，折算为百分制
        </p>
      </div>
      <button id="retryWeak" class="primary" @click="retry(entries[report.weakest])" :disabled="s.busy">
        重练第 {{ entries[report.weakest].index + 1 }} 题
      </button>
    </section>
    <div class="charts">
      <section class="panel">
        <h2>能力分布</h2>
        <p class="sub">各项平均分，满分 10 分</p>
        <Chart
          :option="radar"
          :label="report.means.map((m) => m.label + m.value.toFixed(1)).join('，')"
        />
      </section>
      <section class="panel">
        <h2>单题得分</h2>
        <p class="sub">紫色为建议优先复习的题目</p>
        <Chart :option="bars" :label="'各题得分 ' + report.points.join('、')" />
      </section>
    </div>
    <div id="historyList">
      <h2>逐题复盘</h2>
      <details
        v-for="(entry, i) in entries"
        :key="entry.index"
        class="panel"
        :open="i === report.weakest"
      >
        <summary>
          {{ entry.favorite ? '★ ' : '' }}{{ entry.index + 1 }}. {{ entry.question }}
          <small>{{ report.points[i] }} 分</small>
        </summary>
        <p class="history-answer">{{ entry.answer }}</p>
        <ScoreCard :score="entry.score" />
        <div class="inline">
          <button class="link" :disabled="s.busy" @click="retry(entry)">重新练习这道题</button>
          <button class="link favorite" :disabled="saving" @click="toggleFavorite(entry)">
            {{ entry.favorite ? '取消收藏' : '☆ 收藏本题' }}
          </button>
        </div>
      </details>
    </div>
  </template>
</template>
<style scoped>
.overview {
  margin-top: 22px;
  display: flex;
  align-items: center;
  gap: 28px;
  background: linear-gradient(120deg, #eff4ff, white 65%);
}
.overview h2 {
  margin: 8px 0;
}
.overview button {
  margin-left: auto;
  flex: none;
}
.ring {
  padding: 10px;
  flex: none;
  border-radius: 50%;
}
.ring div {
  background: white;
  border-radius: 50%;
  width: 112px;
  height: 112px;
  display: grid;
  place-content: center;
  text-align: center;
  color: var(--muted);
  font-size: 13px;
}
.ring b {
  font-size: 38px;
  line-height: 1.2;
  color: var(--ink);
}
.charts {
  display: grid;
  grid-template-columns: 1fr 1.2fr;
  gap: 22px;
  margin-top: 22px;
}
.link {
  margin-top: 18px;
}
@media (max-width: 800px) {
  .charts {
    grid-template-columns: 100%;
    gap: 14px;
  }
  .overview {
    text-align: center;
    flex-direction: column;
    gap: 14px;
  }
  .overview button {
    margin: auto;
  }
  .eyebrow {
    justify-content: center;
  }
}
</style>
