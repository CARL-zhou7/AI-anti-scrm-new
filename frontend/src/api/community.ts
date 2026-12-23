import { http } from './http'
import { categoryText, type Category } from './cases'

export type ReviewKind = 'FACT' | 'ADAPTATION'
export type ReviewStatus = 'OPEN' | 'PASSED' | 'REJECTED' | 'SUPERSEDED'
export type Vote = 'FOR' | 'AGAINST'
export type JobStatus = 'QUEUED' | 'RUNNING' | 'SUCCEEDED' | 'FAILED' | 'CANCELLED'

export interface CommunitySource {
  id: string
  type: string
  quote: string
  /** 仅公开新闻链接：服务端确认安全后才下发，前端只做可点击原文。 */
  url?: string | null
}

export interface CommunityCase {
  topicId: string
  versionId: string
  category: Category
  text: string
  reviewVerdict: string
  stars: number | null
  missing: string[]
  questions: string[]
  visibility: string
  sources: CommunitySource[]
  /** 无来源标记：未核实事实，仅社区讨论。 */
  unsourced: boolean
  published?: { reviewId: string; text: string; publishedAt: string } | null
  stats?: CommunityCardStats
}
export interface CommunityCasePage { items: CommunityCase[]; nextCursor?: string | null }
export interface CommunityCardStats {
  title?: string | null; participantCount: number; commentCount: number; proposalCount: number
  branchCount: number; adaptationCount: number; updatedAt: string
}

export interface CommunityOutcomeGroup {
  topicId: string
  title: string
  outcomes: { reviewId: string; title: string }[]
}

/** 社区案例详情：在列表卡片基础上增加真实计数与本人点赞状态。 */
export interface CommunityDetail extends CommunityCase {
  likeCount: number
  commentCount: number
  liked: boolean
}

export interface CommentView {
  commentId: string; authorId: string; authorUsername?: string; text: string; createdAt: string; durationMs?: number | null
}
export interface CommentPage { items: CommentView[]; nextCursor?: string | null }
export interface LikeView { active: boolean; count: number }
export interface ContributionView { contributionId: string; jobId: string | null; status: JobStatus }
export interface ContributionDetailView {
  contributionId: string
  authorId: string
  versionId: string
  text: string
  status: JobStatus
  jobStatus: JobStatus | null
  errorCode: string | null
  reviewIds: string[]
  createdAt: string
  processingNote?: string | null
}
export interface ContributionPage { items: ContributionDetailView[]; nextCursor?: string | null }
export interface DiffView { field: string; before: string | null; after: string | null }

/** 近 7 天加权热榜条目。只有已采纳案例参与；点赞仅展示、从不计分。 */
export interface RankView {
  topicId: string
  rank: number
  category: Category
  title?: string | null
  score: string
  participantCount7d: number
  commentCount7d: number
  adoptedSupplementCount7d: number
  likeCount7d: number
  lastDiscussionAt: string | null
  asOf: string
}
export interface RankPage { items: RankView[]; nextCursor?: string | null; asOf: string }

export interface ReviewView {
  reviewId: string
  versionId: string
  frozenHash: string
  kind: ReviewKind
  scope: string
  status: ReviewStatus
  evidence: CommunitySource[]
  diff: DiffView[]
  effect: string
  openedAt: string
  eligibleAt: string
  minVoters: number
  minPercent: number
  forCount: number
  againstCount: number
  myVote?: Vote | null
  /** 仅 kind='ADAPTATION' 有意义：'WATCH'（观看模式）/'REVERSE'（反向演练）。 */
  applicableModes: string[]
  /** 无来源标记：未核实事实，仅社区讨论。 */
  unsourced: boolean
  candidateText?: string | null
  assessment?: { verification: 'SUPPORTED' | 'CONFLICT' | 'UNVERIFIED' | 'NON_FACTUAL'; summary: string; disputes: string[]; webSources: CommunitySource[]; webSearched: boolean; baseReviewId: string | null; searchStatus?: 'NOT_REQUESTED' | 'FAILED' | 'NO_RESULTS' | 'COMPLETED' }
  publicationStatus?: 'WAITING' | 'PUBLISHED' | 'BLOCKED' | 'NOT_APPLICABLE'
  action?: 'INITIAL' | 'AMEND' | 'FORK'
  topicId?: string
  branchId?: string
  baseRevisionId?: string
  draftBranchId?: string
  resultRevisionId?: string
  applicationStatus?: 'WAITING' | 'APPLIED' | 'REVIEW_REQUIRED' | 'NOT_APPLICABLE'
}
export interface ReviewPage { items: ReviewView[]; nextCursor?: string | null }

