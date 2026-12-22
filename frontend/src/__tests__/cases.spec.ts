import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { defineComponent, h, nextTick } from 'vue'
import { createPinia, setActivePinia } from 'pinia'
import { casesApi, type CaseAssistDraft } from '../api/cases'
import { ApiError } from '../api/http'
import { useAuthStore } from '../stores/auth'
import SubmitCaseView from '../views/SubmitCaseView.vue'
import MyCasesView from '../views/MyCasesView.vue'
import CaseDetailView from '../views/CaseDetailView.vue'
import ReviseCaseView from '../views/ReviseCaseView.vue'

const sample = {
  topicId: '42', versionId: '23', category: 'TASK_REBATE' as const, text: '合成案例正文',
  reviewVerdict: 'REJECT' as const, stars: 2, missing: ['缺少来源'], questions: ['当时如何转账？'],
  visibility: 'RETURNED' as const, sources: [{ id: '1', type: 'TESTIMONY' as const, quote: '合成摘录' }],
  reportedAmountYuan: null,
}
const Blank = defineComponent({ template: '<div />' })
const VoiceRecorderStub = defineComponent({
  props: { text: { type: String, default: '' } },
  emits: ['update:text', 'transcribed', 'accepted'],
  setup(_, { emit }) {
    return () => h('button', {
      'data-testid': 'fake-voice',
      onClick: () => {
        emit('update:text', '来自录音的合成转写文字')
        emit('transcribed', '来自录音的合成转写文字')
        emit('accepted', '来自录音的合成转写文字', '77')
      },
    }, '模拟转写')
  },
})

function signedIn(userId = '7') {
  const pinia = createPinia()
  setActivePinia(pinia)
  useAuthStore().account = { id: userId, username: `synthetic-${userId}`, role: 'USER' }
  return pinia
}

async function at(path: string) {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/cases', component: Blank }, { path: '/cases/new', component: Blank },
      { path: '/cases/:id', component: Blank }, { path: '/cases/:id/revise', component: Blank },
    ],
  })
  await router.push(path); await router.isReady()
  return router
}

beforeEach(() => localStorage.clear())
afterEach(() => { vi.restoreAllMocks(); vi.unstubAllGlobals() })

it('submits a private text case, sends the amount tri-state and keeps the same request key after failure', async () => {
  vi.stubGlobal('crypto', { randomUUID: () => '00000000-0000-4000-8000-000000000001' })
  const create = vi.spyOn(casesApi, 'create')
    .mockRejectedValueOnce(new ApiError(0, 'NETWORK_ERROR', '网络连接失败，请检查连接后重试'))
    .mockResolvedValueOnce({ topicId: '42', versionId: '23', reviewVerdict: 'PENDING', completenessStatus: 'QUEUED' })
  const router = await at('/cases/new')
  const view = mount(SubmitCaseView, { global: { plugins: [signedIn(), router] } })
  await view.get('[data-testid="case-category"]').setValue('刷单返利诈骗')
  await view.get('[data-testid="case-text"]').setValue('合成投稿正文')
  await view.get('[data-testid="source-add"]').trigger('click')
  await view.get('[data-testid="source-quote"]').setValue('合成摘录')
  await view.get('[data-testid="amount-mode"]').setValue('ZERO')
  await view.get('form').trigger('submit')
  await flushPromises()
  expect(view.get('[data-testid="case-error"]').text()).toContain('网络连接失败')
  expect(create.mock.calls[0][0]).toMatchObject({
    category: '刷单返利诈骗', text: '合成投稿正文', reportedAmountYuan: 0,
    sources: [{ type: 'TESTIMONY', quote: '合成摘录' }], requestKey: '00000000-0000-4000-8000-000000000001',
  })
  await view.get('form').trigger('submit')
  await flushPromises()
  expect(create).toHaveBeenCalledTimes(2)
  expect(create.mock.calls[1][0].requestKey).toBe(create.mock.calls[0][0].requestKey)
  expect(router.currentRoute.value.path).toBe('/cases/42')
})

it('sends an optional public news link as a dedicated LINK source and refuses an invalid url', async () => {
  vi.stubGlobal('crypto', { randomUUID: () => '00000000-0000-4000-8000-000000000003' })
  const create = vi.spyOn(casesApi, 'create')
    .mockResolvedValue({ topicId: '42', versionId: '23', reviewVerdict: 'PENDING', completenessStatus: 'QUEUED' })
  const router = await at('/cases/new')
  const view = mount(SubmitCaseView, { global: { plugins: [signedIn(), router] } })
  await view.get('[data-testid="case-category"]').setValue('刷单返利诈骗')
  await view.get('[data-testid="case-text"]').setValue('合成投稿正文')
  await view.get('[data-testid="case-news-url"]').setValue('not-a-url')
  await view.get('form').trigger('submit')
  await flushPromises()
  expect(view.get('[data-testid="case-error"]').text()).toContain('http:// 或 https://')
  expect(create).not.toHaveBeenCalled()

  await view.get('[data-testid="case-news-url"]').setValue('https://news.example.com/report/2026-01')
  await view.get('form').trigger('submit')
  await flushPromises()
  expect(create).toHaveBeenCalledTimes(1)
  expect(create.mock.calls[0][0]).toMatchObject({
    category: '刷单返利诈骗', text: '合成投稿正文',
    sources: [{ type: 'LINK', locator: 'https://news.example.com/report/2026-01', quote: '新闻原文' }],
  })
})

