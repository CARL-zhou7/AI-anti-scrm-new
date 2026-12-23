<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { communityExperienceApi } from '../api/communityExperience'
import { apiUrl } from '../api/http'
import {
  communityApi, applicableModeText, contributionProgressText, contributionStatusText, reviewKindText, reviewStatusText, verificationText,
  type CommentView, type CommunityDetail, type CommunityProposal, type CommunityBranch, type CommunityRevision,
  type ContributionBody, type JobStatus, type RankView, type ReviewView, type Vote,
} from '../api/community'
import { useAuthStore } from '../stores/auth'
import { categoryText, newRequestKey } from '../api/cases'
import { formatShanghai } from '../utils/time'
import { condenseSegments, wordDiff, type DiffSegment } from '../utils/wordDiff'
import CommunityNotices from '../components/CommunityNotices.vue'
import ChatVoiceButton from '../components/ChatVoiceButton.vue'
import ChatVoiceBubble from '../components/ChatVoiceBubble.vue'
import VoiceRecorder from '../components/VoiceRecorder.vue'
import { useVoiceInsert } from '../composables/useVoiceInsert'

type Tab = 'home' | 'discussion' | 'contribute' | 'reviews' | 'branches' | 'versions'

const route = useRoute()
const topicId = String(route.params.id)
const playable = ref(false)
const detail = ref<CommunityDetail | null>(null)
const reviews = ref<ReviewView[]>([])
const comments = ref<CommentView[]>([])
const rankRow = ref<RankView | null>(null)
const loading = ref(true), error = ref(''), tab = ref<Tab>('home'), caseInfoExpanded = ref(true)
const likeBusy = ref(false)

const commentCursor = ref<string | null>(null), commentsHasMore = ref(false), commentsLoading = ref(false)
const commentText = ref(''), commentBusy = ref(false), commentError = ref('')
const commentInput = ref<HTMLTextAreaElement | null>(null)
const { insertAtCursor } = useVoiceInsert(commentText, commentInput)
const dictating = ref(false), sendingVoice = ref(false)
const voicePlayer = ref<HTMLAudioElement | null>(null), activeVoice = ref<string>()
const commentMenu = ref<{ comment: CommentView; x: number; y: number; target: HTMLElement }>()
const menuButton = ref<HTMLButtonElement | null>(null)

const contributionText = ref(''), contributionRefs = ref<string[]>([]), sourceCommentId = ref<string | null>(null)
const contributionBusy = ref(false), contributionError = ref(''), contributionStatus = ref<JobStatus | null>(null)
const contributionId = ref<string | null>(null)
const contributions = ref<CommunityProposal[]>([]), contributionCursor = ref<string | null>(null)
const branches = ref<CommunityBranch[]>([]), activeBranch = ref<CommunityBranch>(), revisions = ref<CommunityRevision[]>([])
const revisionCursor = ref<string | null>(null), branchError = ref('')
const currentRevision = ref<CommunityRevision>(), compareLeft = ref(''), compareRight = ref('')
const compared = ref<DiffSegment[]>([]), revisionSource = ref<string>(), revisesId = ref<string>()
const proposalIntent = ref<NonNullable<ContributionBody['intent']>>('AMEND')
const proposalTitle = ref(''), proposalCategory = ref(''), proposalReason = ref(''), sourceUrl = ref('')
const jointIds = ref<string[]>([])
const editedText = ref(''), originalSelection = ref(''), editing = ref(false)
const selectedProposal = ref<CommunityProposal>(), proposalComments = ref<CommentView[]>([])
const proposalComment = ref(''), proposalError = ref('')
const proposalFilter = ref(''), authorFilter = ref('')
let branchLoad = 0
const progressBusy = ref(false), progressError = ref('')
const reviewCursor = ref<string | null>(null), reviewsLoading = ref(false)
let progressTimer: ReturnType<typeof setTimeout> | undefined
let disposed = false

const voteBusy = ref<string | null>(null), voteError = ref('')
const expandedDiffs = ref<Record<string, boolean>>({})
const chatStream = ref<HTMLElement | null>(null)

const auth = useAuthStore()
const myId = computed(() => auth.account?.id ?? '')

async function refreshPlayable() {
  try { playable.value = (await communityExperienceApi.list(topicId)).length > 0 }
  catch { playable.value = false }
}
const category = computed(() => (detail.value ? categoryText(detail.value.category) : ''))
const newsLinks = computed(() => (detail.value?.sources ?? []).filter(source => Boolean(source.url)))
const otherEvidence = computed(() => detail.value?.sources ?? [])
const heat = computed(() => rankRow.value?.score ?? '—')
const rank = computed(() => (rankRow.value ? `#${rankRow.value.rank}` : '暂未上榜'))
const chatMessages = computed(() => [...comments.value].reverse())
const visibleContributions = computed(() => contributions.value.filter(item => {
  if (activeBranch.value && item.branchId && item.branchId !== activeBranch.value.branchId
      && item.draftBranchId !== activeBranch.value.branchId) return false
  if (authorFilter.value && item.authorId !== authorFilter.value.trim()) return false
  const ballots = reviews.value.filter(review => item.reviewIds.includes(review.reviewId))
  if (proposalFilter.value === 'OPEN') return ballots.some(review => review.status === 'OPEN')
  if (proposalFilter.value === 'ADOPTED') return ballots.some(review => review.applicationStatus === 'APPLIED')
  if (proposalFilter.value === 'REJECTED') return ballots.some(review => review.status === 'REJECTED' || review.applicationStatus === 'REVIEW_REQUIRED')
  if (proposalFilter.value === 'DISCUSSING') return item.status === 'SUCCEEDED' && !item.reviewIds.length
  return true
}))
const caseText = computed(() => currentRevision.value?.text ?? detail.value?.published?.text ?? detail.value?.text ?? '')
const branchReviews = computed(() => reviews.value.filter(review => !activeBranch.value || !review.branchId
  || review.branchId === activeBranch.value.branchId || review.draftBranchId === activeBranch.value.branchId))
const pendingReviews = computed(() => branchReviews.value.filter(item => item.status === 'OPEN' && !item.myVote).length)
const branchTree = computed(() => {
  const ordered: { branch: CommunityBranch; depth: number }[] = []
  function visit(parent?: string, depth = 0) {
    for (const branch of branches.value.filter(item => (item.parentBranchId ?? undefined) === parent)) {
      ordered.push({ branch, depth })
      visit(branch.branchId, depth + 1)
    }
  }
  visit()
  return ordered
})
const tabItems: Array<{ key: Tab; label: string; testid: string }> = [
  { key: 'home', label: '案例概览', testid: 'community-tab-home' },
  { key: 'discussion', label: '社区讨论', testid: 'community-tab-discussion' },
  { key: 'contribute', label: '共同创作', testid: 'community-tab-contribute' },
  { key: 'branches', label: '案例分支', testid: 'community-tab-branches' },
  { key: 'versions', label: '版本记录', testid: 'community-tab-versions' },
]

async function loadBranches() {
  try {
    branches.value = (await communityApi.branches(topicId)).items
    const branch = branches.value.find(item => item.branchId === (activeBranch.value?.branchId ?? route.query.branch))
      ?? branches.value.find(item => !item.parentRevisionId)
    if (branch) await chooseBranch(branch)
  } catch (cause) { branchError.value = cause instanceof Error ? cause.message : '分支读取失败' }
}

async function chooseBranch(branch: CommunityBranch) {
  const request = ++branchLoad
  activeBranch.value = branch
  currentRevision.value = undefined
  revisions.value = []
  revisionCursor.value = null
  selectedProposal.value = undefined
  branchError.value = ''
  try {
    const [page, head] = await Promise.all([
      communityApi.revisions(branch.branchId),
      branch.headRevisionId ? communityApi.revision(branch.headRevisionId)
        : branch.parentRevisionId ? communityApi.revision(branch.parentRevisionId) : Promise.resolve(undefined),
    ])
    if (request !== branchLoad || disposed) return
    revisions.value = page.items
    revisionCursor.value = page.nextCursor ?? null
    currentRevision.value = head
  } catch (cause) {
    if (request === branchLoad) branchError.value = cause instanceof Error ? cause.message : '版本读取失败'
  }
}

