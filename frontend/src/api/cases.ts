import { http } from './http'
import { newChatUuid } from '../utils/chatUuid'

export type Category = string
export type ContentVerdict = 'PENDING' | 'PASS' | 'REJECT' | 'HOLD'
export type Visibility = 'PRIVATE' | 'PENDING' | 'RETURNED' | 'COMMUNITY' | 'ADOPTED' | 'RESTRICTED'
export type SourceType = 'DOCUMENT' | 'LINK' | 'TESTIMONY' | 'TEACHING'

export interface SourceInput { type: SourceType; locator?: string; quote: string }
export interface Source { id: string; type: SourceType; quote: string }
export interface CaseDetail {
  topicId: string; versionId: string; category: string; text: string
  reviewVerdict: ContentVerdict; stars?: number; missing: string[]; questions: string[]
  visibility: Visibility; sources: Source[]; reportedAmountYuan?: number | null
  contentCheckStatus?: string | null; completenessCheckStatus?: string | null
}
export interface CaseWrite {
  topicId: string; versionId: string; reviewVerdict: ContentVerdict
  completenessStatus: string; reportedAmountYuan?: number | null
}
export interface CaseBody {
  category: Category; text: string; sources: SourceInput[]; requestKey: string
  transcriptId?: number; reportedAmountYuan?: number | null
}
export interface RevisionBody {
  baseVersionId: string; text: string; sources: SourceInput[]; answers: string[]
  requestKey: string; reportedAmountYuan?: number | null
}
export interface CaseAssistDraft {
  category: string; text: string; sources: SourceInput[]
  reportedAmountYuan?: number | null; summary: string
}
export interface RevisionAssistQuestion { text: string; formalIndex: number }
export interface RevisionAssistStart { questions: RevisionAssistQuestion[]; note: string }
export interface RevisionAssistAnswer { question: string; answer: string }
export interface RevisionAssistSuggestion { text: string; summary: string }
export interface Activity {
  kind: string; targetId: string; title: string; at: string; contractVersion: number
  mode?: 'WATCH' | 'REVERSE'; status?: 'RUNNING' | 'FINISHED' | 'INTERRUPTED'
  topicId?: string; caseTitle?: string; caseCategory?: string
}
export interface ActivityPage { items: Activity[]; nextCursor?: string }
export interface Appeal {
  issueId: string; kind: string; targetId: string; reason: string; status: string; version: string
  assigneeId?: string; resolution?: string; evidenceIds?: string[]; ownerGrantRequired?: boolean
}

export const categories: { value: string; label: string; hint: string }[] = [
  { value: '刷单返利诈骗', label: '刷单返利诈骗', hint: '青年群体' },
  { value: '虚假投资理财诈骗', label: '虚假投资理财诈骗', hint: '中年群体' },
  { value: '冒充亲友借款诈骗', label: '冒充亲友借款诈骗', hint: '老年群体' },
  { value: '冒充公检法诈骗', label: '冒充公检法诈骗', hint: '常见高发' },
]
const legacyCategoryLabels: Record<string, string> = {
  TASK_REBATE: '刷单返利诈骗',
  FAKE_INVESTMENT: '虚假投资理财诈骗',
  IMPERSONATION_LOAN: '冒充亲友借款诈骗',
}
export function categoryText(value: string) {
  return legacyCategoryLabels[value] ?? value
}
export const sourceTypes: { value: SourceType; label: string }[] = [
  { value: 'DOCUMENT', label: '文档材料' },
  { value: 'LINK', label: '链接' },
  { value: 'TESTIMONY', label: '当事人陈述' },
  { value: 'TEACHING', label: '教学说明' },
]
export const sourceTypeLabel = Object.fromEntries(sourceTypes.map(item => [item.value, item.label])) as Record<SourceType, string>
export const verdictLabel: Record<ContentVerdict, string> = {
  PENDING: '检查中', PASS: '内容已通过', REJECT: '内容未通过', HOLD: '待人工复核',
}
export const visibilityLabel: Record<Visibility, string> = {
  PRIVATE: '私密保存', PENDING: '待检查', RETURNED: '已退回修改', COMMUNITY: '社区可见',
  ADOPTED: '已采纳', RESTRICTED: '受限',
}

export const casesApi = {
  create(body: CaseBody) {
    return http.post<CaseWrite>('/cases', body)
  },
  assist(news: string) {
    return http.post<CaseAssistDraft>('/cases/assist', { news })
  },
  revise(topicId: string, body: RevisionBody) {
    return http.post<CaseWrite>(`/cases/${topicId}/versions`, body)
  },
  revisionAssist(topicId: string, baseVersionId: string) {
    return http.post<RevisionAssistStart>(`/cases/${topicId}/revision-assist`, { baseVersionId })
  },
  revisionSuggest(topicId: string, body: { baseVersionId: string; answers: RevisionAssistAnswer[] }) {
    return http.post<RevisionAssistSuggestion>(`/cases/${topicId}/revision-assist/suggest`, body)
  },
  get(topicId: string, versionId?: string) {
    const query = versionId ? `?versionId=${encodeURIComponent(versionId)}` : ''
    return http.get<CaseDetail>(`/cases/${topicId}${query}`)
  },
  activity(cursor?: string) {
    const params = new URLSearchParams({ kind: 'SUBMISSION', limit: '20' })
    if (cursor) params.set('cursor', cursor)
    return http.get<ActivityPage>(`/me/activity?${params}`)
  },
  appeal(topicId: string, body: { versionId: string; reason: string; requestKey: string }) {
    return http.post<Appeal>(`/cases/${topicId}/appeals`, body)
  },
}

export function newRequestKey(): string {
  return newChatUuid()
}
