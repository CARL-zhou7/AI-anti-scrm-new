<script setup lang="ts">
import { computed, onUnmounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import type { Activity } from '../api/cases'
import { communityCaseLabel } from '../api/community'
import { personalHomeApi, type TrashItem } from '../api/personalHome'
import { newRequestKey } from '../api/video'
import MembershipIndicator from '../components/MembershipIndicator.vue'
import { useAuthStore } from '../stores/auth'
import { formatShanghai } from '../utils/time'
import HistoryView from './HistoryView.vue'

const categories = [
  { kind: 'WATCH', label: '演绎记录', empty: '' },
  { kind: 'REVERSE', label: '反向演练', empty: '暂无反向演练记录' },
  { kind: 'VIDEO', label: '我的视频', empty: '暂无视频，可从已完成的观看详情生成。' },
  { kind: 'FAVORITE', label: '收藏', empty: '暂无可访问的收藏视频' },
  { kind: 'FOOTPRINT', label: '足迹', empty: '暂无足迹' },
  { kind: 'TRASH', label: '回收站', empty: '暂无可恢复项目' },
  { kind: 'SUBMISSION', label: '本人投稿', empty: '暂无本人投稿' },
  { kind: 'CONTRIBUTION', label: '我的提议', empty: '暂无本人提议。' },
  { kind: 'REVIEW', label: '我的投票', empty: '暂无本人投票。' },
  { kind: 'BRANCH', label: '参与分支', empty: '暂无参与分支。' },
] as const

const route = useRoute()
const auth = useAuthStore()
const category = computed(() => categories.find(item => item.kind === route.query.kind) ?? categories[0])
const items = ref<Activity[]>([])
const trash = ref<TrashItem[]>([])
const cursor = ref<string>()
const loading = ref(false)
const error = ref('')
const actionError = ref('')
const busy = ref(false)
const restoreKeys = new Map<string, string>()
let request = 0

async function load(next?: string) {
  const current = ++request
  const kind = category.value.kind
  loading.value = true
  error.value = ''
  try {
    if (kind === 'TRASH') {
      const page = await personalHomeApi.trash(next)
      if (current !== request) return
      trash.value = [...(next ? trash.value : []), ...page.items]
      cursor.value = page.nextCursor
    } else {
      const page = await personalHomeApi.activity(kind, next)
      if (current !== request) return
      items.value = [...new Map([...(next ? items.value : []), ...page.items]
        .map(item => [`${item.mode ?? 'video'}:${item.targetId}`, item])).values()]
      cursor.value = page.nextCursor
    }
  } catch (cause) {
    if (current === request) error.value = cause instanceof Error ? cause.message : '读取记录失败，请重试'
  } finally {
    if (current === request) loading.value = false
  }
}

watch([category, () => auth.account?.id], () => {
  request++
  items.value = []
  trash.value = []
  cursor.value = undefined
  error.value = ''
  actionError.value = ''
  busy.value = false
  restoreKeys.clear()
  loading.value = false
  if (auth.account && category.value.kind !== 'WATCH') void load()
}, { immediate: true })
onUnmounted(() => { request++ })

function destination(item: Activity) {
  if (item.kind === 'SUBMISSION') return `/cases/${item.targetId}`
  if (item.topicId) return { path: `/community/cases/${item.topicId}`, query: {
    [item.kind === 'REVIEW' ? 'review' : item.kind === 'BRANCH' ? 'branch' : 'proposal']: item.targetId,
  } }
  if (item.mode === 'REVERSE') return item.status === 'RUNNING'
    ? { path: '/simulation', query: { reverseSession: item.targetId } }
    : `/simulations/${item.targetId}/report`
  if (item.kind === 'VIDEO' || item.kind === 'FAVORITE' || (item.kind === 'FOOTPRINT' && !item.mode)) {
    return `/me/videos/${item.targetId}`
  }
  return `/history/${item.targetId}`
}

function trashKey(item: TrashItem) {
  return `${item.kind}:${item.targetId}:${item.deletedAt}`
}

async function restore(item: TrashItem) {
  const id = trashKey(item)
  const key = restoreKeys.get(id) ?? newRequestKey()
  restoreKeys.set(id, key)
  await change(async () => { await personalHomeApi.restore(item, key) })
}

function removeReverse(id: string) {
  if (window.confirm('将此会话移入回收站？')) void change(() => personalHomeApi.remove('SESSION', id))
}

async function change(action: () => Promise<unknown>) {
  const current = request
  busy.value = true
  actionError.value = ''
  try {
    await action()
    if (current === request) {
      busy.value = false
      await load()
    }
  } catch (cause) {
    if (current === request) actionError.value = cause instanceof Error ? cause.message : '操作失败，请重试'
  } finally {
    if (current === request) busy.value = false
  }
}
</script>

<template>
  <div class="home-layout personal-home" data-testid="personal-home">
    <header class="configuration-section personal-heading">
      <h1>个人主页</h1>
      <p>{{ auth.account?.username }} · <MembershipIndicator /></p>
      <p class="field-help">记录时间均为北京时间。</p>
    </header>
    <nav class="personal-categories" aria-label="个人记录分类">
      <RouterLink v-for="item in categories" :key="item.kind"
        :to="{ path: '/me', query: item.kind === 'WATCH' ? {} : { kind: item.kind } }" custom v-slot="{ href, navigate }">
        <a :href="href" @click="navigate" :aria-current="category.kind === item.kind ? 'page' : undefined"
          :class="['button', category.kind === item.kind ? 'button-primary' : 'button-light']">{{ item.label }}</a>
      </RouterLink>
    </nav>
    <HistoryView v-if="category.kind === 'WATCH'" :key="auth.account?.id" embedded />
    <section v-else class="configuration-section" :aria-busy="loading">
      <h2>{{ category.label }}</h2>
      <p v-if="category.kind === 'FOOTPRINT'" class="field-help">显示最近 72 小时打开过且仍可访问的观看详情和视频，按最近打开时间排列。</p>
      <p v-if="category.kind === 'TRASH'" class="field-help">删除后 168 小时内可恢复。若所属会话也已删除，先恢复会话，再查看可单独恢复的视频。</p>
      <p v-if="loading" class="loading-state" role="status">正在读取记录…</p>
      <p v-if="error" role="alert">{{ error }}</p>
      <p v-if="actionError" role="alert">{{ actionError }}</p>
      <button v-if="error" class="button button-light" @click="load(cursor)">重新读取</button>
      <p v-if="!loading && !error && !items.length && !trash.length" data-testid="activity-empty">{{ category.empty }}</p>
      <RouterLink v-if="category.kind === 'REVERSE' && !loading && !error && !items.length"
        class="button button-primary" to="/configuration" data-testid="reverse-start">开始体验</RouterLink>
      <ul v-if="items.length" class="personal-activity">
        <li v-for="item in items" :key="`${item.mode ?? 'video'}:${item.targetId}`">
          <div v-if="item.topicId && (item.kind === 'CONTRIBUTION' || item.kind === 'BRANCH' || item.kind === 'REVIEW')" class="activity-case">
            <RouterLink :to="destination(item)">{{ item.title }}</RouterLink>
            <small>所属案例：{{ communityCaseLabel(item) }}</small>
          </div>
          <RouterLink v-else :to="destination(item)">{{ item.title }}</RouterLink>
          <small v-if="category.kind === 'FOOTPRINT'">{{ item.mode ? '观看详情' : '视频详情' }}</small>
          <time :datetime="item.at">{{ formatShanghai(item.at) }}</time>
          <button v-if="item.mode === 'REVERSE' && item.status !== 'RUNNING'" class="button button-light"
            :disabled="busy || loading" @click="removeReverse(item.targetId)">删除会话</button>
          <button v-if="category.kind === 'FAVORITE'" class="button button-light" :disabled="busy || loading"
            @click="change(() => personalHomeApi.unfavorite(item.targetId))">取消收藏</button>
        </li>
      </ul>
      <ul v-if="trash.length" class="personal-activity">
        <li v-for="item in trash" :key="trashKey(item)">
          <span>{{ item.kind === 'SESSION' ? '演练会话' : '教学视频' }} #{{ item.targetId }}</span>
          <time :datetime="item.purgeAt">{{ formatShanghai(item.purgeAt) }} 前可恢复</time>
          <button class="button button-light" :disabled="busy || loading" @click="restore(item)">恢复</button>
        </li>
      </ul>
      <button v-if="cursor && !error" class="button button-light" :disabled="loading || busy" @click="load(cursor)">加载更多</button>
    </section>
  </div>
</template>

<style scoped>
.personal-heading { border-top:3px solid var(--navy); background:var(--ice); }
.personal-heading p { margin:0 0 4px; color:var(--muted); overflow-wrap:anywhere; }
.personal-categories { display:flex; flex-wrap:wrap; gap:8px; margin-bottom:16px; }
.personal-activity { list-style:none; margin:0 0 12px; padding:0; }
.personal-activity li { display:flex; justify-content:space-between; flex-wrap:wrap; gap:4px 16px; padding:12px 0; border-top:1px solid var(--border); overflow-wrap:anywhere; }
.activity-case { display:grid; gap:4px; min-width:0; }
.activity-case small { color:var(--muted); }
.personal-activity time { color:var(--muted); font-size:14px; }
</style>