async function showReviewVersions(review: ReviewView) {
  const branch = branches.value.find(item => item.branchId === (review.draftBranchId ?? review.branchId))
  if (branch && branch.branchId !== activeBranch.value?.branchId) await chooseBranch(branch)
  selectTab('versions')
  await nextTick()
  const target = document.getElementById(`community-version-${review.resultRevisionId}`)
    ?? document.getElementById('community-versions')
  target?.scrollIntoView({ block: 'start' })
}

async function loadMoreRevisions() {
  const branch = activeBranch.value
  const cursor = revisionCursor.value
  if (!branch || !cursor) return
  const request = branchLoad
  try {
    const page = await communityApi.revisions(branch.branchId, cursor)
    if (request !== branchLoad || revisionCursor.value !== cursor || disposed) return
    revisions.value = [...revisions.value, ...page.items]
    revisionCursor.value = page.nextCursor ?? null
  } catch (cause) {
    if (request === branchLoad) branchError.value = cause instanceof Error ? cause.message : '版本读取失败'
  }
}

async function compareRevisions() {
  if (!compareLeft.value || !compareRight.value) return
  try {
    const [left, right] = await Promise.all([communityApi.revision(compareLeft.value), communityApi.revision(compareRight.value)])
    if (left.topicId !== topicId || right.topicId !== topicId) {
      branchError.value = '请选择同一案例的两个版本'
      return
    }
    compared.value = wordDiff(left.text, right.text)
  } catch (cause) { branchError.value = cause instanceof Error ? cause.message : '版本对比失败' }
}

async function openProposal(item: CommunityProposal) {
  selectedProposal.value = item
  proposalComments.value = []
  proposalError.value = ''
  try {
    const current = await communityApi.proposal(item.contributionId)
    if (selectedProposal.value?.contributionId !== item.contributionId) return
    selectedProposal.value = current
    if (current.status === 'SUCCEEDED') {
      const page = await communityApi.proposalComments(item.contributionId)
      if (selectedProposal.value?.contributionId === item.contributionId) proposalComments.value = page.items
    }
  } catch (cause) { proposalError.value = cause instanceof Error ? cause.message : '提议读取失败' }
}

async function openProposalById(id: string) {
  tab.value = 'contribute'
  const existing = contributions.value.find(item => item.contributionId === id)
  if (existing) { await openProposal(existing); return }
  try {
    const proposal = await communityApi.proposal(id)
    if (proposal.topicId !== topicId) throw new Error('该提议不属于当前案例')
    await openProposal(proposal)
  } catch (cause) { proposalError.value = cause instanceof Error ? cause.message : '提议读取失败' }
}

async function sendProposalComment() {
  const id = selectedProposal.value?.contributionId
  const text = proposalComment.value.trim()
  if (!id || !text || commentBusy.value) return
  commentBusy.value = true
  try {
    const created = await communityApi.addProposalComment(id, text)
    if (selectedProposal.value?.contributionId === id) {
      proposalComments.value = [created, ...proposalComments.value]
      proposalComment.value = ''
    }
  } catch (cause) { proposalError.value = cause instanceof Error ? cause.message : '评论发送失败' }
  finally { commentBusy.value = false }
}

function startEdit() {
  const selection = window.getSelection()
  const paragraph = document.querySelector('[data-testid="community-case-text"]')
  originalSelection.value = paragraph?.contains(selection?.anchorNode ?? null) ? selection?.toString().trim() ?? '' : ''
  tab.value = 'contribute'
}

function reviseProposal(item: CommunityProposal) {
  revisesId.value = item.contributionId
  sourceCommentId.value = null
  proposalIntent.value = item.intent === 'FORK' ? 'FORK' : 'AMEND'
  proposalTitle.value = item.title ?? ''
  contributionText.value = item.text
  if (item.editedText) { editedText.value = item.editedText; editing.value = true }
  tab.value = 'contribute'
}

async function load() {
  loading.value = true; error.value = ''
  // A first visit always lands on the case home with the case information expanded.
  tab.value = 'home'
  caseInfoExpanded.value = true
  try {
    const [caseDetail, commentPage, reviewPage, ranking] = await Promise.all([
      communityApi.get(topicId),
      communityApi.comments(topicId),
      communityApi.reviews(topicId),
      communityApi.ranking({ limit: 100 }),
    ])
    detail.value = caseDetail
    comments.value = commentPage.items
    commentCursor.value = commentPage.nextCursor ?? null
    commentsHasMore.value = Boolean(commentPage.nextCursor)
    reviews.value = reviewPage.items
    reviewCursor.value = reviewPage.nextCursor ?? null
    rankRow.value = ranking.items.find(row => row.topicId === topicId) ?? null
    await refreshProgress()
    await loadBranches()
  } catch (cause) {
    error.value = cause instanceof Error ? cause.message : '社区详情加载失败，请重试'
  } finally { loading.value = false }
  if (typeof route.query.review === 'string' && detail.value) await openContributionReview(route.query.review)
  if (typeof route.query.proposal === 'string' && detail.value) {
    void openProposalById(route.query.proposal)
  }
}

function selectTab(next: Tab) {
  tab.value = next
  caseInfoExpanded.value = next === 'home'
  if (next !== 'home') void refreshProgress()
  if (next === 'discussion') {
    window.requestAnimationFrame(() => document.getElementById('discussion-section')?.scrollIntoView({ block: 'start' }))
    void scrollChatToBottom()
  }
}

async function scrollChatToBottom() {
  await nextTick()
  const element = chatStream.value
  if (element) element.scrollTop = element.scrollHeight
}

function collapseOnScroll() {
  if (tab.value !== 'discussion' || !caseInfoExpanded.value) return
  if (window.scrollY > 320) caseInfoExpanded.value = false
}

async function toggleLike() {
  if (!detail.value || likeBusy.value) return
  likeBusy.value = true
  try {
    const result = await communityApi.setLike(topicId, !detail.value.liked)
    detail.value = { ...detail.value, liked: result.active, likeCount: result.count }
  } catch (cause) {
    error.value = cause instanceof Error ? cause.message : '点赞操作失败，请重试'
  } finally { likeBusy.value = false }
}

async function sendComment(event?: KeyboardEvent) {
  if (event?.isComposing) return
  event?.preventDefault()
  const text = commentText.value.trim()
  if (!text || commentBusy.value || dictating.value) return
  commentBusy.value = true; commentError.value = ''
  try {
    const created = await communityApi.addComment(topicId, text)
    appendComment(created)
    commentText.value = ''
  } catch (cause) {
    commentError.value = cause instanceof Error ? cause.message : '评论发送失败，请重试'
  } finally { commentBusy.value = false }
}

function appendComment(created: CommentView) {
  if (disposed || comments.value.some(item => item.commentId === created.commentId)) return
  comments.value = [created, ...comments.value]
  if (detail.value) detail.value = { ...detail.value, commentCount: detail.value.commentCount + 1 }
  if (tab.value === 'discussion') void scrollChatToBottom()
}

async function sendVoiceComment(key: string, blob: Blob) {
  appendComment(await communityApi.addVoiceComment(topicId, key, blob))
}

function insertDictation(text: string) {
  insertAtCursor(text.trim().slice(0, 16000 - commentText.value.length))
}

function stopVoice() {
  if (!activeVoice.value) return
  activeVoice.value = undefined
  voicePlayer.value?.pause()
}

function voiceFailed() {
  if (!activeVoice.value) return
  stopVoice()
  commentError.value = '语音播放失败，请重试'
}

async function playVoice(comment: CommentView) {
  const player = voicePlayer.value
  const wasPlaying = activeVoice.value === comment.commentId
  stopVoice()
  if (!player || wasPlaying) return
  commentError.value = ''
  activeVoice.value = comment.commentId
  player.src = apiUrl(`/cases/${topicId}/comments/${comment.commentId}/voice`)
  try { await player.play() }
  catch (cause) {
    if (activeVoice.value === comment.commentId && !(cause instanceof DOMException && cause.name === 'AbortError')) {
      voiceFailed()
    }
  }
}

async function loadMoreComments() {
  if (!commentCursor.value || commentsLoading.value) return
  commentsLoading.value = true
  try {
    const page = await communityApi.comments(topicId, commentCursor.value)
    comments.value = [...comments.value, ...page.items]
    commentCursor.value = page.nextCursor ?? null
    commentsHasMore.value = Boolean(page.nextCursor)
  } catch (cause) {
    commentError.value = cause instanceof Error ? cause.message : '更多讨论加载失败，请重试'
  } finally { commentsLoading.value = false }
}