it('blocks an amount that is outside the documented integer range without calling the API', async () => {
  const create = vi.spyOn(casesApi, 'create')
  const router = await at('/cases/new')
  const view = mount(SubmitCaseView, { global: { plugins: [signedIn(), router] } })
  await view.get('[data-testid="case-category"]').setValue('刷单返利诈骗')
  await view.get('[data-testid="case-text"]').setValue('合成投稿正文')
  await view.get('[data-testid="amount-mode"]').setValue('AMOUNT')
  await view.get('[data-testid="amount-value"]').setValue('4294967296')
  await view.get('form').trigger('submit')
  expect(view.get('[data-testid="case-error"]').text()).toContain('4294967295')
  expect(create).not.toHaveBeenCalled()
})

it('shows the private status, review details and appeal without auto-publishing', async () => {
  vi.spyOn(casesApi, 'get').mockResolvedValue(sample)
  const appeal = vi.spyOn(casesApi, 'appeal').mockResolvedValue({
    issueId: '9', kind: 'APPEAL', targetId: '42', reason: '补充了脱敏来源', status: 'OPEN', version: '0',
  })
  const router = await at('/cases/42')
  const view = mount(CaseDetailView, { global: { plugins: [router] } })
  await flushPromises()
  expect(view.get('[data-testid="case-visibility"]').text()).toBe('已退回修改')
  expect(view.get('[data-testid="case-verdict"]').text()).toBe('内容未通过')
  expect(view.text()).toContain('完整度 ★★☆☆☆')
  expect(view.get('[data-testid="case-amount"]').text()).toBe('未填写（金额未知）')
  expect(view.get('[data-testid="case-missing"]').text()).toContain('缺少来源')
  await view.get('[data-testid="case-appeal-open"]').trigger('click')
  await view.get('[data-testid="appeal-reason"]').setValue('补充了脱敏来源')
  await view.get('form').trigger('submit')
  await flushPromises()
  expect(appeal.mock.calls[0][0]).toBe('42')
  expect(appeal.mock.calls[0][1]).toMatchObject({ versionId: '23', reason: '补充了脱敏来源' })
  expect(view.get('[data-testid="case-appeal-result"]').text()).toContain('不会自动公开')
})

it('marks a passed threshold as private and does not offer appeal', async () => {
  vi.spyOn(casesApi, 'get').mockResolvedValue({ ...sample, reviewVerdict: 'PASS', stars: 4, visibility: 'PRIVATE', missing: [], questions: [] })
  const router = await at('/cases/42')
  const view = mount(CaseDetailView, { global: { plugins: [router] } })
  await flushPromises()
  expect(view.get('[data-testid="case-threshold"]').text()).toContain('不会自动发布')
  expect(view.find('[data-testid="case-appeal-open"]').exists()).toBe(false)
})

