<script setup lang="ts">
import { computed, onMounted, ref, shallowRef, watch } from 'vue'
import { useRouter } from 'vue-router'
import { contentApi } from '../api/content'
import { communityExperienceApi, type CommunityExperience } from '../api/communityExperience'
import { ApiError } from '../api/http'
import { simulationApi } from '../api/simulation'
import type { ReverseCatalog, Scenario, ScammerProfilePayload, StartRequest, VictimProfilePayload } from '../api/types'
import { newChatUuid } from '../utils/chatUuid'

// Entry point for the administrator demonstration: pick watch/reverse, a classic or approved community case,
// and the profiles, then either enter the watch preview or start a reverse session directly.
type Mode = 'WATCH' | 'REVERSE'
type SceneOption = { key: string; label: string; scenarioId: string; experience?: CommunityExperience }
const router = useRouter()
const mode = ref<Mode>('WATCH')
const watchScenarios = ref<Scenario[]>([])
const watchScammers = ref<ScammerProfilePayload[]>([])
const watchVictims = ref<VictimProfilePayload[]>([])
const reverseCatalog = shallowRef<ReverseCatalog>()
const experiences = ref<CommunityExperience[]>([])
const sceneSearch = ref('')
const keyword = ref('')
const scenarioKey = ref(''), scammerId = ref(''), victimId = ref(''), stageRole = ref('')
const error = ref(''), loadError = ref(''), loading = ref(true), busy = ref(false), resumeId = ref('')
let pending: StartRequest | undefined

const message = (e: unknown) => (e instanceof Error ? e.message : '加载失败，请重试')

const officialScenarios = computed(() => mode.value === 'WATCH'
  ? watchScenarios.value
  : reverseCatalog.value?.scenarios ?? [])
const communityScenarios = computed(() => experiences.value.filter(experience =>
  experience.modes.includes(mode.value) && officialScenarios.value.some(scene => scene.id === experience.scenarioId)))
const visibleOfficial = computed(() => officialScenarios.value.filter(scene => scene.name.toLocaleLowerCase().includes(keyword.value)))
const visibleCommunity = computed(() => communityScenarios.value.filter(item => item.title.toLocaleLowerCase().includes(keyword.value)))
const reviewedCases = computed(() => visibleCommunity.value.filter(item => !item.id.startsWith('admitted:')))
const admittedCases = computed(() => visibleCommunity.value.filter(item => item.id.startsWith('admitted:')))
const sceneOptions = computed<SceneOption[]>(() => [
  ...visibleOfficial.value.map(scene => ({ key: scene.id, label: scene.name, scenarioId: scene.id })),
  ...visibleCommunity.value.map(experience => ({
    key: `community:${experience.id}`, label: experience.title, scenarioId: experience.scenarioId, experience,
  })),
])
const selectedOption = computed(() => sceneOptions.value.find(option => option.key === scenarioKey.value))
const victims = computed(() => mode.value === 'WATCH' ? watchVictims.value : reverseCatalog.value?.victims ?? [])

function ensureSelections(resetScenario = false) {
  if (resetScenario || !sceneOptions.value.some(option => option.key === scenarioKey.value)) {
    scenarioKey.value = sceneOptions.value[0]?.key ?? ''
  }
  if (!watchScammers.value.some(profile => profile.id === scammerId.value)) {
    scammerId.value = watchScammers.value[0]?.id ?? ''
  }
  if (!victims.value.some(profile => profile.id === victimId.value)) {
    victimId.value = victims.value[0]?.id ?? ''
  }
}

watch([mode, sceneOptions, victims], () => ensureSelections())

onMounted(async () => {
  try {
    const [scenes, scammers, victimsPage, reverse, community] = await Promise.all([
      contentApi.listScenarios(),
      contentApi.listScammerProfiles(),
      contentApi.listVictimProfiles(),
      simulationApi.reverseCatalog(),
      communityExperienceApi.list(),
    ])
    watchScenarios.value = scenes
    watchScammers.value = scammers.items
    watchVictims.value = victimsPage.items
    reverseCatalog.value = reverse
    experiences.value = community
    ensureSelections(true)
  } catch (e) { loadError.value = message(e) } finally { loading.value = false }
})

