<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { ApiError } from '../api/http'
import { videoApi } from '../api/video'
import type { PublicVideo } from '../api/types'

const route = useRoute()
const token = String(route.params.token ?? '')
const view = ref<PublicVideo | null>(null)
const loading = ref(true), error = ref('')

onMounted(async () => {
  try {
    view.value = await videoApi.shared(token)
  } catch (cause) {
    error.value = cause instanceof ApiError && cause.status === 404
      ? '这个分享链接无效或已撤回。'
      : '视频暂时无法播放，请稍后重试。'
  } finally {
    loading.value = false
  }
})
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