/**
 * 待归并补充：AI 归并反复失败时状态停留在 QUEUED（作业 FAILED），
 * 志愿者侧显示“AI 归并待处理”，管理员可在这里重新提交归并任务。
 */
export interface PendingContributionView {
  contributionId: string
  topicId: string
  versionId: string
  authorId: string
  authorName: string
  category: Category
  caseTitle?: string | null
  caseText: string | null
  text: string
  sources: CommunitySource[]
  sourceCommentId: string | null
  status: JobStatus
  errorCode: string | null
  retryable: boolean
  createdAt: string
  updatedAt: string
  processingNote?: string | null
}

export interface ContributionBody {
  baseVersionId: string
  text: string
  sourceRefs: string[]
  sourceCommentId?: string
  requestKey: string
  branchId?: string
  baseRevisionId?: string
  intent?: 'AMEND' | 'FORK' | 'QUESTION'
  title?: string
  category?: string
  selection?: string
  editedText?: string
  reason?: string
  revisesId?: string
  sourceRevisionId?: string
  jointIds?: string[]
  sources?: { type: string; quote: string; url?: string }[]
}
export interface CommunityBranch {
  branchId: string; topicId: string; name: string; reason: string; status: 'DRAFT' | 'ACTIVE' | 'SUSPENDED'
  parentRevisionId?: string | null; parentBranchId?: string | null; headRevisionId?: string | null
  watchRevisionId?: string | null; reverseRevisionId?: string | null
}
export interface CommunityRevision {
  revisionId: string; branchId: string; topicId: string; revisionNo: number
  parentRevisionId?: string | null; baseRevisionId?: string | null
  reviewId: string; text: string; summary: string; createdAt: string
  contributionIds: string[]; authors: string[]; availableModes: string[]; missing: string[]
}
export interface CommunityProposal extends ContributionDetailView {
  topicId?: string; branchId?: string; baseRevisionId?: string; draftBranchId?: string; title?: string
  category?: string; reason?: string; editedText?: string; intent?: string; sources?: CommunitySource[]
  relatedIds?: string[]
}
export interface VoteBody { frozenHash: string; position: Vote }
export interface RankingQuery { category?: string; asOf?: string; cursor?: string; limit?: number }
export interface AdminRankingQuery { category?: string; search?: string; asOf?: string; limit?: number }
export interface AdminCommunityEntry {
  id: string; topicId: string; title: string; status: string; detail: string; at: string
  caseTitle?: string | null
}

function query(params: Record<string, string | number | undefined>): string {
  const search = new URLSearchParams()
  for (const [key, value] of Object.entries(params)) {
    if (value !== undefined && value !== '') search.set(key, String(value))
  }
  const text = search.toString()
  return text ? `?${text}` : ''
}

