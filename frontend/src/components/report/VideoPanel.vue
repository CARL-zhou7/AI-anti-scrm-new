<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { ApiError } from '../../api/http'
import { isLocalShareLink, newRequestKey, sharePageUrl, tokenFromShareUrl, videoApi } from '../../api/video'
import type { VideoShare, VideoSummary } from '../../api/types'

/**
 * V4 WATCH video card. Generation is explicit (one click per completed rehearsal); a successful render never creates
 * a public link. Sharing is a second explicit click, scoped to the signed-in account so switching accounts cannot leak
 * a previous account's video or share state into this card.
 */
const props = defineProps<{ video: VideoSummary | null; sessionId: string; eligible: boolean; accountId: string }>()

const current = ref<VideoSummary | null>(props.video)
const busy = ref(false), error = ref('')
const modal = ref(false), copied = ref(false), revoked = ref(false)
const share = ref<{ shareId: string; token: string } | null>(null)
const shareBusy = ref(false), shareError = ref('')
const sharePending = ref(false)
const statusUnknown = ref(false)
let shareRequestKey = ''
let poll: ReturnType<typeof setTimeout> | undefined
let upgradeTimer: ReturnType<typeof setTimeout> | undefined
let upgradePolls = 0
const upgradeUnknown = ref(false)
const upgradeStatus = computed(() => current.value?.layoutUpgradeStatus)
const upgrading = computed(() => upgradeStatus.value === 'QUEUED' || upgradeStatus.value === 'RUNNING')
let polls = 0
let checkPolls = 0
let startedHere = false
let seq = 0

const videoId = computed(() => current.value?.videoId ?? '')
const pending = computed(() => current.value?.renderStatus === 'QUEUED' || current.value?.renderStatus === 'RUNNING')
const failed = computed(() => current.value?.renderStatus === 'FAILED' || current.value?.renderStatus === 'CANCELLED')
const succeeded = computed(() => current.value?.renderStatus === 'SUCCEEDED')
const full = computed(() => current.value?.kind === 'FULL')
const canShare = computed(() => succeeded.value && full.value && current.value?.shareCheck !== 'REJECTED')
const mediaUrl = computed(() => (videoId.value ? videoApi.mediaUrl(videoId.value, current.value?.layoutVersion) : ''))
const pageLink = computed(() => (share.value ? sharePageUrl(share.value.token) : ''))
// A localhost/127.0.0.1 link only opens on this machine; never present it as an external link.
const localShare = computed(() => !!pageLink.value && isLocalShareLink(pageLink.value))
const label = computed(() => current.value?.label || 'AI 模拟')
const failureText = computed(() => {
  const reason = current.value?.failureReason
  if (reason === 'FFMPEG_UNAVAILABLE') return '服务器未配置视频编码组件，暂时无法生成视频。'
  if (reason === 'LEASE_LOST') return '视频生成任务被中断，可以重试。'
  return reason ? `视频生成失败（${reason}），可以重试。` : '视频生成失败，可以重试。'
})
const shareCheckText = computed(() => current.value?.shareCheck === 'REJECTED'
  ? '该视频未通过分享检查，不能分享。' : '分享检查审核中，通过后可以生成链接。')

function message(cause: unknown): string {
  if (cause instanceof ApiError) {
    if (cause.status === 404) return '记录不存在或不可访问'
    return cause.message || '操作失败，请稍后重试'
  }
  return '操作失败，请稍后重试'
}

function scopeKey(id: string): string {
  return `anti-scam-share-${props.accountId || 'anonymous'}-${id}`
}
function readShare(id: string): { shareId: string; token: string } | null {
  try {
    const raw = localStorage.getItem(scopeKey(id))
    if (!raw) return null
    const parsed = JSON.parse(raw) as { shareId?: string; token?: string }
    return parsed.shareId && parsed.token ? { shareId: parsed.shareId, token: parsed.token } : null
  } catch { return null }
}
function writeShare(id: string, value: { shareId: string; token: string }) {
  try { localStorage.setItem(scopeKey(id), JSON.stringify(value)) } catch { /* private mode */ }
}
function clearShare(id: string) {
  try { localStorage.removeItem(scopeKey(id)) } catch { /* ignore */ }
}

function stopPoll() { if (poll) { clearTimeout(poll); poll = undefined } }

/** Every async continuation checks that the account, video row and local request counter are still the same. */
function stale(value: number, id: string, account: string): boolean {
  return value !== seq || props.accountId !== account || (videoId.value !== '' && videoId.value !== id)
}

