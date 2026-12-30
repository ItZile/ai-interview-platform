import assert from 'node:assert/strict'
import { test } from 'node:test'
import { summarize } from '../src/report'

test('report weights each rated question equally, rounds only the result and handles ties', () => {
  const score = { technicalScore: 9, expressionScore: 8, logicScore: 8, suggestion: '建议' }
  const a = { question: 'Q1', answer: '示例', session: 's', date: 1500, index: 0, score }
  const b = { ...a, index: 1, date: 62000, score: { ...score, technicalScore: 6 } }
  const report = summarize([a, b], 1000)
  assert.equal(report.total, 78)
  assert.equal(report.weakest, 1)
  assert.equal(report.best, '表达能力、逻辑性')
  assert.equal(report.chars, 4)
  assert.equal(report.duration, '1 分 1 秒')
  assert.throws(() => summarize([], 0))
})