function forwardComment(comment: CommentView) {
  sourceCommentId.value = comment.commentId
  contributionText.value = comment.text
  contributionError.value = ''
  tab.value = 'contribute'
}

async function openCommentMenu(comment: CommentView, event: MouseEvent | KeyboardEvent) {
  commentMenu.value = undefined
  if (comment.authorId !== myId.value) return
  const target = event.currentTarget as HTMLElement
  const rect = target.getBoundingClientRect()
  const mouse = event instanceof MouseEvent && (event.clientX || event.clientY)
  const menu = { comment, target, x: mouse ? event.clientX : rect.left, y: mouse ? event.clientY : rect.bottom }
  commentMenu.value = menu
  await nextTick()
  const button = menuButton.value
  if (commentMenu.value?.target !== target || !button) return
  const bounds = button.getBoundingClientRect()
  commentMenu.value = {
    ...menu,
    x: Math.max(0, Math.min(menu.x, window.innerWidth - bounds.width - 8)),
    y: Math.max(0, Math.min(menu.y, window.innerHeight - bounds.height - 8)),
  }
  button.focus({ preventScroll: true })
}

function dismissCommentMenu(event?: Event) {
  if (event?.type === 'pointerdown' && menuButton.value?.contains(event.target as Node)) return
  commentMenu.value = undefined
}

function escapeCommentMenu() {
  commentMenu.value?.target.focus({ preventScroll: true })
  dismissCommentMenu()
}

function toggleContributionRef(id: string) {
  contributionRefs.value = contributionRefs.value.includes(id)
    ? contributionRefs.value.filter(value => value !== id)
    : [...contributionRefs.value, id]
}

async function submitContribution() {
  const text = contributionText.value.trim()
  if (!detail.value || !text || contributionBusy.value) return
  contributionBusy.value = true; contributionError.value = ''
  try {
    const created = await communityApi.contribute(topicId, {
      baseVersionId: detail.value.versionId,
      text,
      ...(activeBranch.value ? { branchId: activeBranch.value.branchId, intent: proposalIntent.value } : {}),
      ...(activeBranch.value?.headRevisionId ? { baseRevisionId: activeBranch.value.headRevisionId } : {}),
      ...(proposalTitle.value ? { title: proposalTitle.value } : {}),
      ...(proposalCategory.value ? { category: proposalCategory.value } : {}),
      ...(proposalReason.value ? { reason: proposalReason.value } : {}),
      ...(originalSelection.value ? { selection: originalSelection.value } : {}),
      ...(editing.value && editedText.value ? { editedText: editedText.value } : {}),
      ...(revisesId.value ? { revisesId: revisesId.value } : {}),
      ...(jointIds.value.length ? { jointIds: jointIds.value } : {}),
      ...(revisionSource.value ? { sourceRevisionId: revisionSource.value } : {}),
      ...(sourceUrl.value ? { sources: [{ type: 'LINK', quote: proposalReason.value || '志愿者补充来源', url: sourceUrl.value }] } : {}),
      sourceRefs: contributionRefs.value,
      ...(sourceCommentId.value ? { sourceCommentId: sourceCommentId.value } : {}),
      requestKey: newRequestKey(),
    })
    contributionStatus.value = created.status
    contributionId.value = created.contributionId
    contributionText.value = ''
    contributionRefs.value = []
    sourceCommentId.value = null
    revisesId.value = undefined; revisionSource.value = undefined
    proposalTitle.value = ''; proposalReason.value = ''; sourceUrl.value = ''; originalSelection.value = ''; editing.value = false
    editedText.value = ''; jointIds.value = []; proposalIntent.value = 'AMEND'
    await refreshProgress()
  } catch (cause) {
    contributionError.value = cause instanceof Error ? cause.message : '建议提交失败，请重试'
  } finally { contributionBusy.value = false }
}

function scheduleProgressRefresh() {
  clearTimeout(progressTimer)
  if (!disposed && contributions.value.some(item =>
    ['QUEUED', 'RUNNING'].includes(item.status) && item.jobStatus !== null
    && !['FAILED', 'CANCELLED'].includes(item.jobStatus))) {
    progressTimer = setTimeout(() => { void refreshProgress() }, 3000)
  }
}

async function refreshProgress() {
  if (progressBusy.value || disposed) return
  progressBusy.value = true; progressError.value = ''
  try {
    const [contributionPage, reviewPage] = await Promise.all([
      communityApi.contributions(topicId), communityApi.reviews(topicId),
    ])
    if (disposed) return
    contributions.value = contributionPage.items
    contributionCursor.value = contributionPage.nextCursor ?? null
    reviews.value = reviewPage.items
    reviewCursor.value = reviewPage.nextCursor ?? null
    const submitted = contributionPage.items.find(item => item.contributionId === contributionId.value)
    if (submitted) contributionStatus.value = submitted.status
  } catch (cause) {
    progressError.value = cause instanceof Error ? cause.message : '处理进度读取失败，请重试'
  } finally {
    progressBusy.value = false
    scheduleProgressRefresh()
  }
}

async function loadMoreContributions() {
  if (!contributionCursor.value || progressBusy.value) return
  progressBusy.value = true
  try {
    const page = await communityApi.contributions(topicId, contributionCursor.value)
    contributions.value = [...contributions.value, ...page.items]
    contributionCursor.value = page.nextCursor ?? null
  } catch (cause) {
    progressError.value = cause instanceof Error ? cause.message : '更多建议读取失败，请重试'
  } finally { progressBusy.value = false }
}

async function loadMoreReviews() {
  if (!reviewCursor.value || reviewsLoading.value) return
  reviewsLoading.value = true
  try {
    const page = await communityApi.reviews(topicId, undefined, reviewCursor.value)
    reviews.value = [...reviews.value, ...page.items]
    reviewCursor.value = page.nextCursor ?? null
  } catch (cause) {
    voteError.value = cause instanceof Error ? cause.message : '更多评议读取失败，请重试'
  } finally { reviewsLoading.value = false }
}

async function openContributionReview(reviewId: string, refresh = false) {
  voteError.value = ''
  tab.value = 'reviews'
  try {
    if (refresh || !reviews.value.some(item => item.reviewId === reviewId)) {
      const review = await communityApi.review(reviewId)
      if (disposed) return
      if (review.topicId && review.topicId !== topicId) throw new Error('该评议不属于当前案例')
      reviews.value = reviews.value.some(item => item.reviewId === reviewId)
        ? reviews.value.map(item => item.reviewId === reviewId ? review : item)
        : [review, ...reviews.value]
    }
    const target = reviews.value.find(item => item.reviewId === reviewId)
    const branch = branches.value.find(item => item.branchId === (target?.draftBranchId ?? target?.branchId))
    if (branch && branch.branchId !== activeBranch.value?.branchId) await chooseBranch(branch)
    await nextTick()
    document.getElementById(`community-review-${reviewId}`)?.scrollIntoView({ block: 'start' })
  } catch (cause) {
    voteError.value = cause instanceof Error ? cause.message : '评议读取失败，请重试'
  }
}

async function castVote(review: ReviewView, position: Vote) {
  if (voteBusy.value || review.status !== 'OPEN') return
  voteBusy.value = review.reviewId; voteError.value = ''
  try {
    const updated = review.myVote === position
      ? await communityApi.withdrawVote(review.reviewId, review.frozenHash)
      : await communityApi.vote(review.reviewId, { frozenHash: review.frozenHash, position })
    reviews.value = reviews.value.map(item => (item.reviewId === updated.reviewId ? updated : item))
    if (updated.applicationStatus === 'APPLIED') { void loadBranches(); void refreshPlayable() }
  } catch (cause) {
    voteError.value = cause instanceof Error ? cause.message : '投票操作失败，请重试'
  } finally { voteBusy.value = null }
}

function diffSegments(review: ReviewView, index: number): { collapsed: DiffSegment[]; full: DiffSegment[]; expandable: boolean } {
  const item = review.diff[index]
  const full = wordDiff(item.before, item.after)
  const changed = full.some(segment => segment.type !== 'same')
  const expandable = changed && full.reduce((total, segment) => total + segment.text.length, 0) > 160
  return { collapsed: expandable ? condenseSegments(full) : full, full, expandable }
}

function diffKey(review: ReviewView, index: number) { return `${review.reviewId}-${index}` }
function toggleDiff(key: string) { expandedDiffs.value = { ...expandedDiffs.value, [key]: !expandedDiffs.value[key] } }