function schedulePoll() {
  stopPoll()
  if (polls >= 60) {
    // End in an explicit "not confirmed yet" state instead of an endless spinner; never re-generate from here.
    if (pending.value) statusUnknown.value = true
    return
  }
  const mine = seq, id = videoId.value, account = props.accountId
  poll = setTimeout(async () => {
    polls++
    try {
      const value = await videoApi.view(id)
      if (stale(mine, id, account)) return
      current.value = value
      statusUnknown.value = false
      if (value.renderStatus === 'QUEUED' || value.renderStatus === 'RUNNING') schedulePoll()
      else onTerminal(value)
    } catch (cause) {
      if (stale(mine, id, account)) return
      error.value = message(cause)
      schedulePoll()
    }
  }, 2000)
}

/** A FULL video's deterministic share check runs after the encode; poll it only when the user asked to share. */
function scheduleCheckPoll() {
  if (checkPolls >= 30) return
  stopPoll()
  const mine = seq, id = videoId.value, account = props.accountId
  poll = setTimeout(async () => {
    checkPolls++
    try {
      const value = await videoApi.view(id)
      if (stale(mine, id, account)) return
      current.value = value
      if (value.shareCheck === 'PENDING') scheduleCheckPoll()
      else if (value.shareCheck === 'PASSED') {
        sharePending.value = false
        scheduleShare()
      } else {
        sharePending.value = false
      }
    } catch (cause) {
      if (stale(mine, id, account)) return
      shareError.value = message(cause)
      scheduleCheckPoll()
    }
  }, 2000)
}

function onTerminal(value: VideoSummary) {
  if (value.renderStatus !== 'SUCCEEDED') return
  if (startedHere) { startedHere = false; modal.value = true }
}

/** Resume status polling for a video that is already queued/running when the page is (re)opened. Read-only: no generate. */
function resumePolling() {
  if (!pending.value || poll || busy.value) return
  statusUnknown.value = false
  polls = 0
  schedulePoll()
}

/** The explicit way out of the "status not confirmed" state: re-check once, never start another generation. */
async function refreshStatus() {
  const value = current.value
  if (!value || busy.value) return
  const mine = seq, id = value.videoId, account = props.accountId
  busy.value = true; error.value = ''
  try {
    const result = await videoApi.view(id)
    if (stale(mine, id, account)) return
    current.value = result
    statusUnknown.value = false
    polls = 0
    if (result.renderStatus === 'QUEUED' || result.renderStatus === 'RUNNING') schedulePoll()
    else onTerminal(result)
  } catch (cause) {
    if (!stale(mine, id, account)) error.value = message(cause)
  } finally { if (mine === seq) busy.value = false }
}

function stopUpgradePoll() {
  clearTimeout(upgradeTimer)
  upgradeTimer = undefined
}

function resumeUpgradePolling() {
  if (!upgrading.value || upgradeTimer || upgradeUnknown.value) return
  if (upgradePolls >= 120) {
    upgradeUnknown.value = true
    return
  }
  upgradeTimer = setTimeout(() => {
    upgradeTimer = undefined
    upgradePolls++
    void updateLayout(false)
  }, 2500)
}

async function updateLayout(start: boolean) {
  const id = videoId.value, mine = seq, account = props.accountId
  if (!id || busy.value || (start && (!props.eligible || upgrading.value))) return
  busy.value = true
  error.value = ''
  try {
    const result = await (start ? videoApi.upgradeLayout(id) : videoApi.view(id))
    if (stale(mine, id, account)) return
    current.value = result
  } catch (cause) {
    if (!stale(mine, id, account)) error.value = message(cause)
  } finally {
    if (!stale(mine, id, account)) {
      busy.value = false
      resumeUpgradePolling()
    }
  }
}

function restartUpgradePoll(start: boolean) {
  stopUpgradePoll()
  upgradeUnknown.value = false
  upgradePolls = 0
  void updateLayout(start)
}

async function generate() {
  if (!props.eligible || busy.value || pending.value) return
  const mine = seq
  busy.value = true; error.value = ''
  try {
    const value = await videoApi.generate(props.sessionId, newRequestKey())
    if (mine !== seq) return
    current.value = value
    startedHere = true; polls = 0; statusUnknown.value = false
    if (value.renderStatus === 'QUEUED' || value.renderStatus === 'RUNNING') schedulePoll()
    else onTerminal(value)
  } catch (cause) {
    if (mine !== seq) return
    error.value = message(cause); startedHere = false
  } finally { if (mine === seq) busy.value = false }
}

