<script setup lang="ts">
import { ref, onMounted, onBeforeUnmount, watch } from 'vue'
import { init, use, type EChartsCoreOption, type ECharts } from 'echarts/core'
import { RadarChart, BarChart, LineChart } from 'echarts/charts'
import { GridComponent, RadarComponent } from 'echarts/components'
import { SVGRenderer } from 'echarts/renderers'
use([RadarChart, BarChart, LineChart, GridComponent, RadarComponent, SVGRenderer])
const props = defineProps<{ option: EChartsCoreOption; label: string }>()
const root = ref<HTMLElement>()
let chart: ECharts | undefined
const observer = new ResizeObserver(() => chart?.resize())
onMounted(() => {
  chart = init(root.value!, undefined, { renderer: 'svg' })
  chart.setOption(props.option)
  observer.observe(root.value!)
})
watch(
  () => props.option,
  (option) => chart?.setOption(option, true),
)
onBeforeUnmount(() => {
  observer.disconnect()
  chart?.dispose()
})
</script>
<template><div ref="root" class="graph" role="img" :aria-label="label"></div></template>
<style>
.graph {
  height: 240px;
  width: 100%;
  min-width: 0;
}
.graph svg {
  width: 100%;
  height: 100%;
  stroke: none;
  stroke-width: 0;
  fill: initial;
}
</style>