function scopeText(scope: string) {
  if (scope === 'CASE') return '案例范围'
  if (scope === 'PUBLIC') return '公开范围'
  if (scope === 'TEACHING') return '教学演练范围'
  return scope
}

function evidenceTypeText(type: string) {
  return { DOCUMENT: '文档', LINK: '新闻链接', TESTIMONY: '当事人陈述', TEACHING: '教学材料' }[type] ?? type
}

onMounted(() => {
  void load()
  void refreshPlayable()
  window.addEventListener('scroll', collapseOnScroll, { passive: true })
  window.addEventListener('scroll', dismissCommentMenu, true)
  window.addEventListener('pointerdown', dismissCommentMenu)
  window.addEventListener('resize', dismissCommentMenu)
})
watch(tab, next => {
  if (next === 'discussion') return
  dismissCommentMenu()
  stopVoice()
  dictating.value = false
  sendingVoice.value = false
})
watch(() => route.query.review, reviewId => {
  if (!loading.value && typeof reviewId === 'string') void openContributionReview(reviewId)
})
onBeforeUnmount(() => {
  disposed = true
  clearTimeout(progressTimer)
  window.removeEventListener('scroll', collapseOnScroll)
  window.removeEventListener('scroll', dismissCommentMenu, true)
  window.removeEventListener('pointerdown', dismissCommentMenu)
  window.removeEventListener('resize', dismissCommentMenu)
})
</script>