async function retry() {
  if (busy.value || !failed.value) return
  const mine = seq, id = videoId.value
  busy.value = true; error.value = ''
  try {
    const value = await videoApi.retry(id)
    if (stale(mine, id, props.accountId)) return
    current.value = value
    startedHere = true; polls = 0; statusUnknown.value = false
    if (value.renderStatus === 'QUEUED' || value.renderStatus === 'RUNNING') schedulePoll()
  } catch (cause) {
    if (stale(mine, id, props.accountId)) return
    error.value = message(cause)
  } finally { if (mine === seq) busy.value = false }
}

function scheduleShare() {
  if (!shareRequestKey) shareRequestKey = newRequestKey()
  void performShare(shareRequestKey)
}

/** Explicit user action: the only path that may create a public link. */
async function startShare() {
  const value = current.value
  if (!value || !canShare.value || shareBusy.value || share.value) return
  shareBusy.value = true; shareError.value = ''
  shareRequestKey = newRequestKey()
  await performShare(shareRequestKey)
  shareBusy.value = false
}

async function performShare(key: string) {
  const mine = seq, id = videoId.value, account = props.accountId
  shareBusy.value = true
  try {
    const result = await videoApi.share(id, key)
    if (stale(mine, id, account)) return
    if ('shareId' in result) {
      const token = tokenFromShareUrl(result.url)
      share.value = { shareId: result.shareId, token }
      writeShare(id, share.value)
      shareRequestKey = ''
      sharePending.value = false
    } else {
      sharePending.value = true
      scheduleCheckPoll()
    }
  } catch (cause) {
    if (stale(mine, id, account)) return
    shareError.value = message(cause)
    if (!(cause instanceof ApiError && cause.status === 409)) shareRequestKey = ''
  } finally {
    if (!stale(mine, id, account)) shareBusy.value = false
  }
}

async function copyLink() {
  const link = pageLink.value
  if (!link) return
  let ok = false
  try {
    if (navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(link)
      ok = true
    }
  } catch {
    // The browser may not grant clipboard access.
  }
  if (pageLink.value !== link) return
  if (!ok) {
    const field = document.createElement('textarea')
    field.value = link
    field.setAttribute('readonly', '')
    field.style.position = 'fixed'
    field.style.left = '-9999px'
    const focused = document.activeElement
    document.body.appendChild(field)
    try {
      field.focus({ preventScroll: true })
      field.select()
      ok = typeof document.execCommand === 'function' && document.execCommand('copy')
    } catch {
      ok = false
    } finally {
      field.remove()
      if (focused instanceof HTMLElement) focused.focus()
    }
  }
  if (!ok) {
    shareError.value = '无法自动复制，请长按或选中链接复制。'
    return
  }
  shareError.value = ''
  copied.value = true
  setTimeout(() => { if (pageLink.value === link) copied.value = false }, 2000)
}

async function revokeShare() {
  const value = current.value, record = share.value
  if (!value || !record || shareBusy.value) return
  const mine = seq, id = value.videoId, account = props.accountId
  shareBusy.value = true; shareError.value = ''
  try {
    await videoApi.revokeShare(id, record.shareId)
    if (stale(mine, id, account)) return
    share.value = null
    clearShare(id)
    revoked.value = true
    shareRequestKey = ''
  } catch (cause) {
    if (stale(mine, id, account)) return
    shareError.value = message(cause)
  } finally {
    if (!stale(mine, id, account)) shareBusy.value = false
  }
}

async function restoreShare() {
  const value = current.value
  if (!value || !canShare.value) return
  const saved = readShare(value.videoId)
  if (!saved) return
  const mine = seq, id = value.videoId, account = props.accountId
  try {
    await videoApi.shared(saved.token)
    if (stale(mine, id, account)) return
    share.value = saved
  } catch {
    if (stale(mine, id, account)) return
    clearShare(id)
    share.value = null
  }
}

