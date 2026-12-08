<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ApiError } from '../api/http'
import {
  casesApi, categoryText, newRequestKey, sourceTypeLabel, verdictLabel, visibilityLabel,
} from '../api/cases'
import type { Appeal, CaseDetail } from '../api/cases'

const route = useRoute()
const detail = ref<CaseDetail | null>(null), busy = ref(true), error = ref('')
const appealOpen = ref(false), appealReason = ref(''), appealBusy = ref(false), appealError = ref('')
const appeal = ref<Appeal | null>(null), appealKey = ref(newRequestKey())

const topicId = computed(() => String(route.params.id))
const versionId = computed(() => typeof route.query.versionId === 'string' ? route.query.versionId : undefined)
const isCurrent = computed(() => !versionId.value)
const canAppeal = computed(() => Boolean(detail.value && isCurrent.value
  && (detail.value.visibility === 'RETURNED' || ['REJECT', 'HOLD'].includes(detail.value.reviewVerdict))))
const passedThreshold = computed(() => Boolean(detail.value && detail.value.reviewVerdict === 'PASS'
  && (detail.value.stars ?? 0) >= 3))

async function load() {
  busy.value = true; error.value = ''
  try { detail.value = await casesApi.get(topicId.value, versionId.value) }
  catch (cause) {
    error.value = cause instanceof ApiError
      ? (cause.status === 404 ? '找不到这条投稿，或它不属于当前账户' : cause.message)
      : '投稿详情加载失败，请重试'
  } finally { busy.value = false }
}
watch(() => [route.params.id, route.query.versionId], load, { immediate: true })

function amountText(value: number | null | undefined) {
  if (value === null || value === undefined) return '未填写（金额未知）'
  return value === 0 ? '明确为零元' : `${value.toLocaleString('zh-CN')} 元`
}
function openAppeal() {
  appealOpen.value = true; appealError.value = ''; appealKey.value = newRequestKey()
}
async function submitAppeal() {
  if (!detail.value) return
  appealError.value = ''
  if (!appealReason.value.trim()) { appealError.value = '请填写申诉理由'; return }
  if (appealReason.value.length > 16000) { appealError.value = '申诉理由最多 16000 字'; return }
  appealBusy.value = true
  try {
    appeal.value = await casesApi.appeal(topicId.value, {
      versionId: detail.value.versionId, reason: appealReason.value, requestKey: appealKey.value,
    })
    appealOpen.value = false
  } catch (cause) {
    appealError.value = cause instanceof ApiError ? cause.message : '申诉提交失败，请稍后重试；已保留填写内容'
  } finally { appealBusy.value = false }
}
</script>