export const communityApi = {
  caseTypes: () => http.get<string[]>('/community/case-types'),
  notices: (before?: string) => http.get<{ items: CommunityNotice[]; nextBefore?: string | null }>(`/community/notices${query({ before })}`),
  readNotice: (id: string) => http.put<void>(`/community/notices/${id}/read`, {}),
  outcomeGroups: () => http.get<CommunityOutcomeGroup[]>('/community/outcome-groups'),
  list: (category?: string, cursor?: string, search?: string, filter?: string, limit?: number) =>
    http.get<CommunityCasePage>(`/community/cases${query({ category, cursor, search, filter, limit })}`),
  get: (topicId: string, versionId?: string) =>
    http.get<CommunityDetail>(`/community/cases/${topicId}${query({ versionId })}`),
  /** 近 7 天加权热榜：独立有效投票人数 45% + 可见评论 25% + 采纳且仍有效的实质修正/补充 30%。 */
  ranking: (params: RankingQuery = {}) =>
    http.get<RankPage>(`/community/ranking${query({
      category: params.category, asOf: params.asOf, cursor: params.cursor, limit: params.limit,
    })}`),
  comments: (topicId: string, cursor?: string) =>
    http.get<CommentPage>(`/cases/${topicId}/comments${query({ cursor })}`),
  addComment: (topicId: string, text: string) =>
    http.post<CommentView>(`/cases/${topicId}/comments`, { text }),
  addVoiceComment: (topicId: string, requestKey: string, blob: Blob) => {
    const body = new FormData()
    body.append('requestKey', requestKey)
    const extension = blob.type.startsWith('audio/mp4') ? 'mp4' : blob.type.startsWith('audio/ogg') ? 'ogg' : 'webm'
    body.append('audio', blob, 'voice.' + extension)
    return http.postForm<CommentView>(`/cases/${topicId}/comments/voice`, body)
  },
  setLike: (topicId: string, active: boolean) =>
    active ? http.put<LikeView>(`/cases/${topicId}/like`, {}) : http.remove<LikeView>(`/cases/${topicId}/like`),
  contribute: (topicId: string, body: ContributionBody) =>
    http.post<ContributionView>(`/cases/${topicId}/contributions`, body),
  contributions: (topicId: string, cursor?: string) =>
    http.get<{ items: CommunityProposal[]; nextCursor?: string | null }>(`/cases/${topicId}/contributions${query({ cursor })}`),
  proposal: (id: string) => http.get<CommunityProposal>(`/contributions/${id}`),
  proposalComments: (id: string, cursor?: string) => http.get<CommentPage>(`/contributions/${id}/comments${query({ cursor })}`),
  addProposalComment: (id: string, text: string) => http.post<CommentView>(`/contributions/${id}/comments`, { text }),
  branches: (topicId: string) => http.get<{ items: CommunityBranch[] }>(`/cases/${topicId}/branches?limit=100`),
  revisions: (id: string, cursor?: string) => http.get<{ items: CommunityRevision[]; nextCursor?: string | null }>(
    `/branches/${id}/revisions${query({ cursor })}`),
  revision: (id: string) => http.get<CommunityRevision>(`/community/revisions/${id}`),
  reviews: (topicId: string, versionId?: string, cursor?: string) =>
    http.get<ReviewPage>(`/cases/${topicId}/reviews${query({ versionId, cursor })}`),
  review: (reviewId: string) => http.get<ReviewView>(`/reviews/${reviewId}`),
  vote: (reviewId: string, body: VoteBody) => http.put<ReviewView>(`/reviews/${reviewId}/vote`, body),
  /** 开放期内再点一次本人已选立场即撤票；结束后不可撤票。 */
  withdrawVote: (reviewId: string, frozenHash: string) =>
    http.remove<ReviewView>(`/reviews/${reviewId}/vote`, { frozenHash }),
}

/** 管理后台：同一个加权热榜口径 + 待归并补充的重新提交。 */
export const adminCommunityApi = {
  caseTypes: () => http.get<string[]>('/admin/community/case-types'),
  invalidateVote: (reviewId: string, voterId: string, reason: string) =>
    http.post<void>(`/admin/community/reviews/${reviewId}/votes/${voterId}/invalidate`, { reason }),
  records: (section: 'cases' | 'proposals' | 'reviews' | 'branches', search?: string) =>
    http.get<AdminCommunityEntry[]>(`/admin/community/records${query({ section, search })}`),
  moderate: (id: string, decision: 'APPROVE' | 'REJECT', reason: string) =>
    http.post<void>(`/admin/community/contributions/${id}/moderation`, { decision, reason }),
  ranking: (params: AdminRankingQuery = {}) =>
    http.get<RankPage>(`/admin/community/ranking${query({
      category: params.category, search: params.search, asOf: params.asOf, limit: params.limit,
    })}`),
  pending: (limit = 50) =>
    http.get<PendingContributionView[]>(`/admin/community/contributions/pending${query({ limit })}`),
  retry: (contributionId: string) =>
    http.post<ContributionView>(`/admin/community/contributions/${contributionId}/retry`, {}),
}

