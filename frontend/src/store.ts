import { defineStore } from 'pinia'
import type { ReportData } from './archive'
import { readScore, splitQuestions, type Score } from './stream'

export type Item = { question: string; answer: string; error: string }
export type Entry = {
  session: string
  index: number
  question: string
  answer: string
  score: Score
  date: number
  favorite?: boolean
  turns?: { user: string; reply: string }[]
}
export function message(e: unknown) {
  if (e instanceof TypeError) return '网络连接异常，请检查连接后重试。'
  return e instanceof Error ? e.message : '请求失败，请稍后重试。'
}
export const useInterview = defineStore('interview', {
  state: () => ({
    token: '',
    mode: '' as '' | 'MOCK' | 'REAL',
    offline: false,
    pending: null as null | (() => void),
    confirm: '' as '' | 'logout' | 'reset',
    file: null as File | null,
    message: '',
    busy: false,
    archive: null as ReportData | null,
    custom: false,
    plan: { role: 'Java 后端', level: '校招', focus: '综合面试', count: '3', timer: '不限时' },
    analysis: null as null | { skills: string[]; projects: string[]; topics: string[] },
    limit: 0,
    session: '',
    fileName: '',
    current: 0,
    items: [] as Item[],
    started: 0,
    history: [] as Entry[],
    preview: null as Partial<Score> | null,
  }),
  getters: {
    modeHint: (s) =>
      s.mode === 'MOCK'
        ? '本地模拟，简历内容不会发送至外部模型'
        : s.mode === 'REAL'
          ? '简历文本和回答将发送至 DeepSeek，可能产生费用。请使用脱敏简历。'
          : '请使用可提取文字的 PDF。',
    item: (s) => s.items[s.current],
    saved: (s) =>
      s.items.map((item, index) =>
        s.history.find((e) => e.session === s.session && e.index === index && e.answer === item.answer),
      ),
    done(): number {
      return this.saved.filter(Boolean).length
    },
  },
  actions: {
    async loadMode() {
      this.offline = false
      try {
        const r = await fetch('/ai/mode', { cache: 'no-store' })
        const mode = await r.json()
        if (!r.ok || !['MOCK', 'REAL'].includes(mode)) throw Error()
        this.mode = mode
      } catch {
        this.offline = true
      }
    },
    authorize(action: () => void) {
      if (this.token) action()
      else this.pending = action
    },
    async request(path: string, init: RequestInit = {}) {
      const r = await fetch(path, {
        ...init,
        headers: { Authorization: 'Bearer ' + this.token, ...init.headers },
      })
      if (r.ok) return r
      if (r.status === 401) {
        this.token = ''
        throw Error('登录已过期，请重新登录。')
      }
      if (r.status === 429) throw Error('操作过于频繁，请稍后重试。')
      if (r.status === 403) throw Error('当前账号没有访问权限。')
      if (r.status === 400 && path === '/resume/analyze')
        throw Error('无法提取文字，请使用带文本的 PDF。')
      if (r.status === 409) throw Error('找不到已确认的评分，请重新提交后再保存报告。')
      if (r.status === 413) throw Error('文件过大，请选择 1 MB 以内的 PDF。')
      if (r.status === 504) throw Error('模型响应超时，请稍后重试。')
      if (r.status === 400 && r.headers.get('content-type')?.includes('text/plain'))
        throw Error(await r.text())
      throw Error('服务暂不可用，请稍后重试。')
    },
    reset(logout = false) {
      const { mode, offline, history, token } = this
      this.$reset()
      Object.assign(this, { mode, offline })
      if (!logout) Object.assign(this, { history, token })
    },
    start(questions: string[], name: string) {
      this.items = questions.map((question) => ({ question, answer: '', error: '' }))
      this.session = 'session_' + crypto.randomUUID()
      this.current = 0
      this.started = Date.now()
      this.limit = 0
      this.analysis = null
      this.fileName = name
      this.file = null
      this.message = ''
    },
    upload(sample: boolean, analyze = false) {
      if (this.busy || !this.mode || (sample ? this.mode !== 'MOCK' : !this.file)) return
      this.authorize(async () => {
        this.busy = true
        this.message = analyze ? '正在本地分析简历…' : '正在解析简历并生成面试题…'
        try {
          const body = new FormData()
          if (sample) {
            const pdf = await this.request('/demo/resume.pdf')
            if (!pdf.headers.get('content-type')?.includes('application/pdf'))
              throw Error('示例简历读取失败。')
            body.append('file', await pdf.blob(), 'sample.pdf')
          } else body.append('file', this.file!)
          if (analyze) {
            const r = await this.request('/resume/analyze', { method: 'POST', body })
            const analysis = await r.json()
            if (!Array.isArray(analysis.skills)) throw Error('未能分析简历。')
            this.analysis = analysis
            this.message = ''
            return
          }
          if (this.custom)
            for (const field of ['role', 'level', 'focus', 'count'] as const)
              body.append(field, this.plan[field])
          const r = await this.request('/resume/upload', { method: 'POST', body })
          if (r.headers.get('content-type')?.includes('application/json'))
            throw Error('出题失败，请稍后重试。')
          const questions = splitQuestions(await r.text())
          if (!questions.length) throw Error('未收到面试题。')
          this.start(questions, sample ? '示例简历.pdf' : this.file!.name)
          if (this.custom) this.limit = (parseInt(this.plan.timer) || 0) * 60
        } catch (e) {
          this.message = message(e)
        } finally {
          this.busy = false
        }
      })
    },
    submit() {
      if (this.busy || !this.item?.answer.trim()) return
      this.authorize(async () => {
        const item = this.item
        const { question, answer } = item
        this.busy = true
        item.error = ''
        this.preview = {}
        try {
          const body = new URLSearchParams({ sessionId: this.session, question, userAnswer: answer })
          const r = await this.request('/interview/evaluate/stream', { method: 'POST', body })
          if (!r.body || !r.headers.get('content-type')?.includes('text/event-stream'))
            throw Error('评分服务暂不可用。')
          const score = await readScore(r.body, (part) => {
            this.preview = part
          })
          const existing = this.saved[this.current]
          if (existing) existing.score = score
          else
            this.history.unshift({
              session: this.session,
              index: this.current,
              question,
              answer,
              score,
              date: Date.now(),
            })
        } catch (e) {
          item.error = message(e)
        } finally {
          this.preview = null
          this.busy = false
        }
      })
    },
  },
})