<template>
  <div class="home-layout case-page" data-testid="case-detail" :aria-busy="busy">
    <RouterLink class="back-link" to="/cases">← 返回我的投稿</RouterLink>
    <p v-if="busy" class="loading-state motion-pending" role="status">正在读取投稿详情…</p>
    <section v-else-if="error" class="load-error" data-testid="case-detail-error" role="alert">
      <p>{{ error }}</p><button class="button button-primary" @click="load">重新读取</button>
    </section>
    <template v-else-if="detail">
      <header class="configuration-section case-heading">
        <span class="eyebrow">{{ categoryText(detail.category) }}<template v-if="!isCurrent"> · 历史版本</template></span>
        <h1>真实案例投稿</h1>
        <div class="case-badges">
          <span data-testid="case-visibility">{{ visibilityLabel[detail.visibility] }}</span>
          <span data-testid="case-verdict">{{ verdictLabel[detail.reviewVerdict] }}</span>
          <span v-if="detail.stars" data-testid="case-stars">完整度 {{ '★'.repeat(detail.stars) }}{{ '☆'.repeat(5 - detail.stars) }}（{{ detail.stars }} / 5）</span>
        </div>
        <p v-if="passedThreshold" class="threshold-note" data-testid="case-threshold">已达到社区准入的完整度门槛，但不会自动发布；当前仍为私密，是否进入社区由后续独立流程决定。</p>
        <p v-else-if="detail.visibility === 'RETURNED'" class="threshold-note">案例已退回，原稿保留。你可以根据缺失项和补充问题修订后再次提交。</p>
      </header>

      <section class="configuration-section" data-testid="case-text-section">
        <h2>案例正文</h2>
        <p class="case-text">{{ detail.text }}</p>
      </section>

      <section class="configuration-section">
        <h2>审核与完整度</h2>
        <dl class="case-facts">
          <div><dt>可见性</dt><dd>{{ visibilityLabel[detail.visibility] }}</dd></div>
          <div><dt>内容检查</dt><dd>{{ verdictLabel[detail.reviewVerdict] }}</dd></div>
          <div><dt>涉案金额</dt><dd data-testid="case-amount">{{ amountText(detail.reportedAmountYuan) }}</dd></div>
        </dl>
        <template v-if="detail.missing.length"><h3>缺失信息</h3><ul data-testid="case-missing"><li v-for="item in detail.missing" :key="item">{{ item }}</li></ul></template>
        <template v-if="detail.questions.length"><h3>补充问题（最多五轮）</h3><ol data-testid="case-questions"><li v-for="question in detail.questions" :key="question">{{ question }}</li></ol><p class="field-help">修订时可逐条回答；不确定可以回答“未知”或“跳过”。第五轮后仍可继续手工改稿，但不会重置追问轮次。</p></template>
        <p v-else class="field-help">当前没有待回答的补充问题。</p>
      </section>

      <section class="configuration-section">
        <h2>来源与摘录</h2>
        <ul v-if="detail.sources.length" class="case-sources" data-testid="case-sources"><li v-for="source in detail.sources" :key="source.id"><strong>{{ sourceTypeLabel[source.type] }}</strong><span>{{ source.quote }}</span></li></ul>
        <p v-else class="field-help">没有提供来源，完整度最多为 3 星。</p>
      </section>

      <section class="configuration-section case-actions">
        <RouterLink v-if="isCurrent" class="button button-primary" :to="`/cases/${detail.topicId}/revise`" data-testid="case-revise">修订案例</RouterLink>
        <button v-if="canAppeal && !appeal" class="button button-light" data-testid="case-appeal-open" @click="openAppeal">对本次决定申诉</button>
        <span v-if="!isCurrent" class="field-help">历史版本为只读；请返回当前版本查看可执行操作。</span>
      </section>

      <section v-if="appeal" class="configuration-section success-message" data-testid="case-appeal-result" role="status">
        已提交人工复核申诉（{{ appeal.status }}）。申诉不会自动公开案例，也不会改变当前可见性。
      </section>

      <form v-if="appealOpen && !appeal" class="configuration-section case-form" @submit.prevent="submitAppeal">
        <h2>申诉</h2>
        <p class="field-help">仅可对已退回或未通过/待复核的决定申诉。请说明具体事实，不要填写与本次案例无关的个人信息。</p>
        <label><span>申诉理由</span><textarea v-model="appealReason" rows="5" maxlength="16000" data-testid="appeal-reason"></textarea></label>
        <p v-if="appealError" class="error-message" data-testid="appeal-error" role="alert">{{ appealError }}</p>
        <div class="case-actions">
          <button class="button button-primary" type="submit" data-testid="appeal-submit" :disabled="appealBusy" :aria-busy="appealBusy">{{ appealBusy ? '正在提交…' : '提交申诉' }}</button>
          <button class="button button-light" type="button" @click="appealOpen = false">取消</button>
        </div>
      </form>
    </template>
  </div>
</template>

<style scoped>
.case-heading { border-top:3px solid var(--navy); background:var(--ice); }
.case-heading h1 { margin-bottom:8px; }
.case-badges { display:flex; flex-wrap:wrap; gap:6px; margin:10px 0; }
.case-badges span { border:1px solid #bed0df; border-radius:3px; background:#e3eef5; padding:4px 7px; font-size:13px; }
.threshold-note { border-left:4px solid #c79a45; background:#fdf7e8; padding:9px 12px; color:#5a4a2a; font-size:14px; }
.case-text { white-space:pre-wrap; overflow-wrap:anywhere; line-height:1.75; }
.case-facts { display:grid; grid-template-columns:repeat(auto-fit,minmax(180px,1fr)); gap:10px; margin:0; }
.case-facts div { border:1px solid var(--border); border-radius:4px; padding:10px; }
.case-facts dt { color:var(--muted); font-size:12px; }
.case-facts dd { margin:4px 0 0; font-weight:700; }
.case-sources { list-style:none; padding:0; margin:0; display:grid; gap:8px; }
.case-sources li { border:1px solid var(--border); border-radius:4px; padding:10px; display:grid; gap:4px; overflow-wrap:anywhere; }
.case-sources span { color:var(--muted); }
.case-actions { display:flex; flex-wrap:wrap; gap:10px; align-items:center; }
.case-form label { margin:15px 0 6px; }
.case-form label span { display:block; margin-bottom:4px; font-weight:650; }
.case-form textarea { display:block; width:100%; border:1px solid #b6c8d7; border-radius:4px; padding:10px 12px; background:#fff; color:var(--ink); font:inherit; }
</style>