function selectMode(next: Mode) {
  if (mode.value === next) return
  mode.value = next
  error.value = ''; resumeId.value = ''
  pending = undefined
  ensureSelections(true)
}

function run() {
  if (busy.value) return
  error.value = ''; resumeId.value = ''
  const option = selectedOption.value
  if (!option) { error.value = '请选择场景与人物'; return }
  if (mode.value === 'WATCH') {
    if (!scammerId.value || !victimId.value) { error.value = '请选择场景与人物'; return }
    void router.push({ path: '/admin/demo/run', query: {
      scenarioId: option.scenarioId, scammerProfileId: scammerId.value, victimProfileId: victimId.value,
      ...(option.experience ? { communityExperienceId: option.experience.id } : {}) } })
    return
  }
  const role = stageRole.value.trim()
  const avatarId = reverseCatalog.value?.scammers[0]?.id
  if (!role || !victimId.value) { error.value = '请填写舞台角色并选择 AI 人物'; return }
  if (!avatarId) { error.value = '舞台立绘暂不可用，请稍后重试'; return }
  if (!pending || pending.scenarioId !== option.scenarioId || pending.scammerProfileId !== avatarId
      || pending.victimProfileId !== victimId.value || pending.stageRole !== role
      || pending.communityExperienceId !== option.experience?.id) {
    pending = { mode: 'REVERSE', startRequestId: newChatUuid(), scenarioId: option.scenarioId,
      scammerProfileId: avatarId, victimProfileId: victimId.value, stageRole: role,
      ...(option.experience ? { communityExperienceId: option.experience.id } : {}) }
  }
  void startReverse(pending)
}

async function startReverse(request: StartRequest) {
  busy.value = true
  try {
    const state = await simulationApi.start(request)
    await router.push({ path: '/admin/demo/run', query: { reverseSession: state.sessionId } })
  } catch (cause) {
    if (cause instanceof ApiError && cause.code === 'ACTIVE_SIMULATION_EXISTS' && cause.activeSessionId) {
      const active = await simulationApi.state(cause.activeSessionId).catch(() => null)
      if (active?.reverse && active.status === 'RUNNING') resumeId.value = active.sessionId
    }
    if (cause instanceof ApiError && ['SCENARIO_UNAVAILABLE', 'PROFILE_UNAVAILABLE', 'EXPERIENCE_UNAVAILABLE'].includes(cause.code)) {
      pending = undefined
    }
    error.value = cause instanceof Error ? cause.message : '演示启动失败，请重试'
  } finally { busy.value = false }
}
</script>

