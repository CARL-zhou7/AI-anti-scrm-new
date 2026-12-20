<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { communityApi, communityCaseLabel, type CommunityNotice } from '../api/community'
import { formatShanghai } from '../utils/time'
const emit = defineEmits<{ open: [notice: CommunityNotice] }>()

const items = ref<CommunityNotice[]>([]), error = ref(''), busy = ref(false), before = ref<string | null>(null)
let timer: ReturnType<typeof setTimeout> | undefined
let disposed = false
async function load(more = false) {
  if (busy.value || disposed) return
  busy.value = true; error.value = ''
  try {
    const page = await communityApi.notices(more ? before.value ?? undefined : undefined)
    if (disposed) return
    items.value = more ? [...items.value, ...page.items] : page.items
    before.value = page.nextBefore ?? null
  } catch (cause) { error.value = cause instanceof Error ? cause.message : '社区通知读取失败' }
  finally {
    busy.value = false
    clearTimeout(timer)
    if (!disposed) timer = setTimeout(() => { void load() }, 15000)
  }
}
async function read(item: CommunityNotice) {
  emit('open', item)
  if (item.read) return
  try { await communityApi.readNotice(item.noticeId); item.read = true }
  catch (cause) { error.value = cause instanceof Error ? cause.message : '通知状态更新失败' }
}
onMounted(() => { void load() })
onBeforeUnmount(() => { disposed = true; clearTimeout(timer) })
</script>

<template>
  <section v-if="items.length || error" class="configuration-section community-notices" data-testid="community-notices">
    <div class="section-heading"><h2>社区评议通知</h2><button class="text-button" :disabled="busy" @click="load()">刷新通知</button></div>
    <p v-if="error" class="inline-error" role="alert">{{ error }}</p>
    <ul>
      <li v-for="item in items" :key="item.noticeId" :class="{ unread: !item.read }" data-testid="community-notice">
        <RouterLink :to="{ path: `/community/cases/${item.topicId}`, query: { review: item.reviewId } }" @click="read(item)">
          {{ !item.read ? '未读：' : '' }}{{ communityCaseLabel(item) }} · {{ item.kind === 'CANDIDATE' ? '有新的评议' : item.kind === 'PUBLISHED' ? '评议已通过，版本已更新' : item.kind === 'SETTLED' ? '评议已结算' : '基础版本变化，需要重新评议' }}
        </RouterLink>
        <time>{{ formatShanghai(item.createdAt) }}</time>
      </li>
    </ul>
    <button v-if="before" class="text-button" :disabled="busy" @click="load(true)">更早通知</button>
  </section>
</template>

<style scoped>
.community-notices ul { list-style:none; padding:0; margin:10px 0; }
.community-notices li { padding:12px 0; border-top:1px solid var(--border); }
.community-notices a { display:block; line-height:1.6; overflow-wrap:anywhere; }
.community-notices time { display:block; margin-top:4px; color:var(--muted); font-size:12px; }
.unread a { font-weight:700; }
</style>
