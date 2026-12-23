<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { adminApi, type CommunityScenarioMode, type ManagedCommunityScenario } from '../api/admin'
import { ApiError } from '../api/http'
import type { AdminScenario, FieldError } from '../api/types'
import FormFieldError from '../components/FormFieldError.vue'
import VersionConflictNotice from '../components/VersionConflictNotice.vue'

const rows = ref<AdminScenario[]>([]), loading = ref(false), saving = ref(false), error = ref(''), success = ref('')
const editing = ref<AdminScenario | null>(null), name = ref(''), description = ref(''), fields = ref<FieldError[]>([])
const watchEnabled = ref(true), reverseEnabled = ref(true)
const conflict = ref(false), currentVersion = ref<number | null>(null)
const communityRows = ref<ManagedCommunityScenario[]>([])
const communityEditing = ref<string | null>(null), communityError = ref(''), communityBusy = ref(false)
const searchText = ref('')
const keyword = computed(() => searchText.value.trim().toLocaleLowerCase())
const visibleRows = computed(() => rows.value.filter(row => row.name.toLocaleLowerCase().includes(keyword.value)))
const visibleCommunity = computed(() => communityRows.value.filter(row => row.title.toLocaleLowerCase().includes(keyword.value)))
const activeCommunity = computed(() => communityRows.value.find(row => row.branchId === communityEditing.value))
const modeLabel = { WATCH: '双 Agent 演绎', REVERSE: 'AI 反向演绎' }

async function loadCommunity() {
  communityBusy.value = true; communityError.value = ''
  try { communityRows.value = await adminApi.listCommunityScenarios() }
  catch (e) { communityError.value = e instanceof Error ? e.message : '社区场景加载失败' }
  finally { communityBusy.value = false }
}

async function toggleMode(row: ManagedCommunityScenario, mode: CommunityScenarioMode, event: Event) {
  if (communityBusy.value) return
  const input = event.target as HTMLInputElement
  communityBusy.value = true; communityError.value = ''
  try {
    const saved = await adminApi.setCommunityScenarioMode(row.branchId, mode, input.checked)
    communityRows.value = communityRows.value.map(item => item.branchId === saved.branchId ? saved : item)
  } catch (e) {
    input.checked = row.enabledModes.includes(mode)
    communityError.value = e instanceof Error ? e.message : '玩法状态保存失败'
  } finally { communityBusy.value = false }
}
function edit(row: AdminScenario) {
  editing.value = row; name.value = row.name; description.value = row.description
  watchEnabled.value = row.watchEnabled; reverseEnabled.value = row.reverseEnabled
  error.value = ''; success.value = ''; fields.value = []; conflict.value = false
}
function cancel() { editing.value = null; error.value = ''; fields.value = []; conflict.value = false }
async function load() {
  loading.value = true; error.value = ''; success.value = ''
  try { rows.value = await adminApi.listScenarios(); cancel() }
  catch (e) { error.value = e instanceof Error ? e.message : '场景加载失败，请重试' }
  finally { loading.value = false }
}
async function save() {
  if (!editing.value || saving.value || conflict.value) return
  saving.value = true; error.value = ''; fields.value = []; success.value = ''
  try {
    const row = await adminApi.updateScenario(editing.value.id, {
      name: name.value, description: description.value, version: editing.value.version,
      watchEnabled: watchEnabled.value, reverseEnabled: reverseEnabled.value,
    })
    rows.value = rows.value.map(old => old.id === row.id ? row : old)
    editing.value = null; success.value = '场景已保存'
  } catch (e) {
    error.value = e instanceof Error ? e.message : '保存失败，请重试'
    if (e instanceof ApiError) { fields.value = e.fieldErrors; conflict.value = e.code === 'VERSION_CONFLICT'; currentVersion.value = e.currentVersion }
  } finally { saving.value = false }
}
async function remove(row: AdminScenario) {
  if (loading.value || saving.value || editing.value) return
  if (!window.confirm(`删除「${row.name}」？删除后将无法选择此场景开始新演练，历史演练仍可查看。`)) return
  saving.value = true; error.value = ''; success.value = ''; conflict.value = false
  try {
    await adminApi.deleteScenario(row.id, row.version)
    rows.value = rows.value.filter(old => old.id !== row.id)
    success.value = '场景已删除'
  } catch (e) {
    error.value = e instanceof Error ? e.message : '删除失败，请重试'
    if (e instanceof ApiError) { conflict.value = e.code === 'VERSION_CONFLICT'; currentVersion.value = e.currentVersion }
  } finally { saving.value = false }
}
onMounted(() => { void load(); void loadCommunity() })
</script>