<template>
  <div class="home-layout admin-layout" data-testid="admin-demo">
    <span class="eyebrow">管理员演示测试</span>
    <h1>演示测试</h1>
    <p class="field-help">{{ mode === 'WATCH'
      ? '仅本人可访问。第一轮自动演绎；从第二轮起，上方保留上一轮双方对话，点击解说框继续。紫色魔法球可修改待确认台词，或按方向重新生成话术和动作。未确认时刷新按主动退出处理。'
      : '仅本人可访问。你扮演虚构联络人，每轮撰写台词后观察 AI 人物判断并回应；请使用虚构信息，避免填写真实联系方式、账户和链接。' }}</p>
    <p v-if="loading" class="motion-pending" role="status">正在加载可选内容…</p>
    <p v-else-if="loadError" role="alert" data-testid="admin-demo-error">{{ loadError }}</p>
    <template v-else>
      <form class="demo-form admin-panel" :aria-busy="busy" @submit.prevent="run">
        <h2>配置演示场次</h2>
        <div class="mode-switch demo-full" role="group" aria-label="演绎模式">
          <button type="button" :aria-pressed="mode === 'WATCH'" data-testid="admin-demo-mode-watch" @click="selectMode('WATCH')">观看演绎</button>
          <button type="button" :aria-pressed="mode === 'REVERSE'" data-testid="admin-demo-mode-reverse" @click="selectMode('REVERSE')">反向演绎</button>
        </div>
        <div class="demo-full">
          <label for="admin-demo-search">搜索场景</label>
          <div class="demo-search">
            <input id="admin-demo-search" v-model="sceneSearch" type="search" maxlength="120"
              :disabled="busy" @keydown.enter.prevent />
            <button class="button button-light" type="button" :disabled="busy"
              @click="keyword = sceneSearch.trim().toLocaleLowerCase()">搜索</button>
          </div>
        </div>
        <label class="demo-full">场景
          <select v-model="scenarioKey" data-testid="admin-demo-scenario" :disabled="busy">
            <option v-if="!sceneOptions.length" value="" disabled>{{ keyword ? '未找到匹配案例' : '暂无可选案例' }}</option>
            <optgroup v-if="visibleOfficial.length" label="经典案例">
              <option v-for="scene in visibleOfficial" :key="scene.id" :value="scene.id">{{ scene.name }}</option>
            </optgroup>
            <optgroup v-if="reviewedCases.length" label="社区评议通过案例">
              <option v-for="experience in reviewedCases" :key="`community:${experience.id}`"
                :value="`community:${experience.id}`">{{ experience.title }}</option>
            </optgroup>
            <optgroup v-if="admittedCases.length" label="志愿者社区准入案例">
              <option v-for="experience in admittedCases" :key="`community:${experience.id}`"
                :value="`community:${experience.id}`">{{ experience.title }}</option>
            </optgroup>
          </select>
        </label>
        <template v-if="mode === 'WATCH'">
          <label>骗子画像
            <select v-model="scammerId" data-testid="admin-demo-scammer" :disabled="busy">
              <option v-for="s in watchScammers" :key="s.id" :value="s.id">{{ s.name }}</option>
            </select>
          </label>
          <label>受害者画像
            <select v-model="victimId" data-testid="admin-demo-victim" :disabled="busy">
              <option v-for="v in watchVictims" :key="v.id" :value="v.id">{{ v.name }}</option>
            </select>
          </label>
        </template>
        <template v-else>
          <label class="demo-full">你的舞台角色
            <input v-model="stageRole" type="text" required maxlength="40" autocomplete="off" :disabled="busy"
              placeholder="输入虚构姓名或角色称呼" data-testid="admin-demo-stage-role" />
          </label>
          <label>AI 人物
            <select v-model="victimId" data-testid="admin-demo-victim" :disabled="busy">
              <option v-for="v in victims" :key="v.id" :value="v.id">{{ v.name }}</option>
            </select>
          </label>
        </template>
        <p v-if="error" class="demo-error demo-full" role="alert" data-testid="admin-demo-error">{{ error }}</p>
        <button class="button button-primary" type="submit" data-testid="admin-demo-run"
          :disabled="busy || !sceneOptions.length">{{ busy ? '正在开始…' : '开始演示测试' }}</button>
      </form>
      <RouterLink v-if="resumeId" class="button button-primary demo-resume" data-testid="admin-demo-resume"
        :to="{ path: '/admin/demo/run', query: { reverseSession: resumeId } }">继续进行中的反向演绎</RouterLink>
    </template>
  </div>
</template>

<style scoped>
.demo-form { display:grid; grid-template-columns:repeat(2,minmax(0,1fr)); gap:13px 18px; max-width:840px; margin-top:18px; }
.demo-form h2,.demo-full { grid-column:1/-1; }
.demo-form .button { grid-column:1/-1; justify-self:end; }
.demo-resume { margin-top:14px; }
.demo-search { display:flex; gap:8px; margin-top:6px; }
.demo-search .button { flex:none; }
.mode-switch { display:inline-flex; justify-self:start; border:1px solid var(--border); border-radius:4px; overflow:hidden; }
.mode-switch button { border:0; border-radius:0; background:#fff; color:var(--ink); padding:8px 18px; font-size:14px; cursor:pointer; }
.mode-switch button + button { border-inline-start:1px solid var(--border); }
.mode-switch button[aria-pressed=true] { background:var(--navy); color:#fff; }
.demo-error { margin:0; color:var(--danger, #b42318); font-size:14px; }
@media(max-width:640px) { .demo-form { grid-template-columns:1fr; } }
label { display:grid; gap:6px; font-size:14px; color:var(--ink); margin:0; }
select,input { width:100%; min-width:0; box-sizing:border-box; padding:10px 12px; border-radius:4px;
  border:1px solid var(--border); font-size:15px; background:#fff; }
</style>