export function reviewKindText(kind: ReviewKind): string {
  return kind === 'FACT' ? '事实归纳' : '教学改编'
}

export function reviewStatusText(status: ReviewStatus): string {
  return { OPEN: '评议中', PASSED: '已通过', REJECTED: '未通过', SUPERSEDED: '已被新修订替代' }[status]
}

/** 补充处理状态提示：QUEUED/RUNNING 待处理、SUCCEEDED 已归并、FAILED 失败。 */
export function contributionStatusText(status: JobStatus): string {
  return {
    QUEUED: '待处理', RUNNING: '待处理', SUCCEEDED: '已归并', FAILED: '失败', CANCELLED: '已取消',
  }[status]
}

export function contributionProgressText(item: ContributionDetailView): string {
  if (item.errorCode === 'CONTENT_REJECTED') return `建议未通过内容审核：${item.processingNote ?? '包含违规或破坏性内容。'}`
  if (item.errorCode === 'CONTENT_REVIEW_REQUIRED') return `建议需要人工复核：${item.processingNote ?? '内容存在疑问，暂未生成候选。'}`
  if (item.errorCode === 'INPUT_UNSAFE_PENDING') return '内容待安全复核，原文未保留；请去除隐私后重新提交。'
  if (item.status === 'SUCCEEDED' && 'intent' in item && item.intent === 'QUESTION') return '问题已公开，可以在提议讨论中征集方案。'
  if (item.status === 'SUCCEEDED' && 'relatedIds' in item && Array.isArray(item.relatedIds) && item.relatedIds.length && !item.reviewIds.length) {
    return item.processingNote ?? '已关联同内容的提议。'
  }
  if (item.status === 'SUCCEEDED') return item.reviewIds.length
    ? `已生成 ${item.reviewIds.length} 项固定版本评议，可查看并投票。`
    : 'AI 已处理，未发现可单独评议的具体改动，因此未生成评议。'
  if (item.status === 'FAILED' || item.jobStatus === 'FAILED') return 'AI 归并失败，建议已保留，需管理员重试。'
  if (item.status === 'CANCELLED' || item.jobStatus === 'CANCELLED') return '处理已取消，未生成评议。'
  if (item.errorCode) return 'AI 归并暂未成功，正在自动重试。'
  return item.status === 'RUNNING' ? 'AI 正在归并建议，完成后刷新评议。' : '建议已记录，等待 AI 归并后生成候选评议。'
}

export interface CommunityNotice {
  noticeId: string; topicId: string; reviewId: string
  kind: 'CANDIDATE' | 'PUBLISHED' | 'BASE_CHANGED' | 'SETTLED'; read: boolean; createdAt: string
  caseTitle?: string; caseCategory?: string
}

export function communityCaseLabel(item: { topicId?: string; caseTitle?: string; caseCategory?: string }): string {
  const caseNumber = item.topicId ? `案例 #${item.topicId}` : '案例'
  const title = item.caseTitle || (item.caseCategory && categoryText(item.caseCategory))
  return title ? `${title} · ${caseNumber}` : caseNumber
}

export function verificationText(value: string): string {
  return { SUPPORTED: 'AI 判断有材料支持', CONFLICT: '存在材料冲突', UNVERIFIED: '待核实', NON_FACTUAL: '文字整理，无事实变更' }[value] ?? '待核实'
}

/** 教学改编评议的适用模式展示文案。 */
export function applicableModeText(mode: string): string {
  return mode === 'WATCH' ? '观看模式' : mode === 'REVERSE' ? '反向演练' : mode
}