it('revises on the latest base version after the assistant collects both answers', async () => {
  vi.stubGlobal('crypto', { randomUUID: () => '00000000-0000-4000-8000-000000000002' })
  vi.spyOn(casesApi, 'get').mockResolvedValue({ ...sample, reportedAmountYuan: 5000, questions: ['当时如何转账？', '是否有其他材料？'] })
  vi.spyOn(casesApi, 'revisionAssist').mockResolvedValue({
    questions: [
      { text: '当时如何转账？', formalIndex: 0 },
      { text: '是否有其他材料？', formalIndex: 1 },
    ],
    note: '我会按材料缺口逐个询问。',
  })
  const suggest = vi.spyOn(casesApi, 'revisionSuggest').mockResolvedValue({
    text: '合成案例正文，通过银行卡转账，并补充了其他材料的说明。', summary: '补充了转账方式和材料',
  })
  const revise = vi.spyOn(casesApi, 'revise')
    .mockRejectedValueOnce(new ApiError(409, 'VERSION_CONFLICT', '该案例已有新的修订', [], 24))
    .mockResolvedValueOnce({ topicId: '42', versionId: '24', reviewVerdict: 'PENDING', completenessStatus: 'QUEUED' })
  const router = await at('/cases/42/revise')
  const view = mount(ReviseCaseView, { global: { plugins: [router] } })
  await flushPromises()
  expect((view.get('[data-testid="revise-text"]').element as HTMLTextAreaElement).value).toBe('合成案例正文')
  expect(view.get('[data-testid="assist-messages"]').text()).toContain('当时如何转账？')

  await view.get('[data-testid="assist-input"]').setValue('通过银行卡转账')
  await view.get('[data-testid="assist-form"]').trigger('submit')
  await flushPromises()
  expect((view.get('[data-testid="revise-text"]').element as HTMLTextAreaElement).value).toBe('合成案例正文')
  await view.get('[data-testid="assist-input"]').setValue('未知')
  await view.get('[data-testid="assist-form"]').trigger('submit')
  await flushPromises()
  expect(suggest).toHaveBeenCalledTimes(1)
  expect(suggest.mock.calls[0][1].answers).toEqual([
    { question: '当时如何转账？', answer: '通过银行卡转账' },
    { question: '是否有其他材料？', answer: '未知' },
  ])
  expect((view.get('[data-testid="revise-text"]').element as HTMLTextAreaElement).value).toContain('通过银行卡转账')

  await view.get('[data-testid="amount-mode"]').setValue('INHERIT')
  await view.get('form').trigger('submit')
  await flushPromises()
  expect(view.get('[data-testid="revise-error"]').text()).toContain('重新加载最新版本')
  await view.get('form').trigger('submit')
  await flushPromises()
  expect(revise.mock.calls[0][0]).toBe('42')
  expect(revise.mock.calls[0][1]).toMatchObject({ baseVersionId: '23', answers: ['通过银行卡转账', '未知'], requestKey: '00000000-0000-4000-8000-000000000002' })
  expect(revise.mock.calls[0][1].reportedAmountYuan).toBeUndefined()
  expect(revise.mock.calls[1][1].requestKey).toBe(revise.mock.calls[0][1].requestKey)
  expect(router.currentRoute.value.path).toBe('/cases/42')
})

it('lists only the current user activity with scenario names and loads the next cursor', async () => {
  const activity = vi.spyOn(casesApi, 'activity')
    .mockResolvedValueOnce({ items: [{ kind: 'SUBMISSION', targetId: '42', title: '冒充快递客服退款', at: '2026-12-08T08:00:00Z', contractVersion: 4 }], nextCursor: 'next' })
    .mockResolvedValueOnce({ items: [{ kind: 'SUBMISSION', targetId: '43', title: '虚假投资理财诈骗', at: '2026-12-08T09:00:00Z', contractVersion: 4 }] })
  const router = await at('/cases')
  const view = mount(MyCasesView, { global: { plugins: [router] } })
  await flushPromises()
  expect(view.get('[data-testid="cases-list"]').text()).toContain('冒充快递客服退款')
  expect(view.get('[data-testid="cases-list"]').text()).not.toContain('真实案例投稿 #42')
  await view.get('[data-testid="cases-more"]').trigger('click')
  await flushPromises()
  expect(activity.mock.calls[1][0]).toBe('next')
  expect(view.get('[data-testid="cases-list"]').text()).toContain('虚假投资理财诈骗')
})

it('fills the left form from pasted news through the AI assistant and can undo the fill', async () => {
  const draft = {
    category: '虚假投资理财诈骗',
    text: '某女士被拉入所谓投资群，群内以内部渠道为名诱导转账，先小额返利再要求大额充值，最终无法提现。',
    sources: [{ type: 'DOCUMENT' as const, locator: '投稿人粘贴的新闻材料', quote: '群内宣称有内部渠道，稳赚不赔。' }],
    reportedAmountYuan: 120000,
    summary: '已提取虚假投资案例，请核对金额。',
  }
  const assist = vi.spyOn(casesApi, 'assist').mockResolvedValue(draft)
  const router = await at('/cases/new')
  const view = mount(SubmitCaseView, { global: { plugins: [signedIn(), router] } })

  await view.get('[data-testid="assistant-input"]').setValue('一条足够长的合成新闻材料，用于整理成案例。')
  await view.get('[data-testid="assistant-form"]').trigger('submit')
  await flushPromises()

  expect(assist).toHaveBeenCalledWith('一条足够长的合成新闻材料，用于整理成案例。')
  expect((view.get('[data-testid="case-category"]').element as HTMLInputElement).value).toBe('虚假投资理财诈骗')
  expect((view.get('[data-testid="case-text"]').element as HTMLTextAreaElement).value).toBe(draft.text)
  expect((view.get('[data-testid="source-quote"]').element as HTMLTextAreaElement).value).toBe(draft.sources[0].quote)
  expect((view.get('[data-testid="amount-mode"]').element as HTMLSelectElement).value).toBe('AMOUNT')
  expect((view.get('[data-testid="amount-value"]').element as HTMLInputElement).value).toBe('120000')
  expect(view.get('[data-testid="assistant-filled"]').text()).toContain('已自动填入左侧表单')
  expect(view.text()).toContain('已提取虚假投资案例')

  await view.get('[data-testid="assistant-undo"]').trigger('click')
  expect((view.get('[data-testid="case-category"]').element as HTMLInputElement).value).toBe('')
  expect((view.get('[data-testid="case-text"]').element as HTMLTextAreaElement).value).toBe('')
  expect(view.find('[data-testid="source-quote"]').exists()).toBe(false)
  expect((view.get('[data-testid="amount-mode"]').element as HTMLSelectElement).value).toBe('UNKNOWN')
})

