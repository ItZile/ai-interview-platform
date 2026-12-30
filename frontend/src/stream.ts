export interface Score {
  technicalScore: number
  expressionScore: number
  logicScore: number
  suggestion: string
}

// Preserve multi-line questions. Keep an unfamiliar format intact instead of losing text.
export function splitQuestions(text: string): string[] {
  const raw = text.replace(/\r\n?/g, '\n').trim()
  if (!raw) return []
  const items: string[] = []
  const pattern =
    /^(?:#{1,5}\s+)?(?:[-*•]\s+)?(?:\*\*)?(?:(?:问题|题目|第|Q)\s*)?[（(]?(10|[1-9一二三四五六七八九十])\s*(?:题|[.)）、．:：])(?:\*\*)?\s*[:：]?\s*(.+)$/i
  for (const line of raw.split('\n')) {
    const match = line.trim().match(pattern)
    const index = match && (Number(match[1]) || ' 一二三四五六七八九十'.indexOf(match[1]))
    if (match && index === items.length + 1) {
      items.push(match[2].replace(/\*\*/g, '').trim())
    } else if (items.length && line.trim()) {
      items[items.length - 1] += '\n' + line.trim()
    }
  }
  if (items.length >= 2 && items.every(Boolean)) return items
  const lines = raw
    .split('\n')
    .map((s) => s.trim())
    .filter(Boolean)
  if (lines.length > 1 && lines.every((s) => /^[-*•]\s+/.test(s) || /[？?]$/.test(s))) {
    return lines.map((s) => s.replace(/^[-*•]\s+/, ''))
  }
  return [raw]
}

export const dimensions = [
  ['technicalScore', '技术深度'],
  ['expressionScore', '表达能力'],
  ['logicScore', '逻辑性'],
] as const

function preview(raw: string) {
  const score: Partial<Score> = {}
  for (const m of raw.matchAll(/"(technicalScore|expressionScore|logicScore)"\s*:\s*(\d+)\s*[,}]/g)) {
    if (+m[2] >= 1 && +m[2] <= 10) score[m[1] as Exclude<keyof Score, 'suggestion'>] = Number(m[2])
  }
  const suggestion = raw.match(/"suggestion"\s*:\s*"((?:[^"\\]|\\(?:["\\/bfnrt]|u[\da-fA-F]{4}))*)/)
  if (suggestion) {
    try {
      score.suggestion = JSON.parse('"' + suggestion[1] + '"')
    } catch {
      /* 分片尚未完整 */
    }
  }
  return score
}

// Previews are never persisted. Only a valid done frame confirms a saved score.
export async function readScore(
  body: ReadableStream<Uint8Array>,
  onPreview: (s: Partial<Score>) => void = () => {},
): Promise<Score> {
  let raw = ''
  for await (const { type, data } of frames(body)) {
    if (type === 'error') {
      throw new Error(
        data.code === 'SAVE_UNCONFIRMED'
          ? '保存未确认，请保留当前回答并重新提交。'
          : data.message || '评分失败，请稍后重试。',
      )
    }
    if (type === 'done') {
      if (
        !dimensions.every(([key]) => Number.isInteger(data[key]) && data[key] >= 1 && data[key] <= 10) ||
        typeof data.suggestion !== 'string' ||
        !data.suggestion.trim()
      ) {
        throw new Error('收到的评分不完整，请重新提交。')
      }
      return data
    }
    if (type === 'delta') {
      raw += data.text
      onPreview(preview(raw))
    }
  }
  throw Error('连接中断，未收到完整评分。请在当前会话重新提交。')
}

export async function readFollowUp(body: ReadableStream<Uint8Array>, preview: (reply: string) => void) {
  let reply = ''
  for await (const { type, data } of frames(body)) {
    if (type === 'error') throw Error(data.text || '追问失败。')
    if (type === 'done' && reply.trim()) return reply
    if (type === 'delta' && typeof data.text === 'string') {
      reply += data.text
      preview(reply)
    }
  }
  throw Error('未收到完整追问，请重试。')
}

async function* frames(body: ReadableStream<Uint8Array>) {
  const reader = body.getReader()
  const decoder = new TextDecoder()
  let buffer = ''
  try {
    while (true) {
      const { value, done } = await reader.read()
      if (done) return
      buffer += decoder.decode(value, { stream: true })
      let boundary
      while ((boundary = /\r?\n\r?\n/.exec(buffer))) {
        const frame = buffer.slice(0, boundary.index)
        buffer = buffer.slice(boundary.index + boundary[0].length)
        const type = frame.match(/^event:\s*(\w+)/m)?.[1]
        if (!type) continue
        const data = JSON.parse(
          frame
            .split(/\r?\n/)
            .filter((line) => line.startsWith('data:'))
            .map((line) => line.slice(5))
            .join('\n'),
        )
        yield { type, data }
      }
    }
  } finally {
    await reader.cancel().catch(() => {})
  }
}
