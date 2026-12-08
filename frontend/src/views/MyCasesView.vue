<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { casesApi } from '../api/cases'
import type { Activity } from '../api/cases'
import { formatShanghai } from '../utils/time'

const items = ref<Activity[]>([]), cursor = ref<string | null>(null), hasMore = ref(false)
const busy = ref(true), error = ref('')

async function load(more = false) {
  busy.value = true; error.value = ''
  try {
    const page = await casesApi.activity(more && cursor.value ? cursor.value : undefined)
    items.value = [...new Map([...(more ? items.value : []), ...page.items].map(item => [item.targetId, item])).values()]
    cursor.value = page.nextCursor ?? null
    hasMore.value = Boolean(page.nextCursor)
  } catch (cause) { error.value = cause instanceof Error ? cause.message : '投稿记录加载失败，请重试' }
  finally { busy.value = false }
}
onMounted(() => load())
</script>

<template>
  <div class="home-layout case-page" data-testid="my-cases" :aria-busy="busy">
    <header class="configuration-section case-heading"><span class="eyebrow">我的记录</span><h1>我的真实案例</h1>
      <p>这里只列出本人提交的案例。未通过检查的案例保持私密，不会出现在社区；时间均为北京时间。</p>
      <RouterLink class="button button-primary" to="/cases/new" data-testid="new-case">提交新案例</RouterLink>
    </header>
    <p v-if="busy && !items.length" class="loading-state motion-pending" data-testid="cases-loading" role="status">正在读取投稿记录…</p>
    <section v-if="error" class="load-error" data-testid="cases-error" role="alert">
      <p>{{ error }}</p><button class="button button-primary" data-testid="cases-retry" :disabled="busy" @click="load(items.length > 0)">重新读取</button>
    </section>
    <section v-if="!busy && !error && !items.length" class="configuration-section" data-testid="cases-empty">
      <h2>还没有真实案例投稿</h2><p class="field-help">可以提交文字案例，并补充来源与涉案金额。</p>
    </section>
    <div v-if="items.length" class="history-ledger">
      <div class="history-ledger-head" aria-hidden="true"><span>提交时间</span><span>记录</span><span>操作</span></div>
      <ul class="history-list" data-testid="cases-list">
        <li v-for="item in items" :key="item.targetId">
          <RouterLink :to="`/cases/${item.targetId}`" class="configuration-section history-item case-item" data-testid="case-item">
            <time :datetime="item.at">{{ formatShanghai(item.at) }}</time>
            <h2>{{ item.title }}</h2>
            <span class="field-help">查看详情与状态 →</span>
          </RouterLink>
        </li>
      </ul>
    </div>
    <button v-if="hasMore && !error" class="button button-light" data-testid="cases-more" :disabled="busy" :aria-busy="busy" @click="load(true)">{{ busy ? '正在读取…' : '加载更多' }}</button>
  </div>
</template>

<style scoped>
.case-heading { border-top:3px solid var(--navy); background:var(--ice); }
.case-heading h1 { margin-bottom:8px; }
.case-heading p { color:var(--muted); margin:0 0 12px; }
.history-ledger { border:1px solid var(--border); border-radius:4px; overflow:hidden; background:var(--surface); margin-bottom:16px; }
.history-ledger-head,.case-item { display:grid; grid-template-columns:1fr 2fr auto; align-items:center; gap:5px 14px; padding:12px 16px; }
.history-ledger-head { background:#e2edf4; color:var(--muted); font-size:13px; font-weight:700; }
.history-list { padding:0; margin:0; list-style:none; }
.case-item { border:0; border-top:1px solid var(--border); border-radius:0; margin:0; color:inherit; overflow-wrap:anywhere; }
.case-item:hover,.case-item:focus-visible { background:#eaf4fb; outline-offset:-3px; }
.case-item time { color:var(--muted); font-variant-numeric:tabular-nums; font-size:14px; }
.case-item h2 { margin:0; font-size:15px; }
@media(max-width:640px) {
  .history-ledger-head { display:none; }
  .case-item { grid-template-columns:1fr; }
}
</style>
