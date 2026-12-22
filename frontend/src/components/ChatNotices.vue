<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import { chatApi, type Evidence, type Notice, type Report } from '../api/chat'

const props = defineProps<{ revision: number }>()
const emit = defineEmits<{ locate: [item: Evidence]; unread: [count: number] }>()
const notices = ref<Notice[]>([])
const cursor = ref<string>()
const report = ref<Report>()
const busy = ref(false)
const error = ref('')
const priority = { LOW: '低', MEDIUM: '中', HIGH: '高' } as const
let version = 0

async function refresh(append = false) {
  const request = ++version
  try {
    const result = await chatApi.notices(append ? cursor.value : undefined)
    if (request !== version) return
    notices.value = append ? [...notices.value, ...result.items] : result.items
    cursor.value = result.nextCursor
    emit('unread', result.unreadCount)
  } catch (problem) {
    if (request === version) error.value = problem instanceof Error ? problem.message : '无法读取通告。'
  }
}

async function open(notice: Notice) {
  if (busy.value) return
  busy.value = true
  error.value = ''
  try {
    const detail = notice.reportId ? await chatApi.report(notice.reportId) : undefined
    if (!notice.read) await chatApi.readNotice(notice.noticeId)
    report.value = detail
    await refresh()
  } catch (problem) { error.value = problem instanceof Error ? problem.message : '无法打开通告。' }
  finally { busy.value = false }
}
onMounted(() => { void refresh() })
watch(() => props.revision, () => {
  if (report.value) {
    void chatApi.report(report.value.reportId).then(current => { if (report.value?.reportId === current.reportId) report.value = current })
      .catch(() => { report.value = undefined })
  }
  void refresh()
})
</script>

<template>
  <div class="notices">
    <p v-if="error" role="alert">{{ error }}</p>
    <template v-if="report">
      <button class="text-button" @click="report = undefined">返回通告列表</button>
      <h3>{{ report.decision }}</h3>
      <p>风险强度 {{ report.score }} / 100 · {{ priority[report.level] }} · 峰值 {{ report.peakScore }}</p>
      <p v-if="report.partial">基于部分可用内容，有 {{ report.gaps.length }} 项缺失。</p>
      <h4>原句证据</h4>
      <ol>
        <li v-for="(item, index) in report.evidence" :key="index">
          <q>{{ item.quote }}</q><span> · {{ item.explanation }}</span>
          <button class="text-button" @click="emit('locate', item)">{{ item.kind === 'CALL' ? '定位通话录音' : '定位消息' }}</button>
        </li>
      </ol>
      <h4>风险变化</h4>
      <ol><li v-for="point in report.trajectory" :key="point.evidenceIndex">{{ point.score }} 分 · {{ point.reason }}</li></ol>
      <h4>如何核实</h4>
      <ul><li v-for="line in report.advice" :key="line">{{ line }}</li></ul>
      <template v-if="report.citations.length">
        <h4>参考资料</h4>
        <dl v-for="citation in report.citations" :key="citation.title + citation.version">
          <dt>{{ citation.title }} · {{ citation.sourceLabel }}</dt><dd>{{ citation.summary }}</dd>
        </dl>
      </template>
      <template v-if="report.recommendations.length">
        <h4>案例与演练</h4>
        <div v-for="item in report.recommendations" :key="item.title">
          <RouterLink v-if="item.kind === 'TRAINING' && item.route" :to="item.route">{{ item.title }}</RouterLink>
          <p v-else><strong>{{ item.title }}</strong> {{ item.summary }}</p>
        </div>
      </template>
    </template>
    <template v-else>
      <p v-if="!notices.length">暂无通告</p>
      <ul v-else class="notice-list">
        <li v-for="notice in notices" :key="notice.noticeId">
          <button class="text-button" :disabled="busy" @click="open(notice)">
            {{ notice.summary }}<small v-if="!notice.read"> · 未读</small>
          </button>
          <time :datetime="notice.createdAt">{{ new Date(notice.createdAt).toLocaleString('zh-CN') }}</time>
        </li>
      </ul>
      <button v-if="cursor" class="text-button" @click="refresh(true)">更多通告</button>
    </template>
  </div>
</template>

<style scoped>
.notices { padding:12px 20px 20px; flex:1; overflow:auto; }
.notice-list { padding:0; list-style:none; }
.notice-list li { display:flex; justify-content:space-between; align-items:center; gap:12px; border-bottom:1px solid var(--border); padding:10px 0; }
.notices time,.notices small { color:var(--muted); font-size:12px; }
.notices li,.notices q, .notices dd { overflow-wrap:anywhere; }
</style>