watch(() => props.video, value => {
  if (value && value.videoId !== current.value?.videoId) {
    seq++
    stopPoll(); stopUpgradePoll(); upgradePolls = 0; upgradeUnknown.value = false
    current.value = value
    statusUnknown.value = false
    share.value = null; revoked.value = false; sharePending.value = false
    void restoreShare()
    resumeUpgradePolling()
    if (value.renderStatus === 'QUEUED' || value.renderStatus === 'RUNNING') resumePolling()
  } else if (value && !busy.value) {
    current.value = value
    statusUnknown.value = false
    resumeUpgradePolling()
    if (value.renderStatus === 'QUEUED' || value.renderStatus === 'RUNNING') resumePolling()
    else { stopPoll(); onTerminal(value) }
  }
})
watch(upgrading, () => {
  if (upgrading.value) resumeUpgradePolling()
  else stopUpgradePoll()
})
watch(() => props.accountId, () => {
  stopUpgradePoll(); upgradePolls = 0; upgradeUnknown.value = false
  // Clear immediately: while the tab is switched to another account we must not keep showing the previous account's
  // video, even for a frame. A live row for the new account only comes back through props.video.
  seq++
  stopPoll()
  current.value = null
  busy.value = false; error.value = ''; modal.value = false; copied.value = false; revoked.value = false
  share.value = null; shareBusy.value = false; shareError.value = ''; sharePending.value = false
  shareRequestKey = ''; polls = 0; checkPolls = 0; startedHere = false; statusUnknown.value = false
})
onMounted(() => { void restoreShare(); resumePolling(); resumeUpgradePolling() })
onUnmounted(() => { seq++; stopPoll(); stopUpgradePoll() })
</script>

<template>
  <section v-if="current || eligible" class="configuration-section video-card" data-testid="video-card" aria-labelledby="video-title">
    <header class="video-head">
      <div>
        <span class="eyebrow">演绎视频</span>
        <h2 id="video-title">AI 模拟演绎视频</h2>
      </div>
      <span class="video-badge">{{ label }}</span>
    </header>

    <template v-if="!current">
      <button v-if="eligible" class="button button-primary" data-testid="video-generate" :disabled="busy" :aria-busy="busy" @click="generate">
        {{ busy ? '正在提交…' : '生成视频' }}
      </button>
      <p v-if="error" class="video-error" role="alert" data-testid="video-error">{{ error }}</p>
    </template>

    <template v-else>
      <template v-if="pending">
        <p v-if="!statusUnknown" class="video-status motion-pending" role="status" data-testid="video-generating">视频生成中，离开页面不影响生成进度……</p>
        <template v-else>
          <p class="video-note" role="status" data-testid="video-status-unknown">视频生成状态暂未确认，可稍后刷新查看。</p>
          <button class="button button-light" data-testid="video-refresh-status" :disabled="busy" :aria-busy="busy" @click="refreshStatus">
            {{ busy ? '正在刷新…' : '刷新状态' }}
          </button>
        </template>
      </template>
      <template v-else-if="failed">
        <p class="video-error" role="alert" data-testid="video-failed">{{ failureText }}</p>
        <button v-if="eligible" class="button button-primary" data-testid="video-retry" :disabled="busy" :aria-busy="busy" @click="retry">
          {{ busy ? '正在提交…' : '重试生成' }}
        </button>
      </template>
      <template v-else-if="succeeded">
        <p class="video-status" data-testid="video-ready">视频已生成</p>
        <video class="video-player" data-testid="video-player" :src="mediaUrl" controls preload="metadata"></video>
        <div class="video-actions">
          <button class="button button-primary" data-testid="video-open" @click="modal = true">
            {{ full ? '查看视频与分享' : '查看视频' }}
          </button>
          <a class="button button-light" data-testid="video-download" :href="mediaUrl" download="AI模拟演绎视频.mp4">下载视频</a>
          <button v-if="eligible && (upgradeStatus === 'AVAILABLE' || upgradeStatus === 'FAILED')"
            class="button button-light" data-testid="video-upgrade-layout" :disabled="busy" @click="restartUpgradePoll(true)">
            {{ upgradeStatus === 'FAILED' ? '重试更新' : '更新视频' }}
          </button>
          <button v-if="upgrading && upgradeUnknown" class="button button-light"
            :disabled="busy" @click="restartUpgradePoll(false)">刷新更新状态</button>
          <span v-if="!full" class="video-kind" data-testid="video-partial">未完成演练 · 仅本人可看</span>
        </div>
        <p v-if="upgrading && !upgradeUnknown" class="video-status" role="status">正在更新，旧片仍可播放。</p>
        <p v-else-if="upgradeStatus === 'FAILED'" class="video-error" role="alert">更新失败，旧片未受影响。</p>
        <p v-if="error" class="video-error" role="alert">{{ error }}</p>
      </template>
    </template>

    <div v-if="modal && current" class="video-modal" data-testid="video-modal" role="dialog" aria-modal="true" aria-labelledby="video-modal-title">
      <div class="video-modal-panel">
        <header class="video-modal-head">
          <h2 id="video-modal-title" data-testid="video-modal-title">视频制作好了</h2>
          <button class="video-close" type="button" aria-label="关闭" data-testid="video-close" @click="modal = false">×</button>
        </header>
        <p class="video-badge-line"><span class="video-badge">{{ label }}</span></p>
        <video v-if="succeeded" class="video-player video-player-small" :src="mediaUrl" controls preload="metadata"></video>
        <p v-if="current.kind !== 'FULL'" class="video-note" data-testid="video-modal-partial">
          本场演练未正常完成，视频标注“{{ label }} · 未完成”，仅本人可看，不能分享。
        </p>
        <template v-else>
          <template v-if="share">
            <p class="video-link-row">
              <a class="video-link" :href="pageLink" target="_blank" rel="noopener noreferrer" data-testid="video-share-link">{{ pageLink }}</a>
            </p>
            <p v-if="localShare" class="video-note video-local-share" role="status" data-testid="video-share-local">
              此链接仅限本机打开。
            </p>
            <div class="video-actions">
              <button class="button button-primary" data-testid="video-copy" @click="copyLink">{{ copied ? '已复制' : '复制链接' }}</button>
              <button class="button button-light" data-testid="video-revoke" :disabled="shareBusy" @click="revokeShare">
                {{ shareBusy ? '正在撤回…' : '撤回分享' }}
              </button>
            </div>
            <p v-if="copied" class="video-status" role="status" data-testid="video-copied">链接已复制到剪贴板。</p>
            <p v-if="revoked" class="video-status" role="status" data-testid="video-revoked">分享已撤回，旧链接和媒体请求均已失效。</p>
            <p v-if="shareError" class="video-error" role="alert" data-testid="video-share-error">{{ shareError }}</p>
          </template>
          <template v-else>
            <p v-if="sharePending" class="video-note motion-pending" role="status" data-testid="video-share-pending">分享检查审核中，通过后会自动生成链接……</p>
            <p v-else-if="current.shareCheck === 'REJECTED'" class="video-error" data-testid="video-share-rejected">该视频未通过分享检查，不能分享。</p>
            <template v-else-if="current.shareCheck === 'PENDING'">
              <p v-if="!sharePending" class="video-note motion-pending" data-testid="video-share-checking">{{ shareCheckText }}</p>
            </template>            <div class="video-actions">
              <button class="button button-primary" data-testid="video-share" :disabled="shareBusy || sharePending || !canShare" :aria-busy="shareBusy" @click="startShare">
                {{ shareBusy ? '正在生成链接…' : revoked ? '重新生成分享链接' : '分享' }}
              </button>
            </div>
            <p v-if="revoked && !share" class="video-status" role="status" data-testid="video-revoked">分享已撤回，旧链接和媒体请求均已失效。</p>
            <p v-if="shareError" class="video-error" role="alert" data-testid="video-share-error">{{ shareError }}</p>
          </template>
        </template>
      </div>
    </div>
  </section>