it('leaves the form untouched when the AI assistant fails', async () => {
  vi.spyOn(casesApi, 'assist').mockRejectedValue(new ApiError(502, 'AI_ASSIST_FAILED', 'AI 整理失败，请稍后重试；左侧内容未被修改'))
  const router = await at('/cases/new')
  const view = mount(SubmitCaseView, { global: { plugins: [signedIn(), router] } })
  await view.get('[data-testid="case-text"]').setValue('用户已经填写的合成正文')
  await view.get('[data-testid="assistant-input"]').setValue('一条足够长的合成新闻材料，用于整理成案例。')
  await view.get('[data-testid="assistant-form"]').trigger('submit')
  await flushPromises()

  expect(view.get('[data-testid="assistant-error"]').text()).toContain('左侧内容未被修改')
  expect((view.get('[data-testid="case-text"]').element as HTMLTextAreaElement).value).toBe('用户已经填写的合成正文')
})

it('does not send a voice transcript to the AI until the user manually submits it', async () => {
  const assist = vi.spyOn(casesApi, 'assist').mockResolvedValue({
    category: 'TASK_REBATE' as const, text: '合成整理正文', sources: [], reportedAmountYuan: null, summary: '已整理',
  })
  const router = await at('/cases/new')
  const view = mount(SubmitCaseView, {
    global: { plugins: [signedIn(), router], stubs: { VoiceRecorder: VoiceRecorderStub } },
  })
  await view.findAll('[data-testid="fake-voice"]')[1].trigger('click')
  await flushPromises()

  expect((view.get('[data-testid="assistant-input"]').element as HTMLTextAreaElement).value).toBe('来自录音的合成转写文字')
  expect(assist).not.toHaveBeenCalled()

  await view.get('[data-testid="assistant-form"]').trigger('submit')
  await flushPromises()
  expect(assist).toHaveBeenCalledWith('来自录音的合成转写文字')
})

it('inserts or replaces only the selected body text with a voice transcript', async () => {
  const router = await at('/cases/new')
  const view = mount(SubmitCaseView, {
    global: { plugins: [signedIn(), router], stubs: { VoiceRecorder: VoiceRecorderStub } },
  })
  const body = view.get('[data-testid="case-text"]').element as HTMLTextAreaElement
  await view.get('[data-testid="case-text"]').setValue('甲乙丙丁')
  body.setSelectionRange(1, 3)
  await view.get('[data-testid="case-text"]').trigger('select')
  await view.get('[data-testid="fake-voice"]').trigger('click')
  await flushPromises()
  expect(body.value).toBe('甲来自录音的合成转写文字丁')
  expect(view.get('[data-testid="body-voice-status"]').text()).toContain('选区之外')

  body.setSelectionRange(1, 1)
  await view.get('[data-testid="case-text"]').trigger('select')
  await view.get('[data-testid="fake-voice"]').trigger('click')
  await flushPromises()
  expect(body.value).toBe('甲来自录音的合成转写文字来自录音的合成转写文字丁')
})

it('saves a local case draft and restores it without submitting', async () => {
  const create = vi.spyOn(casesApi, 'create')
  localStorage.setItem('anti-scam:case-draft:new:v1', JSON.stringify({ text: '旧全局草稿', savedAt: '2020-01-01T00:00:00.000Z' }))
  const router = await at('/cases/new')
  const view = mount(SubmitCaseView, { global: { plugins: [signedIn(), router] } })
  await view.get('[data-testid="case-text"]').setValue('本机草稿合成正文')
  await view.get('[data-testid="case-save"]').trigger('click')
  expect(view.get('[data-testid="case-save-status"]').text()).toContain('当前账号的本机浏览器草稿')
  expect(localStorage.getItem('anti-scam:case-draft:new:v1:user:7')).toContain('本机草稿合成正文')
  expect(localStorage.getItem('anti-scam:case-draft:new:v1')).toContain('旧全局草稿')
  expect(create).not.toHaveBeenCalled()

  await view.get('[data-testid="case-text"]').setValue('后来改掉的正文')
  await view.get('[data-testid="case-category"]').setValue('虚假投资理财诈骗')
  await view.get('[data-testid="case-restore"]').trigger('click')
  expect((view.get('[data-testid="case-category"]').element as HTMLInputElement).value).toBe('')
  expect((view.get('[data-testid="case-text"]').element as HTMLTextAreaElement).value).toBe('本机草稿合成正文')
  expect(create).not.toHaveBeenCalled()
})