<template>
  <div class="home-layout case-page" data-testid="community-detail">
    <RouterLink to="/community" class="community-back">返回志愿者社区</RouterLink>
    <p v-if="loading" class="loading-state motion-pending" data-testid="community-detail-loading" role="status">正在读取案例…</p>
    <section v-else-if="error && !detail" class="load-error" data-testid="community-detail-error" role="alert">
      <p>{{ error }}</p>
      <button class="button button-primary" data-testid="community-detail-retry" @click="load">重新读取</button>
    </section>

    <template v-else-if="detail">
      <header class="case-hero">
        <div class="case-hero-main">
          <p class="case-kicker">{{ category }} · 完整度 ★{{ detail.stars ?? '—' }}</p>
          <h1 data-testid="community-case-title">{{ detail.stats?.title ?? category }}</h1>
          <p v-if="detail.unsourced" class="unsourced-note" data-testid="community-unsourced">
            <strong class="unsourced-badge">无来源</strong> 未核实事实，仅社区讨论
          </p>
          <div class="hero-stats">
            <button class="like-button" :class="{ liked: detail.liked }" :aria-pressed="detail.liked" :disabled="likeBusy"
              data-testid="community-like" @click="toggleLike">
              <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M7 22V10l5-8 1.4 1.4a2 2 0 0 1 .6 1.7L13 10h6a2 2 0 0 1 2 2.3l-1.2 7A2 2 0 0 1 17.8 22H7Zm0 0H3V10h4" /></svg>
              <span data-testid="community-like-count">{{ detail.likeCount }}</span>
            </button>
            <span class="stat" data-testid="community-comment-count">评论 <strong>{{ detail.commentCount }}</strong></span>
            <span class="stat" data-testid="community-heat">热度 <strong>{{ heat }}</strong></span>
            <span class="stat" data-testid="community-rank">排名 <strong>{{ rank }}</strong></span>
          </div>
        </div>
        <div class="branch-context">
          <label v-if="branches.length">当前分支
            <select :value="activeBranch?.branchId" @change="event => { const branch = branches.find(item => item.branchId === (event.target as HTMLSelectElement).value); if (branch) void chooseBranch(branch) }">
              <option v-for="branch in branches" :key="branch.branchId" :value="branch.branchId">{{ branch.name }}{{ branch.status === 'DRAFT' ? '（草稿）' : '' }}</option>
            </select>
          </label>
          <p v-if="activeBranch" class="branch-meta">
            <span v-if="activeBranch.status === 'SUSPENDED'">分支暂停</span>
            <span v-else-if="activeBranch.status === 'DRAFT'">分支待确认</span>
            <span v-else-if="currentRevision">社区版本 {{ currentRevision.revisionNo }}</span>
            <span v-if="detail.stats">{{ detail.stats.participantCount }} 人参与</span>
          </p>
          <p v-else class="branch-meta">准入版本 {{ detail.versionId }}</p>
          <p v-if="branchError" class="inline-error" role="alert">{{ branchError }} <button class="text-button" @click="loadBranches">重新读取分支</button></p>
          <div v-if="tab === 'home'" class="case-actions">
            <RouterLink v-if="playable" class="button button-primary" :to="{ path: '/configuration', query: { communityTopic: topicId } }">体验这条案例</RouterLink>
            <button v-if="pendingReviews" class="button button-primary" @click="selectTab('reviews')">待我投票（{{ pendingReviews }}）</button>
            <button class="button button-light" data-testid="community-join-discussion" @click="selectTab('discussion')">参与讨论</button>
            <button class="button button-light" data-testid="community-go-contribute" @click="selectTab('contribute')">补充与纠错</button>
          </div>
        </div>
      </header>

      <nav class="community-tabs" role="tablist" aria-label="案例分区">
        <button v-for="item in tabItems" :key="item.key" class="tab-button" :class="{ active: tab === item.key || tab === 'reviews' && item.key === 'contribute' }"
          role="tab" :aria-selected="tab === item.key || tab === 'reviews' && item.key === 'contribute'" :data-testid="item.testid" @click="selectTab(item.key)">{{ item.label }}</button>
      </nav>

      <section v-show="tab === 'home'" class="tab-panel case-overview" data-testid="community-panel-home">
        <section class="configuration-section" data-testid="community-case-info">
          <div class="section-heading">
            <h2>案例信息</h2>
            <button class="text-button" data-testid="community-case-info-toggle" @click="caseInfoExpanded = !caseInfoExpanded">
              {{ caseInfoExpanded ? '收起' : '展开' }}
            </button>
          </div>
          <div v-show="caseInfoExpanded" class="case-info-body">
            <p><strong>诈骗场景：</strong>{{ category }}</p>
            <p><strong>完整度：</strong>★{{ detail.stars ?? '—' }}（{{ detail.reviewVerdict }}）</p>
            <p><strong>固定版本：</strong>{{ detail.versionId }} · 已脱敏来源 {{ detail.sources.length }} 条</p>
            <p v-if="detail.missing.length"><strong>材料缺口：</strong>{{ detail.missing.join('；') }}</p>
            <p v-if="currentRevision && activeBranch?.status === 'ACTIVE'" class="status-hint" data-testid="community-published">
              当前为社区版本 #{{ currentRevision.revisionId }}，来自评议 #{{ currentRevision.reviewId }}。
              <span v-if="currentRevision.availableModes.length">含用于{{ currentRevision.availableModes.map(applicableModeText).join('、') }}的教学内容。</span>
            </p>
            <p v-else-if="detail.published && !activeBranch" class="status-hint" data-testid="community-published">当前发布内容来自评议 #{{ detail.published.reviewId }}，已通过新一轮集体投票。</p>
            <p class="case-body" data-testid="community-case-text">{{ caseText }}</p>
            <button class="text-button" @click="startEdit">发起修改（可先选中正文）</button>
            <button v-for="review in branchReviews.filter(item => item.action === 'INITIAL')" :key="review.reviewId"
              class="text-button" @click="openContributionReview(review.reviewId)">查看初始案例确认</button>
            <details v-if="caseText !== detail.text"><summary>查看最初准入的脱敏稿</summary><p class="case-body">{{ detail.text }}</p></details>
          </div>
        </section>

        <aside class="case-evidence" aria-label="案例来源与证据">
          <section v-if="newsLinks.length" class="configuration-section" data-testid="community-news">
            <h2>新闻链接</h2>
            <p class="field-help">仅展示服务端确认可公开的新闻原文链接；其它链接不会自动放开。</p>
            <ul class="news-list">
              <li v-for="link in newsLinks" :key="link.id">
                <a :href="link.url!" target="_blank" rel="noopener noreferrer" data-testid="community-news-link">{{ link.quote || link.url }}</a>
              </li>
            </ul>
          </section>

          <section class="configuration-section" data-testid="community-other-evidence">
            <h2>其他证据</h2>
            <p class="field-help">社区只接收处理过的摘录：聊天截图保留能说明案情的对话，并遮盖姓名、头像、账号等可识别信息；接口不提供原图或原文件。</p>
            <ul v-if="otherEvidence.length" class="evidence-list">
              <li v-for="source in otherEvidence" :key="source.id" data-testid="community-evidence-item">
                <span class="evidence-type">{{ evidenceTypeText(source.type) }}</span>
                <p>{{ source.quote }}</p>
              </li>
            </ul>
            <p v-else class="field-help" data-testid="community-evidence-gap">
              本条案例暂无来源，未核实事实，仅社区讨论；如补充了可核实的材料，会再进入检查与评议。
            </p>
          </section>
        </aside>
      </section>

      <section v-show="tab === 'discussion'" id="discussion-section" class="tab-panel" data-testid="community-panel-discussion">
        <section class="configuration-section chat-shell">
          <div class="section-heading"><h2>讨论</h2><span class="quiet-label">群聊风格 · 最新在最下方</span></div>
          <p class="field-help">右键自己的消息可转为补充或纠错。</p>
          <button v-if="commentsHasMore" class="button button-light chat-more" :disabled="commentsLoading" data-testid="community-comments-more" @click="loadMoreComments">
            {{ commentsLoading ? '正在加载…' : '加载更早讨论' }}
          </button>
          <div ref="chatStream" class="chat-stream" data-testid="community-chat-stream">
            <audio v-if="tab === 'discussion'" ref="voicePlayer" preload="none" @ended="stopVoice" @error="voiceFailed"></audio>
            <p v-if="!comments.length" class="chat-empty" data-testid="community-comments-empty">还没有评论，来发第一条讨论。</p>
            <div v-for="comment in chatMessages" :key="comment.commentId" class="chat-row" :class="{ mine: comment.authorId === myId }" data-testid="community-comment">
              <span class="chat-avatar" aria-hidden="true">{{ comment.authorId === myId ? '我' : (comment.authorUsername?.[0] || '志') }}</span>
              <div class="chat-main">
                <div class="chat-meta">
                  <span>{{ comment.authorId === myId ? '我' : (comment.authorUsername || '志愿者') }}</span>
                  <time>{{ formatShanghai(comment.createdAt) }}</time>
                </div>
                <div class="chat-bubble" :class="{ 'chat-bubble-voice': comment.durationMs }"
                  :tabindex="comment.authorId === myId ? 0 : undefined" data-testid="community-comment-bubble"
                  @contextmenu.prevent="openCommentMenu(comment, $event)"
                  @keydown.shift.f10.prevent="openCommentMenu(comment, $event)">
                  <ChatVoiceBubble v-if="comment.durationMs" :duration-ms="comment.durationMs"
                    :own="comment.authorId === myId" :unplayed="false" :active="activeVoice === comment.commentId"
                    :playing="activeVoice === comment.commentId" :disabled="false" @toggle="playVoice(comment)" />
                  <p v-else @mousedown.left.prevent>{{ comment.text }}</p>
                </div>
              </div>
            </div>
          </div>
          <Teleport to="body">
            <button v-if="commentMenu" ref="menuButton" type="button" class="button discussion-context-action"
              :style="{ left: commentMenu.x + 'px', top: commentMenu.y + 'px' }"
              data-testid="community-forward" @keydown.esc.prevent="escapeCommentMenu" @blur="dismissCommentMenu()"
              @click="forwardComment(commentMenu.comment)">转为补充或纠错</button>
          </Teleport>
          <div class="chat-composer">
            <div class="chat-compose-row">
              <textarea ref="commentInput" v-model="commentText" rows="3" maxlength="16000" :readonly="commentBusy"
                placeholder="写下你的讨论或线索（请勿填写电话号码、住址等个人信息）"
                data-testid="community-comment-input" @keydown.enter.exact="sendComment" />
              <div class="chat-send-actions">
                <VoiceRecorder v-if="tab === 'discussion'" compact purpose="DISCUSSION" label="语音输入"
                  :max-seconds="60" :show-result="false" :disabled="sendingVoice || commentBusy"
                  @activity="dictating = $event" @transcribed="insertDictation" />
                <button class="button button-primary" :disabled="commentBusy || dictating || !commentText.trim()"
                  data-testid="community-comment-submit" @click="sendComment()">
                  {{ commentBusy ? '正在发送…' : '发送' }}
                </button>
              </div>
            </div>
            <div v-if="tab === 'discussion'" class="chat-compose-voice">
              <ChatVoiceButton idle-label="发送语音" :send="sendVoiceComment" :disabled="dictating" @activity="sendingVoice = $event" />
            </div>
            <p class="field-help chat-compose-hint">Enter 发送，Shift+Enter 换行；讨论不会自动送给 AI。</p>
            <p v-if="commentError" class="inline-error" data-testid="community-comment-error" role="alert">{{ commentError }}</p>
          </div>
        </section>
      </section>

      <nav v-show="tab === 'contribute' || tab === 'reviews'" class="case-work-nav" aria-label="共同创作分区">
        <button class="text-button" :aria-pressed="tab === 'contribute'" @click="selectTab('contribute')">提议与进度</button>
        <button class="text-button" :aria-pressed="tab === 'reviews'" data-testid="community-tab-reviews" @click="selectTab('reviews')">评议与投票</button>
      </nav>

      <section v-show="tab === 'contribute'" class="tab-panel" data-testid="community-panel-contribute">
        <section class="configuration-section">
          <h2>补充与纠错</h2>
          <p class="field-help" data-testid="community-contribution-hint">
            案例少了什么，或哪里写错了？请指出对应内容并说明依据。提交建议不会直接修改原案例。
          </p>
          <p v-if="sourceCommentId" class="quiet-label" data-testid="community-forward-note">来自本人讨论消息，请填写或完善补充说明。</p>
          <label class="field-label">建议内容</label>
          <textarea v-model="contributionText" rows="5" maxlength="16000" placeholder="说明补充或更正的事实、依据和适用范围"
            data-testid="community-contribution-input" />
          <div v-if="activeBranch" class="proposal-fields">
            <label>提议动作 <select v-model="proposalIntent">
              <option value="AMEND">修改当前分支</option>
              <option value="FORK" :disabled="!activeBranch.headRevisionId">另开方向</option>
              <option value="QUESTION">提出疑问</option>
            </select></label>
            <label>标题 <input v-model.trim="proposalTitle" maxlength="120" placeholder="留空时取建议开头" /></label>
            <label>内容类型 <select v-model="proposalCategory"><option value="">自动判断</option><option>事实纠错</option><option>来源补充</option><option>人物背景</option><option>情节与心理活动</option><option>文字优化</option><option>提出疑问</option></select></label>
            <label>理由 <input v-model.trim="proposalReason" maxlength="2000" /></label>
            <label>公开来源网址 <input v-model.trim="sourceUrl" type="url" /></label>
            <p v-if="originalSelection">选段：{{ originalSelection }}</p>
            <p v-if="revisionSource">参考历史版本 #{{ revisionSource }}</p>
            <label><input v-model="editing" type="checkbox" @change="() => { if (editing && !editedText) editedText = caseText }" />直接编辑全文</label>
            <label v-if="editing">修改后的全文 <textarea v-model="editedText" rows="8" maxlength="16000" /></label>
            <details v-if="contributions.filter(item => item.status === 'SUCCEEDED' && item.branchId === activeBranch?.branchId).length >= 2">
              <summary>联合整理已有提议</summary>
              <label v-for="item in contributions.filter(item => item.status === 'SUCCEEDED' && item.branchId === activeBranch?.branchId)" :key="item.contributionId">
                <span><input v-model="jointIds" type="checkbox" :value="item.contributionId" />{{ item.title ?? item.text.slice(0,40) }}</span>
              </label>
              <p class="field-help">选中至少两项。新提议会保留各自署名。</p>
            </details>
          </div>
          <fieldset v-if="detail.sources.length" class="refs-fieldset">
            <legend>引用本案例的脱敏来源（可选）</legend>
            <label v-for="source in detail.sources" :key="source.id" class="ref-option">
              <input type="checkbox" :checked="contributionRefs.includes(source.id)" :value="source.id"
                :data-testid="`community-contribution-ref-${source.id}`" @change="toggleContributionRef(source.id)" />
              <span>{{ source.quote }}</span>
            </label>
          </fieldset>
          <button class="button button-primary" :disabled="contributionBusy || !contributionText.trim()" data-testid="community-contribution-submit" @click="submitContribution">
            {{ contributionBusy ? '正在提交…' : '建议补充或纠错' }}
          </button>
          <p v-if="contributionError" class="inline-error" data-testid="community-contribution-error" role="alert">{{ contributionError }}</p>
          <p v-if="contributionStatus" class="status-hint" data-testid="community-contribution-status" role="status">
            建议 #{{ contributionId }} 已记录（{{ contributionStatus }}）：{{ contributionStatusText(contributionStatus) }}。
            具体进度和生成的评议见下方记录；AI 未生成具体候选时不会新增评议。
          </p>
        </section>
      </section>

      <section v-show="tab === 'reviews'" class="tab-panel" data-testid="community-panel-reviews">
        <section class="configuration-section">
          <div class="section-heading"><h2>固定版本评议</h2><span class="quiet-label">事实与教学改编分别投票</span></div>
          <p class="field-help">评议至少开放 24 小时。每项单独计票，可在开放期内改票或撤票。</p>
          <p v-if="voteError" class="inline-error" data-testid="community-vote-error" role="alert">{{ voteError }}</p>
          <p v-if="!branchReviews.length" class="field-help" data-testid="community-reviews-empty">当前分支还没有评议。AI 生成具体候选后，可以在这里查看并投票。</p>
          <article v-for="review in branchReviews" :id="`community-review-${review.reviewId}`" :key="review.reviewId" class="review-card" data-testid="community-review">
            <header class="review-head">
              <div>
                <span class="review-kind">{{ review.action === 'INITIAL' ? '初始案例确认' : review.action === 'FORK' ? '建立分支' : reviewKindText(review.kind) }}</span>
                <span class="quiet-label">评议 #{{ review.reviewId }}</span>
                <span class="review-status" :class="`status-${review.status.toLowerCase()}`">{{ reviewStatusText(review.status) }}</span>
                <span class="quiet-label">{{ scopeText(review.scope) }}</span>
              </div>
              <span v-if="review.kind === 'ADAPTATION'" class="mode-list">
                <span v-for="mode in review.applicableModes" :key="mode" class="mode-tag" data-testid="community-review-mode">{{ applicableModeText(mode) }}</span>
              </span>
            </header>
            <p v-if="review.unsourced" class="unsourced-note" data-testid="community-review-unsourced">
              <strong class="unsourced-badge">无来源</strong> 未核实事实，仅社区讨论
            </p>
            <p><strong>预期效果：</strong>{{ review.effect }}</p>
            <p v-if="review.applicationStatus === 'REVIEW_REQUIRED'" class="status-hint">基础版本已变化，保留本次票决。请在最新版本重新提交并评议。</p>
            <p v-if="review.status === 'OPEN' && review.forCount + review.againstCount < review.minVoters" class="field-help">
              还差 {{ review.minVoters - review.forCount - review.againstCount }} 名投票人。
            </p>
            <p v-if="review.applicationStatus === 'APPLIED' || review.publicationStatus === 'PUBLISHED'" class="status-hint" data-testid="community-review-published">
              {{ review.action === 'FORK' ? '分支已成立' : review.action === 'INITIAL' ? '初始案例已确认' : '修改已采纳' }}
              <button v-if="review.resultRevisionId" class="text-button" @click="showReviewVersions(review)">查看版本记录</button>
              <span v-if="review.resultRevisionId"> · 版本 #{{ review.resultRevisionId }}</span>
            </p>
            <p v-else-if="review.publicationStatus === 'BLOCKED' && !review.applicationStatus" class="inline-error">基础版本已变化，请重新提交评议。</p>
            <section v-if="review.assessment" class="review-verification" data-testid="community-review-verification">
              <h3>核验依据与争议</h3>
              <p><strong>{{ verificationText(review.assessment.verification) }}</strong> · {{
                review.assessment.searchStatus === 'FAILED' ? '联网检索失败' : review.assessment.searchStatus === 'NO_RESULTS' ? '未找到同案公开来源'
                : review.assessment.webSearched ? '已执行联网检索' : '未执行联网检索' }}</p>
              <p class="field-help">候选基础：{{ review.baseRevisionId ? `分支版本 #${review.baseRevisionId}` : review.assessment.baseReviewId
                ? `已发布评议 #${review.assessment.baseReviewId}` : `最初准入版本 ${review.versionId}` }}。</p>
              <p class="case-body">{{ review.assessment.summary }}</p>
              <ul v-if="review.assessment.webSources.length"><li v-for="source in review.assessment.webSources" :key="source.id"><a :href="source.url!" target="_blank" rel="noopener noreferrer">{{ source.quote }}</a></li></ul>
              <p v-if="review.assessment.disputes.length"><strong>待讨论的争议点：</strong></p>
              <ul v-if="review.assessment.disputes.length"><li v-for="(dispute,index) in review.assessment.disputes" :key="index">{{ dispute }}</li></ul>
              <p class="field-help">核验是辅助判断。请核对修改及依据后投票，新候选不继承旧版本的票。</p>
            </section>
            <p v-if="review.action === 'INITIAL'" class="case-body">{{ review.candidateText }}</p>
            <details v-else-if="review.candidateText" data-testid="community-review-candidate"><summary>查看归并后的完整候选案例</summary><p class="case-body">{{ review.candidateText }}</p></details>
            <p class="field-help">
              开放于 {{ formatShanghai(review.openedAt) }} · 可结算于 {{ formatShanghai(review.eligibleAt) }} ·
              门槛：{{ review.minVoters }} 人 / {{ review.minPercent }}% · {{ review.forCount }} 赞成 · {{ review.againstCount }} 反对
            </p>
            <details v-if="review.evidence.length" class="review-evidence">
              <summary>脱敏证据摘录（{{ review.evidence.length }} 条）</summary>
              <ul><li v-for="source in review.evidence" :key="source.id">{{ evidenceTypeText(source.type) }}：{{ source.quote }}</li></ul>
            </details>
            <div v-if="review.diff.length" class="diff-block" data-testid="community-review-diff">
              <h3>变更对照</h3>
              <div v-for="(item, index) in review.diff" :key="`${review.reviewId}-${index}`" class="diff-item">
                <p class="diff-field">{{ item.field }}</p>
                <div class="review-comparison" data-testid="community-review-comparison">
                  <section><h4>修改前</h4><p>{{ item.before || '（原文无此内容）' }}</p></section>
                  <section><h4>候选修改后</h4><p>{{ item.after || '（删除此内容）' }}</p></section>
                </div>
                <p class="diff-line">
                  <template v-for="(segment, position) in (expandedDiffs[diffKey(review, index)] ? diffSegments(review, index).full : diffSegments(review, index).collapsed)" :key="position">
                    <del v-if="segment.type === 'del'" class="diff-del" data-testid="community-diff-del">{{ segment.text }}</del>
                    <ins v-else-if="segment.type === 'ins'" class="diff-ins" data-testid="community-diff-ins">{{ segment.text }}</ins>
                    <span v-else>{{ segment.text }}</span>
                  </template>
                </p>
                <button v-if="diffSegments(review, index).expandable" class="text-button" data-testid="community-diff-toggle"
                  @click="toggleDiff(diffKey(review, index))">{{ expandedDiffs[diffKey(review, index)] ? '收起为变化点' : '展开全文对照' }}</button>
              </div>
            </div>
            <div class="vote-row">
              <button class="vote-button" :class="{ selected: review.myVote === 'FOR' }" :disabled="review.status !== 'OPEN' || voteBusy === review.reviewId"
                data-testid="community-vote-for" @click="castVote(review, 'FOR')">赞成</button>
              <button class="vote-button" :class="{ selected: review.myVote === 'AGAINST' }" :disabled="review.status !== 'OPEN' || voteBusy === review.reviewId"
                data-testid="community-vote-against" @click="castVote(review, 'AGAINST')">反对</button>
              <span class="field-help" data-testid="community-my-vote">
                {{ review.myVote ? `你已投${review.myVote === 'FOR' ? '赞成' : '反对'}，再点一次可撤票` : '你尚未投票' }}
              </span>
            </div>
          </article>
          <button v-if="reviewCursor" class="button button-light" :disabled="reviewsLoading" data-testid="community-reviews-more" @click="loadMoreReviews">加载更早评议</button>
        </section>
      </section>

      <section v-show="tab === 'contribute' || tab === 'reviews'" class="configuration-section tab-panel" data-testid="community-contributions">
        <div class="section-heading">
          <h2>提议记录</h2>
          <button class="text-button" :disabled="progressBusy" data-testid="community-progress-refresh" @click="refreshProgress">
            {{ progressBusy ? '正在刷新…' : '刷新处理进度与评议' }}
          </button>
        </div>
        <p class="field-help">生成候选后，可以从对应提议进入评议。</p>
        <p v-if="progressError" class="inline-error" data-testid="community-progress-error" role="alert">{{ progressError }}</p>
        <p v-if="proposalError" class="inline-error" role="alert">{{ proposalError }}</p>
        <p v-if="!contributions.length && !progressError" class="field-help" data-testid="community-contributions-empty">还没有补充或纠错建议。</p>
        <label>提议状态 <select v-model="proposalFilter"><option value="">全部</option><option value="DISCUSSING">讨论中</option><option value="OPEN">投票中</option><option value="ADOPTED">已采纳</option><option value="REJECTED">未采纳</option></select></label>
        <label>作者编号 <input v-model="authorFilter" /></label>
        <article v-for="item in visibleContributions" :key="item.contributionId" class="review-card" data-testid="community-contribution">
          <button class="text-button" @click="openProposal(item)">{{ item.title ?? '查看提议详情' }}</button>
          <p class="quiet-label">建议 #{{ item.contributionId }} · {{ item.authorId === myId ? '我' : `志愿者 ${item.authorId}` }} · {{ formatShanghai(item.createdAt) }} · 基础版本 {{ item.versionId }}</p>
          <p class="case-body" data-testid="community-contribution-text">{{ item.text }}</p>
          <p class="status-hint" data-testid="community-contribution-progress">{{ contributionProgressText(item) }}</p>
          <button v-for="reviewId in item.reviewIds" :key="reviewId" class="text-button" data-testid="community-contribution-review" @click="openContributionReview(reviewId)">查看评议 #{{ reviewId }}</button>
        </article>
        <article v-if="selectedProposal" class="review-card">
          <h3>{{ selectedProposal.title ?? '提议详情' }}</h3>
          <p>{{ selectedProposal.text }}</p><p v-if="selectedProposal.reason">{{ selectedProposal.reason }}</p>
          <p v-if="selectedProposal.processingNote" class="field-help">{{ selectedProposal.processingNote }}</p>
          <details v-if="selectedProposal.editedText"><summary>提交的完整改稿</summary><p class="case-body">{{ selectedProposal.editedText }}</p></details>
          <ul v-if="selectedProposal.sources?.length"><li v-for="source in selectedProposal.sources" :key="source.id">
            <a v-if="source.url" :href="source.url" target="_blank" rel="noopener noreferrer">{{ source.quote }}</a><span v-else>{{ source.quote }}</span>
          </li></ul>
          <button v-if="selectedProposal.authorId === myId" class="text-button" @click="reviseProposal(selectedProposal)">修订提议</button>
          <button v-for="relatedId in selectedProposal.relatedIds" :key="relatedId" class="text-button" @click="openProposalById(relatedId)">查看关联提议 #{{ relatedId }}</button>
          <div v-if="selectedProposal.status === 'SUCCEEDED'">
            <h4>提议讨论</h4>
            <p v-for="item in proposalComments" :key="item.commentId" class="discussion-text">
              {{ item.authorId === myId ? '我' : (item.authorUsername || '志愿者') }} · {{ item.text }}
            </p>
            <form @submit.prevent="sendProposalComment">
              <label>评论或补充依据 <textarea v-model="proposalComment" rows="2" maxlength="16000" /></label>
              <button class="button button-light" :disabled="commentBusy || !proposalComment.trim()">发表评论</button>
            </form>
          </div>
        </article>
        <button v-if="contributionCursor" class="button button-light" :disabled="progressBusy" data-testid="community-contributions-more" @click="loadMoreContributions">加载更早建议</button>
      </section>

      <section v-if="tab === 'branches'" class="configuration-section tab-panel">
        <h2>案例分支</h2>
        <ul class="branch-list">
          <li v-for="{ branch, depth } in branchTree" :key="branch.branchId" :style="{ paddingInlineStart: `${Math.min(depth, 4) * 16}px` }">
            <button class="text-button" @click="chooseBranch(branch); tab = 'home'">{{ branch.name }}</button>
            <span> {{ branch.status === 'ACTIVE' ? '正式' : branch.status === 'SUSPENDED' ? '暂停' : '草稿' }}</span>
            <p v-if="branch.parentRevisionId">从版本 #{{ branch.parentRevisionId }} 分出 · {{ branch.reason }}</p>
            <p>当前 {{ branch.headRevisionId ? '#' + branch.headRevisionId : '待确认' }} ·
              观看 {{ branch.watchRevisionId ? '#' + branch.watchRevisionId : '待适配' }} ·
              反向 {{ branch.reverseRevisionId ? '#' + branch.reverseRevisionId : '待适配' }}</p>
            <button v-if="branch.parentRevisionId && branch.headRevisionId" class="text-button"
              @click="compareLeft = branch.parentRevisionId; compareRight = branch.headRevisionId; tab = 'versions'; compareRevisions()">对比分叉前后</button>
          </li>
        </ul>
      </section>
      <section v-if="tab === 'versions'" id="community-versions" class="configuration-section tab-panel">
        <h2>版本记录</h2>
        <p v-if="!revisions.length">该分支还没有通过评议的版本。</p>
        <ol class="branch-list"><li v-for="revision in revisions" :id="`community-version-${revision.revisionId}`" :key="revision.revisionId">
          <strong>版本 {{ revision.revisionNo }}（#{{ revision.revisionId }}）</strong> · {{ formatShanghai(revision.createdAt) }}
          <p>{{ revision.summary }} <span v-if="revision.authors.length">· {{ revision.authors.join('、') }}</span></p>
          <p>{{ revision.availableModes.map(applicableModeText).join('、') }} {{ revision.missing.join('、') }}</p>
          <button class="text-button" @click="openContributionReview(revision.reviewId)">查看票决</button>
          <button class="text-button" @click="revisionSource = revision.revisionId; editedText = revision.text; editing = true; tab = 'contribute'">以此版本发起修改</button>
        </li></ol>
        <button v-if="revisionCursor && activeBranch" class="text-button" @click="loadMoreRevisions">加载更早版本</button>
        <form class="proposal-fields" @submit.prevent="compareRevisions">
          <label>起始版本编号 <input v-model.trim="compareLeft" inputmode="numeric" /></label>
          <label>比较版本编号 <input v-model.trim="compareRight" inputmode="numeric" /></label>
          <button class="button button-light">比较两个版本</button>
        </form>
        <p v-if="compared.length" class="diff-line"><span v-for="(part, i) in compared" :key="i"
          :class="{ 'diff-del': part.type === 'del', 'diff-ins': part.type === 'ins' }">{{ part.text }}</span></p>
      </section>

    </template>
    <CommunityNotices @open="notice => { if (notice.topicId === topicId) void openContributionReview(notice.reviewId, true) }" />
  </div>