</template>

<style scoped>
.video-card { display: grid; gap: 14px; }
.video-head { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 8px 16px; }
.video-head h2, .video-modal-head h2 { margin: 0; }
.video-badge { display: inline-block; padding: 3px 10px; border-radius: 999px; background: #fbebd9; color: #8a4b1e; font-size: 12px; font-weight: 700; letter-spacing: .08em; white-space: nowrap; }
.video-player { width: 100%; max-height: 420px; border-radius: 10px; background: #0b1220; }
.video-player-small { max-height: 240px; }
.video-actions { display: flex; flex-wrap: wrap; align-items: center; gap: 10px; }
.video-kind { color: #6b5b45; font-size: 13px; }
.video-status { color: #4a5568; margin: 0; }
.video-note { margin: 0; color: #3f4b5b; }
.video-local-share { padding: 8px 12px; border-left: 3px solid #b45309; background: #fff7ed; font-size: 13px; }
.video-error { color: #b3261e; margin: 0; }
.video-link-row { margin: 0; }
.video-link { color: #1d4ed8; overflow-wrap: anywhere; }
.video-badge-line { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; margin: 0; }
.video-modal { position: fixed; inset: 0; z-index: 60; display: grid; place-items: center; padding: 20px; background: rgba(11, 18, 32, .62); }
.video-modal-panel { width: min(560px, 100%); max-height: 88vh; overflow: auto; display: grid; gap: 12px; padding: 22px; border-radius: 14px; background: #fff; box-shadow: 0 24px 60px rgba(11, 18, 32, .3); }
.video-modal-head { display: flex; align-items: center; justify-content: space-between; gap: 12px; }
.video-close { border: 0; background: transparent; font-size: 26px; line-height: 1; cursor: pointer; color: #5b6075; }
.video-close:focus-visible { outline: 2px solid currentColor; outline-offset: 2px; }
</style>