it('scopes local drafts to the signed-in account and clears the previous identity', async () => {
  const create = vi.spyOn(casesApi, 'create').mockResolvedValue({
    topicId: '42', versionId: '23', reviewVerdict: 'PENDING', completenessStatus: 'QUEUED',
  })
  const pinia = signedIn('7')
  const router = await at('/cases/new')
  const view = mount(SubmitCaseView, { global: { plugins: [pinia, router] } })
  await view.get('[data-testid="case-category"]').setValue('虚假投资理财诈骗')
  await view.get('[data-testid="case-text"]').setValue('A 账号合成草稿')
  await view.get('[data-testid="case-save"]').trigger('click')
  expect(localStorage.getItem('anti-scam:case-draft:new:v1:user:7')).toContain('A 账号合成草稿')

  const auth = useAuthStore(pinia)
  auth.account = { id: '8', username: 'synthetic-8', role: 'USER' }
  await nextTick()
  expect((view.get('[data-testid="case-category"]').element as HTMLInputElement).value).toBe('')
  expect((view.get('[data-testid="case-text"]').element as HTMLTextAreaElement).value).toBe('')
  expect(view.find('[data-testid="case-restore"]').exists()).toBe(false)
  await view.get('[data-testid="case-text"]').setValue('B 账号合成草稿')
  await view.get('[data-testid="case-save"]').trigger('click')
  expect(localStorage.getItem('anti-scam:case-draft:new:v1:user:8')).toContain('B 账号合成草稿')

  auth.account = { id: '7', username: 'synthetic-7', role: 'USER' }
  await nextTick()
  await view.get('[data-testid="case-restore"]').trigger('click')
  expect((view.get('[data-testid="case-category"]').element as HTMLInputElement).value).toBe('虚假投资理财诈骗')
  expect((view.get('[data-testid="case-text"]').element as HTMLTextAreaElement).value).toBe('A 账号合成草稿')
  await view.get('form').trigger('submit')
  await flushPromises()
  expect(create.mock.calls[0][0].requestKey).toBeTruthy()
  expect(localStorage.getItem('anti-scam:case-draft:new:v1:user:7')).toBeNull()
  expect(localStorage.getItem('anti-scam:case-draft:new:v1:user:8')).toContain('B 账号合成草稿')
})

it('drops an assistant response that resolves after the account changes', async () => {
  let finish!: (value: CaseAssistDraft) => void
  vi.spyOn(casesApi, 'assist').mockReturnValue(new Promise<CaseAssistDraft>(resolve => { finish = resolve }))
  const pinia = signedIn('7')
  const router = await at('/cases/new')
  const view = mount(SubmitCaseView, { global: { plugins: [pinia, router] } })
  await view.get('[data-testid="assistant-input"]').setValue('一条足够长的合成新闻材料，用于整理成案例。')
  await view.get('[data-testid="assistant-form"]').trigger('submit')
  await flushPromises()

  useAuthStore(pinia).account = { id: '8', username: 'synthetic-8', role: 'USER' }
  await nextTick()
  finish!({ category: '虚假投资理财诈骗', text: '不应回填到新账号', sources: [], reportedAmountYuan: null, summary: '迟到结果' })
  await flushPromises()

  expect((view.get('[data-testid="case-text"]').element as HTMLTextAreaElement).value).toBe('')
  expect((view.get('[data-testid="assistant-input"]').element as HTMLTextAreaElement).value).toBe('')
  expect(view.find('[data-testid="assistant-filled"]').exists()).toBe(false)
})

it('attaches the transcript id when the left body used a voice transcript', async () => {
  const create = vi.spyOn(casesApi, 'create').mockResolvedValue({
    topicId: '42', versionId: '23', reviewVerdict: 'PENDING', completenessStatus: 'QUEUED',
  })
  const router = await at('/cases/new')
  const view = mount(SubmitCaseView, {
    global: { plugins: [signedIn(), router], stubs: { VoiceRecorder: VoiceRecorderStub } },
  })
  await view.get('[data-testid="case-category"]').setValue('刷单返利诈骗')
  await view.get('[data-testid="fake-voice"]').trigger('click')
  await flushPromises()
  await view.get('form').trigger('submit')
  await flushPromises()
  expect(create.mock.calls[0][0].transcriptId).toBe(77)
})

