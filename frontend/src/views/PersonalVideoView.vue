<script setup lang="ts">
import { computed, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { apiUrl } from '../api/http'
import { personalHomeApi, type VideoVisit } from '../api/personalHome'
import VideoPanel from '../components/report/VideoPanel.vue'
import { useAuthStore } from '../stores/auth'
import { isNewDetailOpening } from '../utils/detailOpening'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const id = computed(() => String(route.params.id))
const visit = ref<VideoVisit>()
const loading = ref(false)
const busy = ref(false)
const error = ref('')
const actionError = ref('')
let request = 0

async function load(recordVisit: boolean) {
  const current = ++request
  visit.value = undefined
  error.value = ''
  actionError.value = ''
  loading.value = !!auth.account
  busy.value = false
  if (!auth.account) return
  try {
    const result = await (recordVisit ? personalHomeApi.visitVideo : personalHomeApi.viewVideo)(id.value)
    if (current === request) visit.value = result
  } catch (cause) {
    if (current === request) error.value = cause instanceof Error ? cause.message : '视频暂时无法读取'
  } finally {
    if (current === request) loading.value = false
  }
}

watch([id, () => auth.account?.id], () => { void load(isNewDetailOpening(route.path)) }, { immediate: true })
onUnmounted(() => { request++ })

async function favorite() {
  const active = visit.value?.favorite
  await change(async () => {
    const result = await (active ? personalHomeApi.unfavorite(id.value) : personalHomeApi.favorite(id.value))
    return () => { if (visit.value) visit.value.favorite = result.active }
  })
}

async function remove() {
  if (!window.confirm('将此视频移入回收站？旧分享链接会立即失效。')) return
  await change(async () => {
    await personalHomeApi.remove('VIDEO', id.value)
    return () => { void router.push('/me?kind=TRASH') }
  })
}

async function change(action: () => Promise<() => void>) {
  const current = request
  actionError.value = ''
  busy.value = true
  try {
    const apply = await action()
    if (current === request) apply()
  } catch (cause) {
    if (current === request) actionError.value = cause instanceof Error ? cause.message : '操作失败，请重试'
  } finally {
    if (current === request) busy.value = false
  }
}
</script>

<template>
  <div class="home-layout" :aria-busy="loading">
    <nav class="configuration-section" aria-label="视频导航">
      <RouterLink class="button button-light" to="/me?kind=VIDEO">我的视频</RouterLink>
      <RouterLink class="button button-light" to="/me?kind=FAVORITE">收藏</RouterLink>
    </nav>
    <p v-if="loading" role="status">正在读取视频…</p>
    <section v-else-if="error" class="configuration-section">
      <p role="alert">{{ error }}</p>
      <button class="button button-light" @click="load(true)">重新读取</button>
    </section>
    <template v-else-if="visit">
      <section class="configuration-section">
        <h1>视频详情</h1>
        <RouterLink v-if="visit.video" class="button button-light" :to="`/history/${visit.video.sessionId}`">查看观看详情</RouterLink>
        <button v-if="visit.video || visit.favorite" class="button button-light" :disabled="busy" @click="favorite">
          {{ visit.favorite ? '取消收藏' : '收藏视频' }}
        </button>
        <button v-if="visit.video" class="button button-light" :disabled="busy" @click="remove">删除视频</button>
        <p v-if="actionError" role="alert">{{ actionError }}</p>
      </section>
      <VideoPanel v-if="visit.video" :video="visit.video" :session-id="visit.video.sessionId"
        :eligible="true" :account-id="auth.account?.id ?? ''" />
      <section v-else-if="visit.shared" class="configuration-section">
        <p>{{ visit.shared.label }}</p>
        <video :src="apiUrl(`/videos/${id}/saved-media`)" controls preload="metadata" style="max-width: 100%" />
      </section>
    </template>
  </div>
</template>