<template>
  <div class="home-layout admin-layout" data-testid="admin-scenarios" :aria-busy="loading || saving">
    <h1>场景管理</h1>
    <label class="scenario-search">搜索场景 <input v-model="searchText" type="search" maxlength="120" placeholder="输入场景或案例名称" /></label>
    <p v-if="loading" class="motion-pending" role="status">正在加载场景…</p>
    <VersionConflictNotice v-if="conflict" :current-version="currentVersion" :disabled="loading || saving" @reload="load" />
    <p v-else-if="error" class="error-message" role="alert">{{ error }}</p>
    <button v-if="error && !editing && !conflict" class="button button-light" :disabled="loading || saving" @click="load">重新加载</button>
    <p v-if="success" class="success-message" role="status">{{ success }}</p>
    <div class="admin-split">
      <section class="admin-panel admin-group" aria-labelledby="fixed-scenarios">
        <h2 id="fixed-scenarios">场景列表</h2>
        <p v-if="!loading && !error && !visibleRows.length" class="empty-state">{{ keyword ? '没有匹配的内置场景。' : '暂无可用场景。' }}</p>
        <article v-for="row in visibleRows" :key="row.id" class="admin-record admin-list-row" :class="{ 'admin-row-active': editing?.id === row.id }" data-testid="admin-scenario-row">
          <div>
            <h3>{{ row.name }}</h3>
            <p class="admin-description">{{ row.description }}</p>
            <p class="quiet-label">{{ row.focus }} · 版本 {{ row.version }} · 更新于 {{ row.updatedAt }}</p>
            <span :class="['admin-badge', { inactive: !row.watchEnabled }]">双 Agent 演绎{{ row.watchEnabled ? '已启用' : '已停用' }}</span>
            <span :class="['admin-badge', { inactive: !row.reverseEnabled }]">AI 反向演绎{{ row.reverseEnabled ? '已启用' : '已停用' }}</span>
          </div>
          <div class="admin-actions">
            <button class="button button-light" data-testid="scenario-edit" :disabled="saving || loading" @click="edit(row)">编辑场景</button>
            <button class="button admin-toggle admin-delete" data-testid="scenario-delete" :disabled="saving || loading || !!editing" @click="remove(row)">删除</button>
          </div>
        </article>
      </section>
      <form v-if="editing" class="admin-panel admin-inspector" @submit.prevent="save">
        <h2>编辑场景</h2>
        <p class="quiet-label">{{ editing.name }} · 版本 {{ editing.version }}</p>
        <label for="scenario-name">场景名称</label><input id="scenario-name" v-model="name" required :disabled="saving" aria-describedby="name-error" :aria-invalid="fields.some(e => e.field === 'name')" />
        <FormFieldError field="name" :errors="fields" />
        <label for="scenario-description">场景简介</label><textarea id="scenario-description" v-model="description" rows="4" required :disabled="saving" aria-describedby="description-error" :aria-invalid="fields.some(e => e.field === 'description')" />
        <FormFieldError field="description" :errors="fields" />
        <fieldset class="scenario-modes" :disabled="saving || loading">
          <legend>可用的演绎模式</legend>
          <label><input v-model="watchEnabled" type="checkbox" data-testid="scenario-watch-enabled" /> 双 Agent 演绎</label>
          <label><input v-model="reverseEnabled" type="checkbox" data-testid="scenario-reverse-enabled" /> AI 反向演绎</label>
        </fieldset>
        <div class="admin-actions"><button class="button button-primary" data-testid="scenario-save" :aria-busy="saving" :disabled="saving || loading || conflict">{{ saving ? '保存中…' : '保存' }}</button><button type="button" class="button button-light" :disabled="saving" @click="cancel">取消</button></div>
      </form>
    </div>
    <div class="admin-split community-scenarios">
      <section class="admin-panel admin-group" aria-labelledby="community-scenarios">
        <h2 id="community-scenarios">社区评议通过的场景</h2>
        <p v-if="communityError" class="error-message" role="alert">{{ communityError }} <button class="text-button" @click="loadCommunity">刷新</button></p>
        <p v-else-if="!communityBusy && !visibleCommunity.length" class="empty-state">{{ keyword ? '没有匹配的社区场景。' : '暂无获准的社区场景。' }}</p>
        <article v-for="row in visibleCommunity" :key="row.branchId" class="admin-record admin-list-row"
          :class="{ 'admin-row-active': activeCommunity?.branchId === row.branchId }" data-testid="admin-community-scenario-row">
          <div>
            <h3>{{ row.title }}</h3>
            <p class="admin-description">{{ row.introduction }}</p>
            <span v-for="mode in row.approvedModes" :key="mode" :class="['admin-badge', { inactive: !row.enabledModes.includes(mode) }]">
              {{ modeLabel[mode] }}{{ row.enabledModes.includes(mode) ? '已启用' : '已停用' }}
            </span>
          </div>
          <button class="button button-light" :disabled="communityBusy" @click="communityEditing = row.branchId">管理玩法</button>
        </article>
      </section>
      <section v-if="activeCommunity" class="admin-panel" aria-labelledby="community-mode-editor">
        <h2 id="community-mode-editor">{{ activeCommunity.title }}</h2>
        <fieldset class="scenario-modes" :disabled="communityBusy">
          <legend>已获准的玩法</legend>
          <label v-for="mode in activeCommunity.approvedModes" :key="mode">
            <input type="checkbox" :checked="activeCommunity.enabledModes.includes(mode)" @change="toggleMode(activeCommunity, mode, $event)" />
            {{ modeLabel[mode] }}
          </label>
        </fieldset>
        <button class="button button-light" :disabled="communityBusy" @click="communityEditing = null">完成</button>
      </section>
    </div>
  </div>
</template>

<style scoped>
.scenario-search { display:grid; gap:4px; max-width:28rem; margin:0 0 14px; }
.community-scenarios { margin-top:18px; }
.scenario-modes { margin:16px 0 0; padding:8px 12px; border:1px solid var(--border); }
.scenario-modes label { display:flex; align-items:center; gap:8px; margin:4px 0; }
.scenario-modes input { width:auto; margin:0; }
.admin-badge + .admin-badge { margin-left:6px; }
</style>