it('inserts a voice transcript into the revision body without replacing unselected text', async () => {
  vi.spyOn(casesApi, 'get').mockResolvedValue({ ...sample, text: '原来的正文内容', questions: [] })
  vi.spyOn(casesApi, 'revisionAssist').mockResolvedValue({ questions: [], note: '无需追问，可直接编辑左侧正文后提交。' })
  const router = await at('/cases/42/revise')
  const view = mount(ReviseCaseView, {
    global: { plugins: [signedIn(), router], stubs: { VoiceRecorder: VoiceRecorderStub } },
  })
  await flushPromises()
  const body = view.get('[data-testid="revise-text"]').element as HTMLTextAreaElement
  body.setSelectionRange(2, 4)
  await view.get('[data-testid="revise-text"]').trigger('select')
  await view.get('[data-testid="fake-voice"]').trigger('click')
  await flushPromises()
  expect(body.value).toBe('原来来自录音的合成转写文字文内容')
  expect(view.get('[data-testid="body-voice-status"]').text()).toContain('选区之外')
})

it('starts with an empty scenario and requires it before submission', async () => {
  const create = vi.spyOn(casesApi, 'create')
  const router = await at('/cases/new')
  const view = mount(SubmitCaseView, { global: { plugins: [signedIn(), router] } })
  const input = view.get('[data-testid="case-category"]').element as HTMLInputElement
  expect(input.value).toBe('')
  await view.get('[data-testid="case-text"]').setValue('合成投稿正文')
  await view.get('form').trigger('submit')
  expect(view.get('[data-testid="case-error"]').text()).toContain('请填写 2–32 个字符的诈骗场景')
  expect(create).not.toHaveBeenCalled()
  await view.get('[data-testid="case-category"]').setValue('冒充社区工作人员诈骗')
  expect(input.value).toBe('冒充社区工作人员诈骗')
})

it('puts the compact microphone immediately left of the analyze action', async () => {
  const router = await at('/cases/new')
  const view = mount(SubmitCaseView, { global: { plugins: [signedIn(), router] } })
  const actions = view.get('.assistant-actions')
  const children = Array.from(actions.element.children)
  const mic = actions.get('[data-testid="voice-start"]')
  const analyze = actions.get('[data-testid="assistant-analyze"]')
  expect(mic.find('svg').exists()).toBe(true)
  expect(mic.attributes('data-tooltip')).toContain('录音只保存在私有存储')
  expect(children.indexOf(mic.element)).toBeLessThan(children.indexOf(analyze.element))
  expect(view.find('.assistant-panel [data-testid="voice-message"]').exists()).toBe(false)
})

it('clears the sent assistant text after success but keeps a failed request for retry', async () => {
  const assist = vi.spyOn(casesApi, 'assist')
    .mockRejectedValueOnce(new ApiError(502, 'AI_ASSIST_FAILED', 'AI 整理失败，请稍后重试；左侧内容未被修改'))
    .mockResolvedValueOnce({
      category: '虚假投资理财诈骗', text: '合成整理正文', sources: [], reportedAmountYuan: null, summary: '已整理',
    })
  const router = await at('/cases/new')
  const view = mount(SubmitCaseView, { global: { plugins: [signedIn(), router] } })
  const input = view.get('[data-testid="assistant-input"]')

  await input.setValue('一条足够长的合成新闻材料，用于整理成案例。')
  await view.get('[data-testid="assistant-form"]').trigger('submit')
  await flushPromises()
  expect((input.element as HTMLTextAreaElement).value).toBe('一条足够长的合成新闻材料，用于整理成案例。')
  expect(view.get('[data-testid="assistant-error"]').text()).toContain('左侧内容未被修改')

  await view.get('[data-testid="assistant-form"]').trigger('submit')
  await flushPromises()
  expect(assist).toHaveBeenCalledTimes(2)
  expect((input.element as HTMLTextAreaElement).value).toBe('')
  expect((view.get('[data-testid="case-text"]').element as HTMLTextAreaElement).value).toBe('合成整理正文')
})

it('keeps text typed while the assistant request is running', async () => {
  let finish!: (value: CaseAssistDraft) => void
  vi.spyOn(casesApi, 'assist').mockReturnValue(new Promise<CaseAssistDraft>(resolve => { finish = resolve }))
  const router = await at('/cases/new')
  const view = mount(SubmitCaseView, { global: { plugins: [signedIn(), router] } })
  await view.get('[data-testid="assistant-input"]').setValue('一条足够长的合成新闻材料，用于整理成案例。')
  await view.get('[data-testid="assistant-form"]').trigger('submit')
  await flushPromises()
  // The user starts a new paste before the first response arrives; the late result must not delete it.
  await view.get('[data-testid="assistant-input"]').setValue('请求期间新输入的材料')
  finish!({ category: '虚假投资理财诈骗', text: '合成整理正文', sources: [], reportedAmountYuan: null, summary: '已整理' })
  await flushPromises()
  expect((view.get('[data-testid="assistant-input"]').element as HTMLTextAreaElement).value).toBe('请求期间新输入的材料')
})

