<script setup lang="ts">
import { computed, onUnmounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ApiError } from '../api/http'
import { videoApi } from '../api/video'
import { personalHomeApi } from '../api/personalHome'
import type { PublicVideo } from '../api/types'
import { useAuthStore } from '../stores/auth'
import { isNewDetailOpening } from '../utils/detailOpening'

const route = useRoute()
const auth = useAuthStore()
const token = computed(() => String(route.params.token ?? ''))
const user = computed(() => auth.account?.role === 'USER' ? auth.account.id : '')
const view = ref<PublicVideo | null>(null)
const loading = ref(true), error = ref('')
const favorite = ref(false), busy = ref(false), favoriteError = ref('')
let request = 0

watch([token, user], async () => {
  const current = ++request
  const recordVisit = isNewDetailOpening(route.path)
  view.value = null
  favorite.value = false
  busy.value = false
  error.value = ''
  favoriteError.value = ''
  loading.value = true
  try {
    if (user.value) {
      const visit = await (recordVisit ? personalHomeApi.visitShare : personalHomeApi.viewShare)(token.value)
      if (current === request) {
        view.value = visit.shared ?? null
        favorite.value = visit.favorite
      }
    } else {
      const shared = await videoApi.shared(token.value)
      if (current === request) view.value = shared
    }
  } catch (cause) {
    if (current !== request) return
    error.value = cause instanceof ApiError && cause.status === 404
      ? '这个分享链接无效或已撤回（也可能已过期）。'
      : '视频暂时无法播放，请稍后重试。'
  } finally {
    if (current === request) loading.value = false
  }
}, { immediate: true })
onUnmounted(() => { request++ })

async function toggleFavorite() {
  const id = view.value?.videoId
  if (!user.value || !id || busy.value) return
  const current = request
  busy.value = true
  favoriteError.value = ''
  try {
    const result = await (favorite.value ? personalHomeApi.unfavorite(id) : personalHomeApi.favorite(id, token.value))
    if (current === request) favorite.value = result.active
  } catch (cause) {
    if (current === request) favoriteError.value = cause instanceof Error ? cause.message : '收藏操作失败'
  } finally {
    if (current === request) busy.value = false
  }
}
</script>

<template>
  <div class="share-page" data-testid="share-page">
    <main class="share-card" :aria-busy="loading">
      <span class="eyebrow">知御情景网 · 演绎视频</span>
      <p v-if="loading" class="share-status motion-pending" role="status">正在加载视频…</p>
      <section v-else-if="error" class="share-error" role="alert" data-testid="share-error">
        <h1>{{ error }}</h1>
        <p>链接失效后旧地址和媒体请求都无法再读取。</p>
        <RouterLink class="button button-light" to="/login">登录知御情景网</RouterLink>
      </section>
      <template v-else-if="view">
        <header class="share-head">
          <h1>AI 模拟演绎</h1>
          <span class="share-badge" data-testid="share-ai-label">{{ view.aiSimulated ? 'AI 模拟' : '演示视频' }}</span>
        </header>
        <video class="share-player" data-testid="share-player" :src="videoApi.sharedMediaUrl(token)" controls preload="metadata"></video>
        <p class="share-note" data-testid="share-label">{{ view.label }} · 本视频由 AI 模拟演绎，仅展示该版本的脱敏成片，不含真实事件、个人信息或会话数据。</p>
        <button v-if="user" class="button button-light" :disabled="busy" @click="toggleFavorite">
          {{ favorite ? '取消收藏' : '收藏视频' }}
        </button>
        <RouterLink v-else-if="!auth.account" class="button button-light" to="/login">登录后收藏视频</RouterLink>
        <p v-if="favoriteError" role="alert">{{ favoriteError }}</p>
      </template>
    </main>
  </div>
</template>

<style scoped>
.share-page { min-height: 100vh; display: grid; place-items: center; padding: 24px; background: #0b1220; }
.share-card { width: min(860px, 100%); display: grid; gap: 16px; padding: clamp(20px, 4vw, 34px); border-radius: 16px; background: #f7f9fc; box-shadow: 0 26px 70px rgba(0, 0, 0, .45); }
.share-head { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 10px; }
.share-head h1 { margin: 0; }
.share-badge { padding: 3px 10px; border-radius: 999px; background: #fbebd9; color: #8a4b1e; font-size: 12px; font-weight: 700; letter-spacing: .08em; }
.share-player { width: 100%; max-height: 60vh; border-radius: 12px; background: #000; }
.share-note { margin: 0; color: #3f4b5b; }
.share-status { margin: 0; }
.share-error h1 { font-size: clamp(22px, 3vw, 30px); }
</style>
