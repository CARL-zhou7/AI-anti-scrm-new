<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { chatApi, type ChatCall, type ChatMessage, type Consent, type Dialog, type Evidence, type Friend, type Invite, type Match, type Page, type Processing } from '../api/chat'
import { apiUrl, ApiError } from '../api/http'
import { useAuthStore } from '../stores/auth'
import { useChatConnection } from '../stores/chatConnection'
import { useChatCalls } from '../stores/chatCalls'
import ChatVoiceButton from '../components/ChatVoiceButton.vue'
import ChatVoiceBubble from '../components/ChatVoiceBubble.vue'
import ChatAnalysisPanel from '../components/ChatAnalysisPanel.vue'
import ChatNotices from '../components/ChatNotices.vue'
import ChatTranscript from '../components/ChatTranscript.vue'
import ChatCallRecording from '../components/ChatCallRecording.vue'
import VoiceRecorder from '../components/VoiceRecorder.vue'
import { useVoiceInsert } from '../composables/useVoiceInsert'

const auth = useAuthStore()
const route = useRoute()
const router = useRouter()
const connection = useChatConnection()
const calls = useChatCalls()
const consent = ref<Consent>()
const processing = ref<Processing>()
const editingConsent = ref(false)
const callSettings = ref(false)
const callDetail = ref<ChatCall>()
const callHistory = ref<ChatCall[]>()
const callHistoryCursor = ref<string>()
const agreeAsr = ref(false)
const agreeAnalysis = ref(false)
const analyzing = ref(false)
const selection = ref<string[]>([])
const openTranscripts = ref(new Set<string>())
const highlight = ref<Evidence>()
const noticeRevision = ref(0)
const noticeUnread = ref(0)
const dialogs = ref<Dialog[]>([])
const friends = ref<Friend[]>([])
const invites = ref<Invite[]>([])
const selected = ref<string>()
const tab = ref<'dialogs' | 'contacts'>('dialogs')
const panel = ref<'empty' | 'notices' | 'conversation'>('empty')
const messages = ref<ChatMessage[]>([])
const username = ref('')
const match = ref<Match | null>()
const queryPerformed = ref(false)
const draft = ref('')
const dictating = ref(false)
const sendingVoice = ref(false)
const menu = ref<string>()
const error = ref('')
const busy = ref(false)
const loading = ref(true)
const historyLoading = ref(false)
const messageList = ref<HTMLElement>()
const draftBox = ref<HTMLTextAreaElement | null>(null)
const { insertAtCursor } = useVoiceInsert(draft, draftBox)
const player = ref<HTMLAudioElement>()
const activeVoice = ref<string>()
const playing = ref<string>()
const playedVoice = ref(new Set<string>())
const pendingPlayed = new Set<string>()
const older = ref<string>()
const dialog = computed(() => dialogs.value.find(item => item.dialogId === selected.value))
const pending = computed(() => connection.pending.filter(item => item.dialogId === selected.value))
const usingCallMicrophone = computed(() => calls.ownsCall && calls.active && calls.current?.status !== 'RINGING')
const defaultPrompt = computed(() => dialogs.value.length ? '选择一条会话开始聊天' : '先在通讯录中搜索用户名并添加好友')
const formatter = new Intl.DateTimeFormat('zh-CN', { month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit' })
let generation = 0
let audioGeneration = 0
let covered: string | undefined
let syncing = false
let syncAgain = false
let refreshing = false
let refreshAgain = false
let disposed = false
let historyActive = false

function announce(problem: unknown) {
  if (!disposed) error.value = problem instanceof Error ? problem.message : '操作失败，请稍后重试'
}

async function allPages<T>(fetchPage: (cursor?: string) => Promise<Page<T>>) {
  const items: T[] = []
  let cursor: string | undefined
  do {
    const page = await fetchPage(cursor)
    items.push(...page.items)
    cursor = page.nextCursor
  } while (cursor && !disposed)
  return items
}

async function refreshLists() {
  if (refreshing) { refreshAgain = true; return }
  refreshing = true
  try {
    do {
      refreshAgain = false
      const [newDialogs, newFriends, newInvites] = await Promise.all([
        allPages(chatApi.dialogs), allPages(chatApi.friends), allPages(chatApi.invites),
      ])
      if (disposed) return
      dialogs.value = [...new Map(newDialogs.map(item => [item.dialogId, item])).values()]
      friends.value = newFriends
      invites.value = newInvites.filter(item => item.status === 'PENDING')
    } while (refreshAgain)
  } catch (problem) {
    announce(problem)
  } finally {
    refreshing = false
  }
}

async function init() {
  loading.value = true
  error.value = ''
  try {
    const [currentConsent, features] = await Promise.all([chatApi.consent(), chatApi.processing()])
    consent.value = currentConsent
    processing.value = features
    agreeAsr.value = currentConsent.transcription
    agreeAnalysis.value = currentConsent.analysis
    if (!disposed && !consent.value.requiresReview && auth.account) {
      connection.start(auth.account.id)
      connection.setPresence(true)
      await refreshLists()
      await refreshNotices()
    }
  } catch (problem) {
    announce(problem)
  } finally {
    loading.value = false
  }
}

async function run(action: () => Promise<void>) {
  if (busy.value) return
  busy.value = true
  error.value = ''
  try { await action() }
  catch (problem) { announce(problem) }
  finally { busy.value = false }
}

function confirmConsent() {
  void run(async () => {
    if (!consent.value) return
    try {
      consent.value = await chatApi.confirm(consent.value, agreeAsr.value, agreeAnalysis.value)
      editingConsent.value = false
    }
    catch (problem) {
      if (problem instanceof ApiError && problem.code === 'VERSION_CONFLICT') consent.value = await chatApi.consent()
      throw problem
    }
    await init()
  })
}

async function refreshNotices() {
  try { noticeUnread.value = (await chatApi.notices()).unreadCount }
  catch (problem) { announce(problem) }
}

function editConsent() {
  agreeAsr.value = consent.value?.transcription ?? false
  agreeAnalysis.value = consent.value?.analysis ?? false
  if (panel.value === 'notices') leaveConversation('empty')
  else {
    stopAudio()
    openTranscripts.value.clear()
    highlight.value = undefined
    closeAnalysis()
  }
  editingConsent.value = true
}

function closeAnalysis() {
  analyzing.value = false
  selection.value = []
}

function toggleTranscript(id: string) {
  if (openTranscripts.value.delete(id)) return
  openTranscripts.value.add(id)
}

function checkMessage(id: string, event: Event) {
  const checked = (event.target as HTMLInputElement).checked
  selection.value = checked ? [...selection.value, id] : selection.value.filter(item => item !== id)
}

function locate(item: Evidence) {
  void run(async () => {
    if (item.kind === 'CALL' && item.callId) {
      const call = await chatApi.call(item.callId)
      await openDialog(call.dialogId)
      if (disposed || selected.value !== call.dialogId) return
      callDetail.value = call
      highlight.value = item
      if (!calls.active) calls.dismiss()
      return
    }
    if (!item.messageId) return
    const source = await chatApi.message(item.messageId)
    await openDialog(source.dialogId)
    if (disposed || selected.value !== source.dialogId) return
    merge([source])
    highlight.value = item
    await nextTick()
    document.getElementById('chat-msg-' + source.messageId)?.scrollIntoView({ block: 'center' })
  })
}

function splitQuote(text: string, quote: string) {
  const index = text.indexOf(quote)
  return index < 0 ? [text, '', ''] : [text.slice(0, index), quote, text.slice(index + quote.length)]
}

function merge(items: ChatMessage[]) {
  const index = new Map(messages.value.map(item => [item.messageId, item]))
  for (const item of items) index.set(item.messageId, item)
  messages.value = [...index.values()].sort((a, b) => {
    const left = BigInt(a.seq)
    const right = BigInt(b.seq)
    return left === right ? 0 : left < right ? -1 : 1
  })
}

function scrollToBottom() {
  void nextTick(() => { if (messageList.value) messageList.value.scrollTop = messageList.value.scrollHeight })
}

function visibleRead(id: string, seq: string) {
  const summary = dialogs.value.find(item => item.dialogId === id)
  if (historyActive && document.visibilityState === 'visible' && summary && BigInt(seq) > BigInt(summary.readSeq)) {
    void chatApi.read(id, seq).then(refreshLists).catch(announce)
  }
}

function isRead(item: ChatMessage) {
  const summary = dialogs.value.find(entry => entry.dialogId === item.dialogId)
  return !!summary && BigInt(item.seq) <= BigInt(summary.peerReadSeq ?? '0')
}

async function loadLatest(id: string) {
  const current = ++generation
  covered = undefined
  historyLoading.value = true
  try {
    const page = await chatApi.messages(id)
    if (current !== generation || disposed) return
    messages.value = page.items
    older.value = page.nextCursor
    covered = page.throughSeq
    scrollToBottom()
    visibleRead(id, page.scannedThrough)
    void syncMessages()
  } catch (problem) {
    if (current === generation) announce(problem)
  } finally {
    if (current === generation) historyLoading.value = false
  }
}

async function openDialog(id: string) {
  callDetail.value = undefined
  callHistory.value = undefined
  closeAnalysis()
  openTranscripts.value.clear()
  highlight.value = undefined
  stopAudio()
  selected.value = id
  panel.value = 'conversation'
  historyActive = true
  messages.value = []
  older.value = undefined
  draft.value = ''
  menu.value = undefined
  error.value = ''
  await loadLatest(id)
}

async function syncMessages() {
  if (syncing) { syncAgain = true; return }
  syncing = true
  try {
    do {
      syncAgain = false
      const id = selected.value
      const current = generation
      if (!id || !historyActive || covered === undefined || disposed) return
      let throughSeq: string | undefined
      let page
      do {
        page = await chatApi.messages(id, { afterSeq: covered, throughSeq })
        if (current !== generation || disposed || !historyActive) break
        merge(page.items)
        covered = page.scannedThrough
        throughSeq = page.throughSeq
        if (page.items.length) scrollToBottom()
      } while (page.hasMore)
      if (current === generation && !disposed && historyActive) visibleRead(id, page.scannedThrough)
    } while (syncAgain)
  } catch (problem) {
    announce(problem)
  } finally {
    syncing = false
  }
}

async function loadOlder() {
  const id = selected.value
  const cursor = older.value
  const current = generation
  if (!id || !cursor || historyLoading.value) return
  historyLoading.value = true
  try {
    const page = await chatApi.messages(id, { cursor })
    if (current !== generation || disposed) return
    const height = messageList.value?.scrollHeight ?? 0
    const top = messageList.value?.scrollTop ?? 0
    merge(page.items)
    older.value = page.nextCursor
    await nextTick()
    if (messageList.value) messageList.value.scrollTop = top + messageList.value.scrollHeight - height
  } catch (problem) {
    if (current !== generation || disposed) return
    if (problem instanceof ApiError && problem.code === 'INVALID_CURSOR') await loadLatest(id)
    else announce(problem)
  } finally {
    if (current === generation) historyLoading.value = false
  }
}

function leaveConversation(next: 'empty' | 'notices') {
  callDetail.value = undefined
  callHistory.value = undefined
  closeAnalysis()
  openTranscripts.value.clear()
  highlight.value = undefined
  stopAudio()
  historyActive = false
  panel.value = next
  generation++
}

async function search() {
  match.value = undefined
  queryPerformed.value = false
  await run(async () => {
    match.value = (await chatApi.lookup(username.value)).matches[0] ?? null
    queryPerformed.value = true
  })
}

async function addFriend(user: Match) {
  await run(async () => {
    const invite = await chatApi.requestFriend(user.user.userId)
    match.value = { ...user, relation: invite.applicant.userId === auth.account?.id ? 'OUTGOING' : 'INCOMING' }
    await refreshLists()
  })
}

function decide(invite: Invite, action: 'ACCEPT' | 'REJECT') {
  void run(async () => {
    const updated = await chatApi.decide(invite.inviteId, action)
    match.value = undefined
    queryPerformed.value = false
    await refreshLists()
    if (updated.dialogId) await openDialog(updated.dialogId)
  })
}

function removeFriend(friend: Friend) {
  void run(async () => {
    await chatApi.removeFriend(friend)
    await refreshLists()
  })
}

function submit() {
  if (!dialog.value?.active || dictating.value || connection.status !== 'ready' || !draft.value.trim()
      || [...draft.value].length > 2000) return
  connection.enqueue(dialog.value.dialogId, draft.value)
  draft.value = ''
  draftBox.value?.focus()
}

function insertDictation(text: string) {
  const remaining = 2000 - [...draft.value].length
  if (remaining > 0) insertAtCursor([...text].slice(0, remaining).join(''))
}

function keySend(event: KeyboardEvent) {
  if (event.key !== 'Enter' || event.shiftKey || event.isComposing) return
  event.preventDefault()
  submit()
}

function hide(item: ChatMessage) {
  menu.value = undefined
  if (activeVoice.value === item.messageId) stopAudio()
  void run(async () => {
    await chatApi.hide(item.messageId)
    messages.value = messages.value.filter(message => message.messageId !== item.messageId)
    if (item.kind === 'CALL' && callDetail.value?.callId === item.callId) callDetail.value = undefined
    if (item.kind === 'CALL') callHistory.value = callHistory.value?.filter(call => call.callId !== item.callId)
    await refreshLists()
  })
}

const callLabels: Record<ChatCall['status'], string> = {
  RINGING: '响铃中', CONNECTING: '连接中', ACTIVE: '通话中', ENDED: '通话结束',
  CANCELED: '已取消', REJECTED: '已拒绝', MISSED: '未接听', BUSY: '忙线', FAILED: '未接通',
}

function previewMessage(item: ChatMessage) {
  return item.kind === 'TEXT' ? item.text : item.kind === 'VOICE' ? '语音消息' : '语音通话'
}

function showCallDetails(id: string) {
  void run(async () => {
    const result = await chatApi.call(id)
    if (!disposed && selected.value === result.dialogId) callDetail.value = result
  })
}

function listCallHistory(append = false) {
  const id = selected.value
  if (!id) return
  void run(async () => {
    const result = await chatApi.calls({ dialogId: id, cursor: append ? callHistoryCursor.value : undefined })
    if (disposed || selected.value !== id) return
    callHistory.value = append ? [...(callHistory.value ?? []), ...result.items] : result.items
    callHistoryCursor.value = result.nextCursor
    callDetail.value = undefined
  })
}

function dialCall() {
  if (!dialog.value?.active) return
  if (!calls.disclosure?.acknowledged) callSettings.value = true
  else void calls.dial(dialog.value.dialogId)
}

function toggleCallSettings() {
  stopAudio()
  callSettings.value = !callSettings.value
}

async function saveCallDisclosure(accepted: boolean) {
  await calls.updateDisclosure(accepted)
  if (!calls.error) callSettings.value = false
}

function stopAudio() {
  audioGeneration++
  activeVoice.value = undefined
  playing.value = undefined
  if (player.value) {
    player.value.pause()
    player.value.removeAttribute('src')
    player.value.load()
  }
}

function failedAudio() {
  stopAudio()
  error.value = '这条语音暂时无法播放。'
}

function savePlayed(id: string) {
  if (disposed || !pendingPlayed.delete(id)) return
  void chatApi.markVoicePlayed(id).catch(() => { if (!disposed) pendingPlayed.add(id) })
}

async function playVoice(item: Extract<ChatMessage, { kind: 'VOICE' }>) {
  const same = activeVoice.value === item.messageId
  stopAudio()
  const audio = player.value
  if (same || !audio || usingCallMicrophone.value) return
  const attempt = audioGeneration
  activeVoice.value = item.messageId
  error.value = ''
  audio.src = apiUrl('/chat/messages/' + item.messageId + '/audio')
  try { await audio.play() }
  catch {
    if (attempt === audioGeneration) failedAudio()
    return
  }
  if (attempt !== audioGeneration) return
  playing.value = item.messageId
  if (item.authorId !== auth.account?.id && !item.voicePlayed && !playedVoice.value.has(item.messageId)) {
    playedVoice.value.add(item.messageId)
    pendingPlayed.add(item.messageId)
  }
  savePlayed(item.messageId)
}

watch(() => connection.frame, (frame) => {
  if (!frame || disposed) return
  if (frame.type === 'voice.played') {
    playedVoice.value.add(frame.messageId)
    pendingPlayed.delete(frame.messageId)
  }
  if (frame.type === 'session.ready') pendingPlayed.forEach(savePlayed)
  if (frame.type === 'notice.changed' || frame.type === 'session.ready') {
    noticeRevision.value++
    void refreshNotices()
  }
  if (frame.type === 'dialog.read') {
    const item = dialogs.value.find(entry => entry.dialogId === frame.dialogId)
    if (item) item.peerReadSeq = frame.readSeq
  }
  if (frame.type === 'session.ready' || frame.type === 'contact.changed' || frame.type === 'dialog.changed'
      || frame.type === 'message.created' || frame.type === 'message.ack') void refreshLists()
  if (frame.type === 'session.ready'
      || frame.type === 'message.created' && frame.message.dialogId === selected.value
      || frame.type === 'message.ack' && frame.dialogId === selected.value) void syncMessages()
  if (frame.type === 'dialog.changed' && frame.dialogId === selected.value && historyActive) {
    openTranscripts.value.clear()
    highlight.value = undefined
    void loadLatest(frame.dialogId)
  }
  if (frame.type === 'error' && !frame.requestKey) error.value = frame.message
}, { flush: 'sync' })

watch(usingCallMicrophone, active => { if (active) stopAudio() })

watch(() => [route.path, route.query.dialog, route.query.panel, loading.value, consent.value?.requiresReview] as const,
  ([path, dialogId, target, busy, requiresReview]) => {
    if (path !== '/chat' || busy || requiresReview !== false) return
    if (typeof dialogId === 'string' && /^[1-9]\d{0,19}$/.test(dialogId)) {
      callSettings.value = editingConsent.value = false
      tab.value = 'dialogs'
      if (panel.value !== 'conversation' || selected.value !== dialogId) void openDialog(dialogId)
    } else if (target === 'contacts' || target === 'notices') {
      callSettings.value = editingConsent.value = false
      tab.value = target === 'contacts' ? 'contacts' : 'dialogs'
      leaveConversation(target === 'contacts' ? 'empty' : 'notices')
    } else return
    void router.replace({ path: '/chat' })
  }, { immediate: true })

function refreshOnFocus() {
  if (document.visibilityState !== 'visible' || consent.value?.requiresReview !== false) return
  pendingPlayed.forEach(savePlayed)
  void refreshLists()
  void syncMessages()
}

onMounted(() => {
  connection.setPresence(true)
  void init()
  document.addEventListener('visibilitychange', refreshOnFocus)
})
onBeforeUnmount(() => {
  connection.setPresence(false)
  disposed = true
  stopAudio()
  historyActive = false
  generation++
  document.removeEventListener('visibilitychange', refreshOnFocus)
})
</script>

<template>
  <section class="chat-page" aria-labelledby="chat-title">
    <header class="chat-heading">
      <h1 id="chat-title">聊天</h1>
      <div class="chat-actions">
        <button v-if="calls.enabled && consent && !consent.requiresReview && !editingConsent"
          class="text-button" @click="toggleCallSettings">语音通话设置</button>
        <button v-if="consent && !consent.requiresReview && !editingConsent" class="text-button" @click="editConsent">聊天授权</button>
      </div>
    </header>

    <p v-if="error" class="chat-error" role="alert">{{ error }}
      <button v-if="!consent" class="text-button" @click="init">重试</button>
    </p>
    <p v-if="calls.error && !calls.current" class="chat-error" role="alert">{{ calls.error }}</p>
    <p v-if="loading" role="status">正在加载聊天…</p>
    <section v-else-if="consent && (consent.requiresReview || editingConsent)" class="chat-consent" aria-labelledby="chat-consent-title">
      <h2 id="chat-consent-title">聊天授权</h2>
      <p>你发送的文字与语音条由知御服务器传输并在测试期间保存，仅双方账号可以读取。可以在消息菜单中从自己的会话隐藏一条记录。</p>
      <p v-if="processing?.transcription">点击「转文字」时，该条语音会交由 {{ processing.transcriptionProvider }} 识别，结果在当前会话中共享。</p>
      <label v-if="processing?.analysis && processing.transcription" class="consent-option">
        <input v-model="agreeAsr" type="checkbox" />
        允许将新语音用于 AI 对话分析。分析需要时，可交由 {{ processing.transcriptionProvider }} 转写。
      </label>
      <label v-if="processing?.analysis" class="consent-option">
        <input v-model="agreeAnalysis" type="checkbox" />
        允许双方发起风险分析，把所选新消息经过脱敏后交给 {{ processing.analysisProvider }} 处理。定向报告仅可能受损者可读，处理记录和报告保留 30 天。
      </label>
      <p v-if="processing?.analysis">只有双方授权之后发送的消息才可用于分析，可随时在此撤回分析用途授权。</p>
      <button class="button" :disabled="busy" @click="confirmConsent">{{ consent.requiresReview ? '确认并进入聊天' : '保存授权' }}</button>
      <button v-if="editingConsent && !consent.requiresReview" class="text-button" @click="editingConsent = false">取消</button>
    </section>

    <section v-else-if="consent && callSettings" class="chat-consent" aria-labelledby="call-settings-title">
      <h2 id="call-settings-title">语音通话设置</h2>
      <p>一对一通话使用火山引擎 RTC 传输麦克风声音。双方都启用后，才能拨打和接听。接通后可分别选择是否录音，双方同意才会开始。录音保存 7 天，可随时停止，挂断后自行选择是否分析。</p>
      <div class="chat-actions">
        <button v-if="!calls.disclosure?.acknowledged" class="button" :disabled="calls.busy || !calls.disclosure"
          @click="saveCallDisclosure(true)">知悉并启用</button>
        <button v-else class="button button-light" :disabled="calls.busy" @click="saveCallDisclosure(false)">关闭语音通话</button>
        <button class="text-button" @click="callSettings = false">返回聊天</button>
      </div>
    </section>
    <div v-else-if="consent" class="chat-layout" :class="{ 'chat-detail-open': panel !== 'empty' }">
      <aside class="chat-sidebar" aria-label="聊天导航">
        <div class="chat-tabs" aria-label="聊天列表">
          <button :aria-pressed="tab === 'dialogs'" @click="tab = 'dialogs'">会话</button>
          <button :aria-pressed="tab === 'contacts'" @click="tab = 'contacts'">通讯录</button>
        </div>
        <template v-if="tab === 'dialogs'">
          <button class="chat-row official" :aria-current="panel === 'notices' ? 'true' : undefined" @click="leaveConversation('notices')">
            <span class="chat-avatar" aria-hidden="true">知</span><strong>知御官方通告</strong>
            <span v-if="noticeUnread" class="chat-unread" :aria-label="noticeUnread + ' 条未读通告'">{{ noticeUnread }}</span>
          </button>
          <button v-for="item in dialogs" :key="item.dialogId" class="chat-row"
            :aria-current="panel === 'conversation' && selected === item.dialogId ? 'true' : undefined"
            @click="openDialog(item.dialogId)">
            <span class="chat-avatar" aria-hidden="true">{{ item.peer.username.slice(0, 1) }}</span>
            <span class="chat-row-text"><strong>{{ item.peer.username }}</strong><small v-if="item.lastVisible">{{ previewMessage(item.lastVisible) }}</small></span>
            <span v-if="item.unreadCount" class="chat-unread" :aria-label="item.unreadCount + ' 条未读'">{{ item.unreadCount }}</span>
          </button>
          <p v-if="!dialogs.length" class="chat-side-note">暂无会话</p>
        </template>
        <template v-else>
          <form class="chat-search" @submit.prevent="search">
            <label for="chat-username">添加好友</label>
            <div><input id="chat-username" v-model="username" placeholder="输入完整用户名" autocomplete="off" required />
              <button class="button button-light" :disabled="busy">搜索</button></div>
          </form>
          <div v-if="match" class="chat-contact">
            <strong>{{ match.user.username }}</strong>
            <button v-if="match.relation === 'NONE'" class="text-button" :disabled="busy" @click="addFriend(match)">申请好友</button>
            <small v-else>{{ { INCOMING: '收到申请', OUTGOING: '等待确认', ACTIVE: '已是好友' }[match.relation] }}</small>
          </div>
          <p v-else-if="queryPerformed" class="chat-side-note">没有找到此用户名</p>
          <h2>好友申请</h2>
          <p v-if="!invites.length" class="chat-side-note">暂无申请</p>
          <div v-for="invite in invites" :key="invite.inviteId" class="chat-contact">
            <strong>{{ invite.applicant.userId === auth.account?.id ? invite.recipient.username : invite.applicant.username }}</strong>
            <div v-if="invite.recipient.userId === auth.account?.id && invite.status === 'PENDING'" class="chat-actions">
              <button class="text-button" :disabled="busy" @click="decide(invite, 'ACCEPT')">同意</button>
              <button class="text-button" :disabled="busy" @click="decide(invite, 'REJECT')">拒绝</button>
            </div>
            <small v-else>{{ { PENDING: '等待确认', ACCEPTED: '已同意', REJECTED: '已拒绝' }[invite.status] }}</small>
          </div>
          <h2>好友</h2>
          <p v-if="!friends.length" class="chat-side-note">暂无好友</p>
          <div v-for="friend in friends" :key="friend.dialogId" class="chat-contact">
            <span class="chat-contact-name">
              <button class="text-button" @click="openDialog(friend.dialogId)">{{ friend.user.username }}</button>
              <small class="chat-presence" :class="{ online: friend.online }">{{ friend.online ? '在线' : '离线' }}</small>
            </span>
            <button class="text-button" :disabled="busy" @click="removeFriend(friend)">解除好友</button>
          </div>
        </template>
      </aside>

      <section class="chat-main" aria-label="会话内容" @click.self="menu = undefined">
        <header v-if="panel !== 'empty'" class="chat-thread-heading">
          <button class="text-button chat-back" @click="leaveConversation('empty')">返回列表</button>
          <h2>{{ panel === 'notices' ? '知御官方通告' : dialog?.peer.username || '会话' }}</h2>
          <div class="chat-thread-actions">
            <small v-if="panel === 'conversation'" role="status">{{ connection.status === 'ready' ? '已连接' : '正在重连' }}</small>
            <button v-if="panel === 'conversation' && calls.enabled" class="text-button" :disabled="busy"
              @click="listCallHistory()">通话记录</button>
            <button v-if="panel === 'conversation' && dialog?.active && processing?.analysis && consent.analysis && !analyzing"
              class="text-button" @click="analyzing = true">分析对话</button>
            <button v-if="panel === 'conversation' && dialog?.active && calls.enabled" type="button"
              class="chat-call-icon-button" :disabled="calls.active || calls.busy" aria-label="语音通话" title="语音通话"
              @click="dialCall">
              <svg viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" stroke-width="1.8"
                stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                <path d="M6.6 10.8a15.7 15.7 0 0 0 6.6 6.6l2.2-2.2a1 1 0 0 1 1-.24 11.4 11.4 0 0 0 3.6.57 1 1 0 0 1 1 1V20a1 1 0 0 1-1 1A17 17 0 0 1 3 4a1 1 0 0 1 1-1h3.5a1 1 0 0 1 1 1c0 1.25.2 2.46.57 3.6a1 1 0 0 1-.25 1z" />
              </svg>
            </button>
          </div>
        </header>

        <div v-if="panel === 'empty'" class="chat-empty">{{ defaultPrompt }}</div>
        <ChatNotices v-else-if="panel === 'notices'" :revision="noticeRevision" @locate="locate" @unread="noticeUnread = $event" />
        <template v-else>
          <audio ref="player" preload="none" @ended="player?.ended && stopAudio()"
            @error="activeVoice && player?.error && failedAudio()"></audio>
          <section v-if="callDetail" class="chat-call-record" aria-label="通话详情">
            <strong>{{ callDetail.peerUsername }} · {{ callLabels[callDetail.status] }}</strong>
            <p>{{ formatter.format(new Date(callDetail.dialedAt)) }} · {{ Math.floor(callDetail.durationMs / 1000) }} 秒</p>
            <p v-if="['OFF', 'PENDING'].includes(callDetail.recordingStatus)">本次未开启录音。</p>
            <ChatCallRecording v-else :key="callDetail.callId" :call="callDetail" :evidence="highlight" />
            <button class="text-button" @click="callDetail = undefined">关闭详情</button>
          </section>
          <section v-else-if="callHistory" class="chat-call-record" aria-label="通话记录">
            <strong>通话记录</strong>
            <p v-if="!callHistory.length">暂无通话记录</p>
            <ul v-else>
              <li v-for="item in callHistory" :key="item.callId">
                <button class="text-button" @click="showCallDetails(item.callId)">
                  {{ formatter.format(new Date(item.dialedAt)) }} · {{ callLabels[item.status] }}
                </button>
              </li>
            </ul>
            <button v-if="callHistoryCursor" class="text-button" :disabled="busy" @click="listCallHistory(true)">更多通话</button>
            <button class="text-button" @click="callHistory = undefined">关闭记录</button>
          </section>
          <div ref="messageList" class="chat-messages" aria-label="聊天记录">
            <button v-if="older" class="text-button chat-older" :disabled="historyLoading" @click="loadOlder">加载更早消息</button>
            <p v-if="!messages.length && !pending.length" class="chat-empty">{{ historyLoading ? '正在加载消息…' : '还没有消息' }}</p>
            <article v-for="item in messages" :id="'chat-msg-' + item.messageId" :key="item.messageId" class="chat-message"
              :class="{ own: item.authorId === auth.account?.id, 'chat-highlight': highlight?.messageId === item.messageId }"
              @contextmenu.prevent="menu = item.messageId">
              <time :datetime="item.sentAt">{{ formatter.format(new Date(item.sentAt)) }}</time>
              <small v-if="item.authorId === auth.account?.id" class="chat-read-status" :class="{ read: isRead(item) }">{{ isRead(item) ? '已读' : '未读' }}</small>
              <div class="chat-message-line">
                <input v-if="analyzing && item.kind !== 'CALL'" type="checkbox" :aria-label="'选择 ' + formatter.format(new Date(item.sentAt)) + ' 的消息'"
                  :checked="selection.includes(item.messageId)" @change="checkMessage(item.messageId, $event)" />
                <p v-if="item.kind === 'TEXT' && highlight?.messageId === item.messageId">
                  <template v-for="(fragment, index) in splitQuote(item.text, highlight.quote)" :key="index"><mark v-if="index === 1 && fragment">{{ fragment }}</mark><template v-else>{{ fragment }}</template></template>
                </p>
                <p v-else-if="item.kind === 'TEXT'">{{ item.text }}</p>
                <ChatVoiceBubble v-else-if="item.kind === 'VOICE'" :duration-ms="item.durationMs"
                  :own="item.authorId === auth.account?.id" :unplayed="item.authorId !== auth.account?.id && !item.voicePlayed && !playedVoice.has(item.messageId)"
                  :active="activeVoice === item.messageId" :playing="playing === item.messageId" :disabled="usingCallMicrophone"
                  @toggle="playVoice(item)" />
                <button v-else-if="item.kind === 'CALL'" type="button" class="button button-light" @click="showCallDetails(item.callId)">语音通话详情</button>
                <button v-if="item.kind === 'VOICE'" type="button" class="text-button chat-transcript-toggle"
                  :aria-expanded="openTranscripts.has(item.messageId)"
                  :aria-controls="openTranscripts.has(item.messageId) ? 'chat-transcript-' + item.messageId : undefined"
                  :title="!openTranscripts.has(item.messageId) && processing?.transcription ? `由 ${processing.transcriptionProvider} 识别，结果在会话中共享` : undefined"
                  @click="toggleTranscript(item.messageId)">{{ openTranscripts.has(item.messageId) ? '收起' : '转文字' }}</button>
                <button class="chat-menu-button" :aria-expanded="menu === item.messageId" aria-label="消息操作"
                  @click="menu = menu === item.messageId ? undefined : item.messageId">⋯</button>
              </div>
              <button v-if="menu === item.messageId" class="text-button" :disabled="busy" @click="hide(item)">仅为我删除</button>
              <ChatTranscript v-if="openTranscripts.has(item.messageId)" :id="'chat-transcript-' + item.messageId"
                :message-id="item.messageId" :available="processing?.transcription === true" :own="item.authorId === auth.account?.id" />
            </article>
            <article v-for="item in pending" :key="item.requestKey" class="chat-message own">
              <div class="chat-message-line"><p>{{ item.text }}</p></div>
              <small v-if="item.error" role="status">{{ item.error }}
                <button class="text-button" @click="connection.resend(item)">重试</button>
                <button class="text-button" @click="connection.discard(item.requestKey)">移除</button>
              </small>
              <small v-else role="status">发送中…</small>
            </article>
          </div>
          <ChatAnalysisPanel v-if="analyzing && dialog?.active" :key="dialog.dialogId" :dialog-id="dialog.dialogId"
            :message-ids="selection" @close="closeAnalysis" @completed="refreshNotices" />
          <form v-else-if="dialog?.active" class="chat-compose" @submit.prevent="submit">
            <div class="chat-compose-box">
              <div class="chat-compose-field">
                <textarea ref="draftBox" v-model="draft" rows="2" aria-label="输入消息" placeholder="输入消息" @keydown="keySend"></textarea>
              </div>
              <div class="chat-compose-actions">
                <ChatVoiceButton v-if="!usingCallMicrophone" :key="dialog.dialogId"
                  :send="chatApi.sendVoice.bind(null, dialog.dialogId)" :disabled="dictating"
                  @activity="sendingVoice = $event" @sent="syncMessages" />
                <div class="chat-send-actions">
                  <VoiceRecorder v-if="!usingCallMicrophone" :key="dialog.dialogId" compact purpose="CHAT"
                    label="语音输入" :max-seconds="60" :show-result="false" :disabled="sendingVoice"
                    @activity="dictating = $event" @transcribed="insertDictation" />
                  <button class="button chat-send-button"
                    :disabled="dictating || connection.status !== 'ready' || !draft.trim() || [...draft].length > 2000">发送</button>
                </div>
              </div>
            </div>
          </form>
          <p v-else class="chat-compose chat-side-note">好友确认后可以发送消息。</p>
        </template>
      </section>
    </div>
  </section>
</template>

<style scoped>
.chat-page { width:var(--wrap); margin:26px auto; }
.chat-heading, .chat-thread-heading, .chat-contact { display:flex; align-items:center; justify-content:space-between; gap:12px; }
.chat-heading h1 { margin:0 0 14px; }
.chat-layout { display:grid; grid-template-columns:minmax(225px, 28%) minmax(0,1fr); border:1px solid var(--border); border-radius:6px; background:var(--surface); overflow:hidden; min-height:530px; height:min(680px, 77dvh); }
.chat-sidebar { border-right:1px solid var(--border); overflow:auto; background:#f3f6f7; }
.chat-tabs { display:grid; grid-template-columns:1fr 1fr; gap:8px; padding:10px; border-bottom:1px solid var(--border); }
.chat-tabs button, .chat-row, .chat-menu-button { color:var(--ink); background:transparent; border:0; font:inherit; cursor:pointer; }
.chat-tabs button { padding:8px; border-radius:4px; }
.chat-tabs button[aria-pressed=true], .chat-row[aria-current=true] { background:#dde8ef; }
.chat-row { width:100%; display:flex; align-items:center; gap:10px; padding:11px 14px; text-align:left; border-bottom:1px solid var(--border); }
.chat-row:hover { background:#e6eef3; }
.chat-avatar { width:36px; height:36px; display:grid; place-items:center; flex:none; border-radius:6px; background:#dae6ed; font-weight:700; }
.official .chat-avatar { background:#233b54; color:#fff; }
.chat-row-text { min-width:0; display:grid; flex:1; }
.chat-row-text small { overflow:hidden; white-space:nowrap; text-overflow:ellipsis; }
.chat-unread { background:#273f57; border-radius:30px; min-width:22px; padding:3px 6px; color:#fff; font-size:12px; text-align:center; }
.chat-side-note, .chat-main small, .chat-sidebar small, time, .chat-empty { color:var(--muted); }
.chat-side-note { margin:10px 14px; }
.chat-sidebar h2, .chat-search { font-size:14px; margin:12px 14px 6px; }
.chat-search label { display:block; margin-bottom:6px; font-weight:700; }
.chat-search > div, .chat-actions { display:flex; gap:8px; }
.chat-search input, .chat-compose textarea { min-width:0; width:100%; border:1px solid var(--border); border-radius:4px; background:white; color:var(--ink); font:inherit; padding:8px 10px; }
.chat-search .button { flex:none; padding:6px 9px; }
.chat-contact { margin:0 10px; padding:8px 4px; border-bottom:1px solid var(--border); }
.chat-contact-name { display:flex; align-items:center; gap:8px; min-width:0; }
.chat-presence { display:inline-flex; align-items:center; gap:4px; white-space:nowrap; }
.chat-presence::before { content:''; width:6px; height:6px; border-radius:50%; background:#a9b4bb; }
.chat-presence.online { color:#1f7a4d; }
.chat-presence.online::before { background:#2ca35f; }
.chat-main { min-width:0; min-height:0; display:flex; flex-direction:column; background:#f9faf9; }
.chat-thread-heading { flex-wrap:wrap; border-bottom:1px solid var(--border); padding:12px 18px; background:var(--surface); }
.chat-thread-heading h2 { margin:0; font-size:18px; }
.chat-thread-actions { display:flex; align-items:center; justify-content:flex-end; flex-wrap:wrap; gap:10px; margin-left:auto; }
.chat-call-icon-button { display:inline-flex; align-items:center; justify-content:center; flex:none; width:34px; height:34px; padding:0; border:0; border-radius:50%; background:transparent; color:var(--ink); cursor:pointer; }
.chat-call-icon-button:hover:not(:disabled), .chat-call-icon-button:focus-visible { background:#dce7ee; }
.chat-call-icon-button:disabled { color:var(--muted); cursor:default; opacity:.6; }
.chat-call-icon-button svg { display:block; }
.chat-empty { margin:auto; text-align:center; padding:26px; }
.chat-messages { display:flex; flex-direction:column; align-items:stretch; gap:12px; flex:1; overflow:auto; padding:16px 20px; }
.chat-older { align-self:center; }
.chat-message { max-width:78%; align-self:flex-start; }
.chat-message.own { align-self:flex-end; text-align:right; }
.chat-message time { font-size:11px; }
.chat-read-status { margin-left:6px; font-size:11px; color:var(--muted); }
.chat-read-status.read { color:#1f7a4d; }
.chat-message-line { display:flex; align-items:center; gap:4px; }
.chat-message-line p { margin:2px 0; padding:9px 12px; border-radius:8px; background:#e7eef2; white-space:pre-wrap; overflow-wrap:anywhere; text-align:left; }
.own .chat-message-line { flex-direction:row-reverse; }
.own .chat-message-line p { background:#dfede8; }
.chat-menu-button { border-radius:4px; padding:3px 7px; }
.chat-menu-button:hover, .chat-menu-button:focus-visible { background:#dce7ee; }
.chat-transcript-toggle { flex:none; font-size:12px; white-space:nowrap; }
.chat-compose { --chat-action-w:88px; --chat-action-font:14px; padding:10px 14px 12px; border-top:1px solid var(--border); background:var(--surface); }
form.chat-compose { flex:none; padding:6px 16px 14px; border-top:0; background:transparent; }
.chat-compose-box { display:flex; flex-direction:column; gap:10px; padding:12px 14px 10px; border:1px solid #c2d2de; border-radius:14px; background:#fff; }
.chat-compose-box:focus-within { border-color:#728da7; box-shadow:0 0 0 2px #dceaf4; }
.chat-compose-field { min-width:0; }
.chat-compose-actions { display:flex; flex-wrap:wrap; align-items:flex-start; gap:8px; }
.chat-send-actions { display:flex; flex-wrap:wrap; justify-content:flex-end; align-items:flex-start; gap:inherit; min-width:0; margin-left:auto; }
.chat-compose textarea { display:block; height:clamp(88px,12dvh,120px); resize:none; border:0; border-radius:0; background:transparent; padding:0; line-height:1.55; }
.chat-compose textarea:focus-visible { outline:none; }
.chat-compose-actions :deep(.hold-voice:not(.recording)) { background:#f2f6f9; border-color:#d4e0e8; color:var(--ink); }
.chat-compose-actions :deep(.hold-voice:not(.recording):hover) { background:#e6eef4; }
.chat-send-button { flex:none; width:var(--chat-action-w); min-width:var(--chat-action-w); height:36px; min-height:36px; padding:2px 6px; font-size:var(--chat-action-font); line-height:1.15; border-radius:8px; background:var(--navy); color:#fff; }
.chat-send-button:enabled:hover { background:#263f5b; }
.chat-send-button:disabled { background:#e7eef3; color:#506479; opacity:1; }
.chat-consent { max-width:690px; padding:18px 22px; border:1px solid var(--border); background:var(--surface); }
.chat-consent h2 { margin-top:0; }
.consent-option { display:block; margin:12px 0; }
.chat-highlight { outline:2px solid var(--accent); outline-offset:4px; }
.chat-call-record { max-height:32%; overflow:auto; border-bottom:1px solid var(--border); padding:8px 16px; background:var(--surface); }
.chat-call-record p { margin:4px 0; }
.chat-error { padding:8px 12px; background:#fff0e8; color:#842a1d; }
.chat-back { display:none; }
@media (max-width:680px) {
  .chat-layout { grid-template-columns:minmax(0,1fr); min-height:450px; height:72dvh; }
  .chat-sidebar { border-right:0; }
  .chat-layout:not(.chat-detail-open) .chat-main, .chat-detail-open .chat-sidebar { display:none; }
  .chat-back { display:inline; }
  .chat-message { max-width:90%; }
  .chat-compose { --chat-action-w:76px; --chat-action-font:12px; padding:10px 12px; }
  form.chat-compose { padding:5px 10px 10px; }
  .chat-compose-box { padding:9px 10px 8px; gap:8px; border-radius:12px; }
  .chat-compose textarea { height:76px; }
  .chat-compose-actions { gap:6px; }
}
</style>