it('polls the submitted version and shows this submission result in a modal on the same page', async () => {
  const waiting = {
    ...sample, versionId: '23', category: '冒充快递客服退款', reviewVerdict: 'PENDING' as const, stars: undefined,
    missing: [], questions: [], visibility: 'PRIVATE' as const,
    contentCheckStatus: 'RUNNING', completenessCheckStatus: 'QUEUED',
  }
  const finished = {
    ...sample, versionId: '23', category: '冒充快递客服退款', reviewVerdict: 'PASS' as const, stars: 4,
    missing: [], questions: [], visibility: 'PRIVATE' as const,
    contentCheckStatus: 'SUCCEEDED', completenessCheckStatus: 'SUCCEEDED',
  }
  const get = vi.spyOn(casesApi, 'get').mockResolvedValueOnce(waiting).mockResolvedValueOnce(finished)
  const router = await at('/cases/42?submitted=23')
  const view = mount(CaseDetailView, { global: { plugins: [router] } })
  await flushPromises()
  expect(view.get('[data-testid="case-check-waiting"]').text()).toContain('正在审核')
  expect(view.find('[data-testid="case-result-modal"]').exists()).toBe(false)
  await new Promise(resolve => setTimeout(resolve, 2800))
  await flushPromises()
  expect(get).toHaveBeenCalledTimes(2)
  expect(view.get('[data-testid="case-result-modal"]').text()).toContain('本次审核已通过')
  expect(view.get('[data-testid="case-result-stars"]').text()).toContain('★★★★☆')
  await view.get('[data-testid="case-result-close"]').trigger('click')
  expect(view.find('[data-testid="case-result-modal"]').exists()).toBe(false)
}, 15000)

it('shows manual review and failed check prompts distinctly in the result modal', async () => {
  vi.spyOn(casesApi, 'get').mockResolvedValueOnce({
    ...sample, versionId: '23', category: '冒充快递客服退款', reviewVerdict: 'HOLD' as const, stars: undefined,
    missing: [], questions: [], visibility: 'PRIVATE' as const,
    contentCheckStatus: 'SUCCEEDED', completenessCheckStatus: 'SUCCEEDED',
  })
  const router = await at('/cases/42?submitted=23')
  const view = mount(CaseDetailView, { global: { plugins: [router] } })
  await flushPromises()
  expect(view.get('[data-testid="case-result-modal"]').text()).toContain('人工复核')
  view.unmount()

  vi.spyOn(casesApi, 'get').mockResolvedValueOnce({
    ...sample, versionId: '23', category: '冒充快递客服退款', reviewVerdict: 'PENDING' as const, stars: undefined,
    missing: [], questions: [], visibility: 'PRIVATE' as const,
    contentCheckStatus: 'FAILED', completenessCheckStatus: 'SUCCEEDED',
  })
  const router2 = await at('/cases/42?submitted=23')
  const second = mount(CaseDetailView, { global: { plugins: [router2] } })
  await flushPromises()
  expect(second.get('[data-testid="case-result-modal"]').text()).toContain('未完成')
  expect(second.get('[data-testid="case-result-verdict"]').text()).toBe('检查中')
})

it('asks one gap question and applies the single suggestion only after the answer', async () => {
  vi.spyOn(casesApi, 'get').mockResolvedValue({
    ...sample, category: '冒充快递客服退款', questions: ['对方是如何联系你的？'],
  })
  vi.spyOn(casesApi, 'revisionAssist').mockResolvedValue({
    questions: [{ text: '对方是如何联系你的？', formalIndex: 0 }],
    note: '我会按材料缺口逐个询问。',
  })
  const suggest = vi.spyOn(casesApi, 'revisionSuggest').mockResolvedValue({
    text: '合成案例正文，对方通过电话联系并引导转账。', summary: '补充了联系方式',
  })
  const router = await at('/cases/42/revise')
  const view = mount(ReviseCaseView, { global: { plugins: [router] } })
  await flushPromises()
  expect(view.get('[data-testid="assist-messages"]').text()).not.toContain('问第二题')
  expect((view.get('[data-testid="revise-text"]').element as HTMLTextAreaElement).value).toBe('合成案例正文')
  expect(suggest).not.toHaveBeenCalled()
  await view.get('[data-testid="assist-input"]').setValue('对方通过电话联系我')
  await view.get('[data-testid="assist-form"]').trigger('submit')
  await flushPromises()
  expect(suggest).toHaveBeenCalledTimes(1)
  expect((view.get('[data-testid="revise-text"]').element as HTMLTextAreaElement).value).toContain('电话联系')
  expect(view.find('[data-testid="assist-form"]').exists()).toBe(false)
})

