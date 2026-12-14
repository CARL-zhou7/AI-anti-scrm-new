import { http } from './http'
import type { Category } from './cases'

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
}
export interface CommunityCasePage { items: CommunityCase[]; nextCursor?: string | null }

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

export interface CommentView { commentId: string; authorId: string; text: string; createdAt: string }
export interface CommentPage { items: CommentView[]; nextCursor?: string | null }
export interface LikeView { active: boolean; count: number }
export interface ContributionView { contributionId: string; jobId: string; status: JobStatus }
export interface DiffView { field: string; before: string | null; after: string | null }

/** 近 7 天加权热榜条目。只有已采纳案例参与；点赞仅展示、从不计分。 */
export interface RankView {
  topicId: string
  rank: number
  category: Category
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
  status: JobStatus
  errorCode: string | null
  updatedAt: string
}

export interface ContributionBody {
  baseVersionId: string
  text: string
  sourceRefs: string[]
  sourceCommentId?: string
  requestKey: string
}
export interface VoteBody { frozenHash: string; position: Vote }
export interface RankingQuery { category?: string; asOf?: string; cursor?: string; limit?: number }
export interface AdminRankingQuery { category?: string; asOf?: string; limit?: number }

function query(params: Record<string, string | number | undefined>): string {
  const search = new URLSearchParams()
  for (const [key, value] of Object.entries(params)) {
    if (value !== undefined && value !== '') search.set(key, String(value))
  }
  const text = search.toString()
  return text ? `?${text}` : ''
}

export const communityApi = {
  outcomeGroups: () => http.get<CommunityOutcomeGroup[]>('/community/outcome-groups'),
  list: (category?: string, cursor?: string) =>
    http.get<CommunityCasePage>(`/community/cases${query({ category, cursor })}`),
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
  setLike: (topicId: string, active: boolean) =>
    active ? http.put<LikeView>(`/cases/${topicId}/like`, {}) : http.remove<LikeView>(`/cases/${topicId}/like`),
  contribute: (topicId: string, body: ContributionBody) =>
    http.post<ContributionView>(`/cases/${topicId}/contributions`, body),
  reviews: (topicId: string, versionId?: string) =>
    http.get<ReviewPage>(`/cases/${topicId}/reviews${query({ versionId })}`),
  review: (reviewId: string) => http.get<ReviewView>(`/reviews/${reviewId}`),
  vote: (reviewId: string, body: VoteBody) => http.put<ReviewView>(`/reviews/${reviewId}/vote`, body),
  /** 开放期内再点一次本人已选立场即撤票；结束后不可撤票。 */
  withdrawVote: (reviewId: string, frozenHash: string) =>
    http.remove<ReviewView>(`/reviews/${reviewId}/vote`, { frozenHash }),
}

/** 管理后台：同一个加权热榜口径 + 待归并补充的重新提交。 */
export const adminCommunityApi = {
  ranking: (params: AdminRankingQuery = {}) =>
    http.get<RankPage>(`/admin/community/ranking${query({
      category: params.category, asOf: params.asOf, limit: params.limit,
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

/** 教学改编评议的适用模式展示文案。 */
export function applicableModeText(mode: string): string {
  return mode === 'WATCH' ? '观看模式' : mode === 'REVERSE' ? '反向演练' : mode
}
