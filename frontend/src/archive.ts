import { useInterview, type Entry } from './store'

export interface ReportData {
  session: string
  started: number
  entries: Entry[]
}
const keyName = 'interview.workspace.v1'
const path = '/interview/reports'

function workspace(create = false) {
  let key = localStorage.getItem(keyName)
  if (!key && create) {
    key = Array.from(crypto.getRandomValues(new Uint8Array(32)), (n) =>
      n.toString(16).padStart(2, '0'),
    ).join('')
    localStorage.setItem(keyName, key)
  }
  return key
}

export async function saveReport(report: ReportData) {
  const body = JSON.stringify({
    ...report,
    entries: report.entries.map(({ question, answer, index, date, favorite }) => ({
      question,
      answer,
      index,
      date,
      favorite: !!favorite,
    })),
  })
  const r = await useInterview().request(path, {
    method: 'POST',
    body,
    headers: { 'X-Workspace': workspace(true)!, 'Content-Type': 'application/json' },
  })
  if ((await r.json()) !== true) throw Error('报告未保存。请确认数据库已初始化。')
}

export async function listReports(page: number): Promise<{ reports: ReportData[]; more: boolean }> {
  const key = workspace()
  if (!key) return { reports: [], more: false }
  const r = await useInterview().request(path + '?page=' + page, {
    headers: { 'X-Workspace': key },
    cache: 'no-store',
  })
  const data = await r.json()
  if (!Array.isArray(data.reports)) throw Error('历史报告暂不可用。')
  return data
}

export async function removeReport(session: string) {
  const r = await useInterview().request(path + '/' + encodeURIComponent(session), {
    method: 'DELETE',
    headers: { 'X-Workspace': workspace()! },
  })
  if ((await r.json()) !== true) throw Error('删除未确认，请刷新后重试。')
}