it('keeps a chat input and voice input in the revision assistant when there is no gap question', async () => {
  vi.spyOn(casesApi, 'get').mockResolvedValue({ ...sample, text: '合成案例正文', questions: [] })
  vi.spyOn(casesApi, 'revisionAssist').mockResolvedValue({ questions: [], note: '没有必须追问的材料缺口。' })
  const router = await at('/cases/42/revise')
  const view = mount(ReviseCaseView, {
    global: { plugins: [signedIn(), router], stubs: { VoiceRecorder: VoiceRecorderStub } },
  })
  await flushPromises()
  expect(view.find('[data-testid="assist-form"]').exists()).toBe(true)
  expect(view.find('[data-testid="assist-input"]').exists()).toBe(true)
  const actions = view.get('.assistant-actions')
  const mic = actions.get('[data-testid="fake-voice"]')
  const send = actions.get('[data-testid="assist-send"]')
  const children = Array.from(actions.element.children)
  expect(children.indexOf(mic.element)).toBeLessThan(children.indexOf(send.element))
  expect(view.find('.assistant-panel [data-testid="voice-message"]').exists()).toBe(false)
  expect(view.get('[data-testid="assist-send"]').text()).toBe('发送说明')
})

it('appends a voice transcript to the revision assistant chat input without sending it', async () => {
  vi.spyOn(casesApi, 'get').mockResolvedValue({ ...sample, text: '合成案例正文', questions: [] })
  vi.spyOn(casesApi, 'revisionAssist').mockResolvedValue({ questions: [], note: '没有必须追问的材料缺口。' })
  const suggest = vi.spyOn(casesApi, 'revisionSuggest').mockResolvedValue({ text: '合成修订后的案例正文', summary: '已补充' })
  const router = await at('/cases/42/revise')
  const view = mount(ReviseCaseView, {
    global: { plugins: [signedIn(), router], stubs: { VoiceRecorder: VoiceRecorderStub } },
  })
  await flushPromises()
  await view.get('[data-testid="assist-input"]').setValue('补充说明：')
  await view.get('.assistant-actions [data-testid="fake-voice"]').trigger('click')
  await flushPromises()
  expect((view.get('[data-testid="assist-input"]').element as HTMLTextAreaElement).value).toBe('补充说明： 来自录音的合成转写文字')
  expect(suggest).not.toHaveBeenCalled()
})

it('fills the revision draft once from a free-form chat note and never submits it', async () => {
  vi.spyOn(casesApi, 'get').mockResolvedValue({ ...sample, text: '合成案例正文', questions: [] })
  vi.spyOn(casesApi, 'revisionAssist').mockResolvedValue({ questions: [], note: '没有必须追问的材料缺口。' })
  const suggest = vi.spyOn(casesApi, 'revisionSuggest').mockResolvedValue({ text: '合成修订后的案例正文', summary: '补充了联系方式' })
  const router = await at('/cases/42/revise')
  const view = mount(ReviseCaseView, { global: { plugins: [signedIn(), router] } })
  await flushPromises()
  await view.get('[data-testid="assist-input"]').setValue('请补充对方是如何联系我的')
  await view.get('[data-testid="assist-form"]').trigger('submit')
  await flushPromises()
  expect(suggest).toHaveBeenCalledTimes(1)
  expect(suggest.mock.calls[0][1]).toMatchObject({
    baseVersionId: '23',
    answers: [{ question: '志愿者希望如何修订', answer: '请补充对方是如何联系我的' }],
  })
  expect((view.get('[data-testid="revise-text"]').element as HTMLTextAreaElement).value).toBe('合成修订后的案例正文')
  expect(view.find('[data-testid="assist-form"]').exists()).toBe(false)
  expect(view.get('[data-testid="assist-filled"]').text()).toContain('补充了联系方式')
  expect(view.get('[data-testid="revise-submit"]').attributes('disabled')).toBeUndefined()
})

it('uses the fraud-scenario name as the detail title instead of an internal number', async () => {
  vi.spyOn(casesApi, 'get').mockResolvedValue({ ...sample, category: '冒充快递客服退款' })
  const router = await at('/cases/42')
  const view = mount(CaseDetailView, { global: { plugins: [router] } })
  await flushPromises()
  expect(view.get('[data-testid="case-title"]').text()).toBe('冒充快递客服退款')
  expect(view.get('[data-testid="case-revise"]').text()).toBe('修订案例')
})
