import type { Entry } from './store'
import { dimensions } from './stream'

export function summarize(entries: Entry[], started: number) {
  if (!entries.length) throw Error('尚无已保存的评分')
  const totals = entries.map(({ score }) => dimensions.reduce((sum, [key]) => sum + score[key], 0))
  const means = dimensions.map(([key, label]) => ({
    label,
    value: entries.reduce((sum, e) => sum + e.score[key], 0) / entries.length,
  }))
  const values = means.map((m) => m.value)
  const weakest = totals.indexOf(Math.min(...totals))
  const seconds = Math.max(0, Math.floor((Math.max(...entries.map((e) => e.date)) - started) / 1000))
  return {
    total: Math.round((totals.reduce((a, b) => a + b, 0) * 10) / (3 * entries.length)),
    points: totals.map((t) => Math.round((t * 10) / 3)),
    means,
    weakest,
    best: means
      .filter((m) => m.value === Math.max(...values))
      .map((m) => m.label)
      .join('、'),
    focus: means
      .filter((m) => m.value === Math.min(...values))
      .map((m) => m.label)
      .join('、'),
    chars: entries.reduce((n, e) => n + Array.from(e.answer.trim()).length, 0),
    duration: Math.floor(seconds / 60) + ' 分 ' + (seconds % 60) + ' 秒',
  }
}
