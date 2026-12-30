import assert from 'node:assert/strict'
import { test } from 'node:test'
import { splitQuestions, readScore, readFollowUp, type Score } from '../src/stream'
const frame = (name: string, data: unknown) =>
  'event:' + name + '\r\ndata:' + JSON.stringify(data) + '\r\n\r\n'

function bytes(text: string) {
  return new ReadableStream<Uint8Array>({
    start(controller) {
      for (const byte of Buffer.from(text)) controller.enqueue(Uint8Array.of(byte))
      controller.close()
    },
  })
}

function read(text: string, previews: Partial<Score>[] = []) {
  return readScore(bytes(text), (value) => previews.push(value))
}

test('follow-up requires a terminal event and a nonempty reply', async () => {
  const first = frame('delta', { text: '如何' })
  const second = frame('delta', { text: '验证？' })
  const done = frame('done', { text: '' })
  const previews: string[] = []
  const read = (data: string) => readFollowUp(bytes(data), (value) => previews.push(value))
  assert.equal(await read(first + second + done), '如何验证？')
  assert.deepEqual(previews, ['如何', '如何验证？'])
  await assert.rejects(read(done), /未收到完整追问/)
  await assert.rejects(read(first), /未收到完整追问/)
  await assert.rejects(read(first + frame('error', { text: '服务繁忙' })), /服务繁忙/)
})

test('split questions and handle fragmented, saved and interrupted scores', async () => {
  const questions = (text: string) => Array.from(splitQuestions(text))
  assert.deepEqual(questions('以下是问题：\n1. 第一题？\n补充条件\n2、第二题？\n3) 第三题？'), [
    '第一题？\n补充条件',
    '第二题？',
    '第三题？',
  ])
  assert.deepEqual(questions('**问题一：** 为什么？\n问题二：怎么做？'), ['为什么？', '怎么做？'])
  assert.deepEqual(questions('原因？\n做法？'), ['原因？', '做法？'])
  assert.deepEqual(questions('只有一道题\n含多段补充'), ['只有一道题\n含多段补充'])
  assert.deepEqual(questions(' \n'), [])
  assert.equal(questions(Array.from({ length: 10 }, (_, i) => i + 1 + '. Q').join('\n')).length, 10)
  const score = {
    technicalScore: 8,
    expressionScore: 7,
    logicScore: 9,
    suggestion: '举例说明\n"并发" <b>案例</b>',
  }
  const raw = JSON.stringify(score)
  const split = raw.indexOf('说明')
  const first = frame('delta', { text: raw.slice(0, split) })
  const done = frame('done', score)
  const previews: Partial<Score>[] = []
  const result = await read(first + frame('delta', { text: raw.slice(split) }) + done, previews)
  assert.equal(previews[0].suggestion, '举例')
  assert.equal(previews.at(-1)?.suggestion, score.suggestion)
  assert.equal(result.expressionScore, 7)
  const cached: Partial<Score>[] = []
  assert.equal((await read(done, cached)).logicScore, 9)
  assert.equal(cached.length, 0)
  assert.equal(
    (await read(first + frame('done', { ...score, suggestion: '首次保存' }))).suggestion,
    '首次保存',
  )
  await assert.rejects(read(first), /连接中断/)
  await assert.rejects(read(first + frame('error', { message: '评分超时' })), /评分超时/)
  await assert.rejects(read(frame('error', { code: 'SAVE_UNCONFIRMED' })), /保存未确认/)
  await assert.rejects(read(frame('done', { ...score, logicScore: 11 })), /不完整/)
})
