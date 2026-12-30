<script setup lang="ts">
import { computed, ref, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { useInterview, message } from './store'
import { listReports, removeReport, type ReportData } from './archive'
import { summarize } from './report'
import Chart from './Chart.vue'
const s = useInterview()
const router = useRouter()
const reports = ref<ReportData[]>([]),
  page = ref(1),
  more = ref(false),
  busy = ref(false),
  error = ref('')
const points = computed(() => reports.value.map((r) => summarize(r.entries, r.started)))
const trend = computed(() => ({
  animation: false,
  grid: { left: 38, top: 25, right: 16, bottom: 32 },
  xAxis: {
    type: 'category',
    data: reports.value.map((r) => new Date(r.started).toLocaleDateString('zh-CN')).reverse(),
  },
  yAxis: { type: 'value', max: 100 },
  series: [
    {
      type: 'line',
      color: '#436aff',
      symbolSize: 9,
      areaStyle: { opacity: 0.08 },
      label: { show: true },
      data: points.value.map((p) => p.total).reverse(),
    },
  ],
}))
async function load(n: number) {
  busy.value = true
  error.value = ''
  try {
    const data = await listReports(n)
    reports.value = data.reports
    more.value = data.more
    page.value = n
  } catch (e) {
    error.value = message(e)
  } finally {
    busy.value = false
  }
}
async function remove(session: string) {
  if (!confirm('永久删除这份历史报告及其中的题目和回答？原始评分记录不受影响。')) return
  busy.value = true
  try {
    await removeReport(session)
    if (s.archive?.session === session) s.archive = null
    await load(reports.value.length === 1 && page.value > 1 ? page.value - 1 : page.value)
  } catch (e) {
    error.value = message(e)
  } finally {
    busy.value = false
  }
}
function open(report: ReportData) {
  s.archive = report
  router.push('/review')
}
onMounted(() => load(1))
</script>
<template>
  <p class="sub">同一浏览器、账号和模型模式下保存的报告。清除站点数据后将无法访问。</p>
  <p class="status" role="status">{{ error }}</p>
  <div v-if="reports.length > 1" class="panel">
    <h2>本页得分趋势</h2>
    <p class="sub">按首次归档顺序，从早到晚</p>
    <Chart
      :option="trend"
      :label="
        '综合得分 ' +
        points
          .map((p) => p.total)
          .reverse()
          .join('、')
      "
    />
  </div>
  <section v-for="(report, i) in reports" :key="report.session" class="panel">
    <h3>{{ new Date(report.started).toLocaleString('zh-CN') }} · {{ points[i].total }} 分</h3>
    <p class="sub">
      {{ report.entries.length }} 道题 · {{ report.entries.filter((e) => e.favorite).length }} 道收藏 ·
      建议练习{{ points[i].focus }}
    </p>
    <div class="inline">
      <button class="link open-report" @click="open(report)">查看报告与收藏</button>
      <button class="link delete-report" :disabled="busy" @click="remove(report.session)">
        删除报告
      </button>
    </div>
  </section>
  <div v-if="reports.length || more || page > 1" class="inline">
    <button class="secondary" :disabled="page === 1 || busy" @click="load(page - 1)">上一页</button>
    第 {{ page }} 页
    <button class="secondary" :disabled="!more || busy" @click="load(page + 1)">下一页</button>
  </div>
  <p v-else class="panel">
    {{ busy ? '加载中…' : '暂无历史报告。在面试报告页点击「保存报告」即可跨刷新查看。' }}
  </p>
</template>
<style scoped>
.inline {
  margin-top: 16px;
}
.delete-report {
  color: #bb4355;
}
</style>