</template>

<style scoped>
.proposal-fields { display:flex; flex-wrap:wrap; gap:12px; align-items:center; margin:12px 0; }
.proposal-fields label { display:grid; gap:4px; }
.proposal-fields label:has(textarea) { width:100%; }
.branch-list li { border-bottom:1px solid var(--border); padding:8px 0; }
.review-verification { padding:14px; margin:14px 0; background:var(--ice); border:1px solid var(--border); }
.review-comparison { display:grid; grid-template-columns:1fr 1fr; gap:12px; margin-bottom:12px; }
.review-comparison section { min-width:0; padding:12px; border:1px solid var(--border); }
.review-comparison h4 { margin:0 0 8px; }
.review-comparison p { white-space:pre-wrap; overflow-wrap:anywhere; max-height:300px; overflow-y:auto; line-height:1.7; margin:0; }
@media(max-width:700px) { .review-comparison { grid-template-columns:1fr; } }
.community-back { display:inline-block; margin-bottom:12px; font-size:14px; font-weight:700; }
.community-back:hover { text-decoration:underline; }
.case-hero { display:grid; grid-template-columns:minmax(0,1fr) minmax(16rem,24rem); gap:20px; padding:22px 24px; border-top:3px solid var(--navy); background:var(--surface); }
.case-hero h1 { margin:4px 0 10px; overflow-wrap:anywhere; }
.case-kicker { margin:0; color:var(--muted); font-size:13px; }
.branch-context { align-self:start; padding:14px 16px; background:var(--ice); border-left:3px solid var(--navy); }
.branch-context label { display:grid; gap:4px; font-weight:700; font-size:14px; }
.branch-context select { width:100%; min-width:0; padding:6px; border:1px solid var(--border); border-radius:4px; color:var(--ink); background:#fff; }
.branch-meta { display:flex; flex-wrap:wrap; gap:6px 14px; margin:8px 0; color:var(--muted); font-size:13px; }
.case-actions { display:flex; flex-wrap:wrap; gap:8px; margin-top:10px; }
.case-work-nav { display:flex; flex-wrap:wrap; gap:8px; margin-top:14px; }
.case-work-nav button { padding:8px 12px; border:1px solid var(--border); color:#254e70; background:var(--surface); }
.case-work-nav button[aria-pressed='true'] { background:var(--ice); border-color:var(--navy); color:var(--navy); font-weight:700; }
.case-overview { display:grid; grid-template-columns:minmax(0,1fr) minmax(16rem,22rem); gap:16px; align-items:start; }
.case-overview h2 { font-size:20px; }
.case-info-body .text-button { margin-right:12px; }
@media (max-width:800px) {
  .case-hero,.case-overview { grid-template-columns:minmax(0,1fr); }
  .case-hero { padding:16px; }
  .case-overview { gap:0; }
}
.hero-stats { display: flex; flex-wrap: wrap; gap: 14px; align-items: center; margin-top: 12px; }
.stat { color: var(--muted); font-size: 14px; }
.stat strong { color: var(--ink); font-variant-numeric: tabular-nums; }
.like-button { display: inline-flex; align-items: center; gap: 6px; border: 1px solid var(--border); background: var(--surface); border-radius: 999px; padding: 6px 12px; cursor: pointer; font-variant-numeric: tabular-nums; }
.like-button svg { width: 18px; height: 18px; fill: none; stroke: currentColor; stroke-width: 1.8; }
.like-button.liked { border-color: var(--navy); color: var(--navy); }
.like-button.liked svg { fill: currentColor; }
.community-tabs { display:flex; flex-wrap:wrap; gap:2px; border-bottom:1px solid var(--border); background:var(--surface); }
.tab-button { border: 0; background: transparent; padding: 10px 14px; cursor: pointer; color: var(--muted); border-bottom: 3px solid transparent; }
.tab-button.active { color: var(--navy); border-bottom-color: var(--navy); font-weight: 700; }
.tab-panel { margin-top: 14px; }
.case-info-body p { margin: 6px 0; }
.case-body { white-space: pre-wrap; overflow-wrap:anywhere; line-height: 1.75; border-left: 3px solid var(--ice-deep, #cfe0ec); padding-left: 12px; }
.news-list, .evidence-list { list-style: none; padding: 0; margin: 8px 0; display: grid; gap: 8px; }
.news-list a { color: var(--navy); text-decoration: underline; overflow-wrap: anywhere; }
.evidence-list li { border: 1px solid var(--border); border-radius: 4px; padding: 8px 10px; }
.evidence-type { display: inline-block; font-size: 12px; color: var(--muted); border: 1px solid var(--border); border-radius: 999px; padding: 1px 8px; margin-bottom: 4px; }
.comment-editor textarea, .tab-panel textarea { width: 100%; box-sizing: border-box; font: inherit; padding: 8px 10px; border: 1px solid var(--border); border-radius: 4px; }
.chat-shell { background: var(--surface); }
.chat-more { margin-bottom: 10px; }
.chat-stream { height: 420px; overflow-y: auto; padding: 12px 14px; border: 1px solid var(--border); border-radius: 6px; background: #f5f7f9; display: flex; flex-direction: column; gap: 12px; }
.chat-empty { color: var(--muted); margin: auto; font-size: 14px; }
.chat-row { display: flex; gap: 8px; align-items: flex-start; max-width: 88%; }
.chat-row.mine { align-self: flex-end; flex-direction: row-reverse; }
.chat-avatar { flex: none; width: 30px; height: 30px; border-radius: 4px; background: var(--ice-deep, #cfe0ec); color: var(--navy); font-size: 13px; display: inline-flex; align-items: center; justify-content: center; }
.chat-row.mine .chat-avatar { background: var(--navy); color: #fff; }
.chat-main { min-width: 0; }
.chat-meta { display: flex; gap: 10px; color: var(--muted); font-size: 12px; margin-bottom: 4px; }
.chat-row.mine .chat-meta { justify-content: flex-end; }
.chat-bubble { border: 1px solid var(--border); background: #fff; border-radius: 6px; padding: 8px 12px; }
.chat-row.mine .chat-bubble { background: #e8f0f7; border-color: #c9dceb; }
.chat-row, .discussion-text { cursor: default; user-select: none; caret-color: transparent; }
.chat-bubble p { margin: 0; white-space: pre-wrap; overflow-wrap: anywhere; line-height: 1.6; }
.chat-row .chat-bubble.chat-bubble-voice { padding: 0; border: 0; background: transparent; }
.discussion-context-action { position: fixed; z-index: 1000; border: 1px solid var(--border); background: var(--surface); box-shadow: 0 4px 14px #13223826; }
.discussion-context-action:hover, .discussion-context-action:focus-visible { background: #e8f0f7; }
.chat-composer { margin-top: 12px; border: 1px solid var(--border); border-radius: 6px; padding: 10px; background: var(--surface); }
.chat-compose-row { display: flex; flex-wrap: wrap; gap: 10px; align-items: flex-end; }
.chat-compose-row textarea { flex: 1 1 12rem; min-width: 0; resize: vertical; }
.chat-send-actions { display: flex; flex-wrap: wrap; gap: 8px; align-items: flex-start; justify-content: flex-end; margin-left: auto; min-width: 0; }
.chat-compose-row .button { flex: none; }
.chat-compose-voice { display: flex; flex-wrap: wrap; align-items: flex-start; gap: 10px; margin-top: 8px; }
.chat-compose-hint { margin: 6px 0 0; }
.comment-editor { display: grid; gap: 8px; margin: 8px 0 14px; }
.refs-fieldset { border: 1px solid var(--border); border-radius: 4px; margin: 10px 0; padding: 8px 12px; }
.ref-option { display: flex; gap: 8px; align-items: flex-start; font-size: 14px; margin: 6px 0; }
.ref-option span { overflow-wrap: anywhere; }
.review-card { border: 1px solid var(--border); border-radius: 4px; padding: 14px 16px; margin: 12px 0; background: var(--surface); }
.review-head { display: flex; flex-wrap: wrap; justify-content: space-between; gap: 8px; align-items: center; }
.review-kind { font-weight: 700; margin-right: 6px; }
.review-status { font-size: 12px; border-radius: 999px; padding: 1px 8px; border: 1px solid var(--border); margin-right: 6px; }
.status-open { color: #8a5a15; border-color: #c79a45; background: #fdf7e8; }
.status-passed { color: #1c5c34; border-color: #7dae8e; background: #eef7f0; }
.status-rejected, .status-superseded { color: #7a2c2c; border-color: #c99; background: #fbeeee; }
.mode-list { display: flex; gap: 6px; }
.mode-tag { font-size: 12px; border: 1px solid var(--border); border-radius: 999px; padding: 1px 8px; }
.review-evidence { margin: 8px 0; }
.diff-block { margin-top: 10px; }
.diff-block h3 { font-size: 14px; margin: 6px 0; }
.diff-field { font-size: 13px; color: var(--muted); margin: 8px 0 2px; }
.diff-line { line-height: 1.9; white-space: pre-wrap; overflow-wrap: anywhere; margin: 0; }
.diff-del { background: #f6dede; color: #7a2c2c; text-decoration: line-through; text-decoration-thickness: 1px; }
.diff-ins { background: #dff0e4; color: #1c5c34; text-decoration: none; }
.vote-row { display: flex; flex-wrap: wrap; gap: 10px; align-items: center; margin-top: 12px; }
.vote-button { border: 1px solid var(--border); background: var(--surface); border-radius: 4px; padding: 6px 18px; cursor: pointer; }
.vote-button.selected { background: var(--navy); color: #fff; border-color: var(--navy); }
.vote-button:disabled { cursor: not-allowed; opacity: 0.65; }
.inline-error { color: #7a2c2c; font-size: 13px; }
.status-hint { border-left: 3px solid #c79a45; background: #fdf7e8; padding: 6px 10px; font-size: 13px; }
</style>
