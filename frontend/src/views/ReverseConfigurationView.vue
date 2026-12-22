<script setup lang="ts">
import { computed, onMounted, ref, shallowRef } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ApiError } from '../api/http'
import { communityExperienceApi, type CommunityExperience } from '../api/communityExperience'
import { simulationApi } from '../api/simulation'
import type { ReverseCatalog, StartRequest } from '../api/types'

const router = useRouter()
const route = useRoute()
const experienceId = typeof route.query.communityExperienceId === 'string' ? route.query.communityExperienceId : ''
const experience = shallowRef<CommunityExperience>()
const instructions = ref<HTMLDialogElement>()
const step = ref<'instructions' | 'scene' | 'portrait'>('instructions')
const catalog = shallowRef<ReverseCatalog>()
const scenarioId = ref(''), scammerId = ref(''), victimId = ref('')
const busy = ref(false), error = ref(''), resumeId = ref('')
const selectedVictim = computed(() => catalog.value?.victims.find(p => p.id === victimId.value))
let pending: StartRequest | undefined

onMounted(() => instructions.value?.showModal())

async function chooseScene() {
  instructions.value?.close()
  step.value = 'scene'
  if (catalog.value || busy.value) return
  busy.value = true; error.value = ''
  try {
    const [choices, item] = await Promise.all([simulationApi.reverseCatalog(),
      experienceId ? communityExperienceApi.get(experienceId) : Promise.resolve(undefined)])
    if (item && (!item.modes.includes('REVERSE') || !choices.scenarios.some(scene => scene.id === item.scenarioId))) {
      throw new Error('这条社区案例暂时无法进行反向演绎，请返回选择其他案例。')
    }
    catalog.value = choices
    if (item) {
      experience.value = item
      scenarioId.value = item.scenarioId
      step.value = 'portrait'
    }
  }
  catch (cause) { error.value = cause instanceof Error ? cause.message : '场景读取失败，请重试' }
  finally { busy.value = false }
}

async function confirm() {
  if (busy.value || !scenarioId.value || !scammerId.value || !victimId.value) return
  if (!pending || pending.scenarioId !== scenarioId.value || pending.scammerProfileId !== scammerId.value
      || pending.victimProfileId !== victimId.value) {
    pending = { mode: 'REVERSE', startRequestId: crypto.randomUUID(), scenarioId: scenarioId.value,
      scammerProfileId: scammerId.value, victimProfileId: victimId.value,
      ...(experience.value ? { communityExperienceId: experience.value.id } : {}) }
  }
  busy.value = true; error.value = ''; resumeId.value = ''
  try {
    const state = await simulationApi.start(pending)
    await router.push({ path: '/simulation', query: { reverseSession: state.sessionId } })
  } catch (cause) {
    if (cause instanceof ApiError && cause.code === 'ACTIVE_SIMULATION_EXISTS' && cause.activeSessionId) {
      const active = await simulationApi.state(cause.activeSessionId).catch(() => null)
      if (active?.reverse && active.status === 'RUNNING') resumeId.value = active.sessionId
    }
    error.value = cause instanceof Error ? cause.message : '演练启动失败，请重试'
  } finally { busy.value = false }
}
</script>

<template>
  <div class="home-layout reverse-config" :aria-busy="busy">
    <h1>AI反向演绎</h1>
    <dialog ref="instructions" class="instructions" aria-labelledby="instructions-title" @cancel.prevent="chooseScene">
      <button class="close" type="button" aria-label="关闭说明" @click="chooseScene">×</button>
      <h2 id="instructions-title">玩法说明</h2>
      <p>你扮演虚构联络人，自己填写并提交每轮台词。AI 人物可以提问、核实、拒绝或结束交流。</p>
      <p>请使用虚构信息，避免填写真实联系方式、账户和链接。结束后可查看防范复盘。</p>
      <button class="button button-primary" type="button" autofocus @click="chooseScene">确认，选择场景</button>
    </dialog>

    <p v-if="error" role="alert">{{ error }}</p>
    <RouterLink v-if="resumeId" class="button button-primary" :to="{ path: '/simulation', query: { reverseSession: resumeId } }">
      继续进行中的反向演绎
    </RouterLink>
    <p v-if="busy" role="status">{{ step === 'scene' ? '正在读取场景…' : '正在进入演绎…' }}</p>
    <section v-if="step === 'scene'" class="configuration-section" data-testid="reverse-scenes">
      <h2>选择场景</h2>
      <button v-if="!catalog && !busy" class="button button-light" type="button" @click="chooseScene">重新读取</button>
      <div v-if="catalog" class="options">
        <button v-for="scenario in catalog.scenarios" :key="scenario.id" type="button"
          :aria-pressed="scenarioId === scenario.id" @click="scenarioId = scenario.id">
          <strong>{{ scenario.name }}</strong><span>{{ scenario.description }}</span>
        </button>
      </div>
      <button class="button button-primary" type="button" :disabled="!scenarioId || busy" @click="step = 'portrait'">下一步，选择人物</button>
    </section>

    <form v-if="step === 'portrait' && catalog" class="configuration-section" data-testid="reverse-portraits" @submit.prevent="confirm">
      <div v-if="experience" class="selected-experience"><h2>{{ experience.title }}</h2><p>{{ experience.introduction }}</p></div>
      <h2>选择虚构人物</h2>
      <label>你的舞台角色
        <select v-model="scammerId" required :disabled="busy">
          <option value="" disabled>请选择</option>
          <option v-for="profile in catalog.scammers" :key="profile.id" :value="profile.id">{{ profile.name }}</option>
        </select>
      </label>
      <label>AI 人物
        <select v-model="victimId" required :disabled="busy">
          <option value="" disabled>请选择</option>
          <option v-for="profile in catalog.victims" :key="profile.id" :value="profile.id">{{ profile.name }}</option>
        </select>
      </label>
      <article v-if="selectedVictim" class="portrait">
        <img :src="selectedVictim.avatar.url" :alt="selectedVictim.name" />
        <div><h3>{{ selectedVictim.name }}</h3><p>{{ selectedVictim.identity }} · {{ selectedVictim.gender }} · {{ selectedVictim.age }} 岁</p>
          <p>{{ selectedVictim.description }}</p></div>
      </article>
      <div class="actions">
        <RouterLink v-if="experience" class="button button-light" to="/configuration">返回开始体验</RouterLink>
        <button v-else class="button button-light" type="button" :disabled="busy" @click="step = 'scene'">返回场景</button>
        <button class="button button-primary" type="submit" :disabled="busy || !scammerId || !victimId">确认进入演绎</button>
      </div>
    </form>
  </div>
</template>

<style scoped>
.reverse-config { max-width:860px; }
.selected-experience { margin-bottom:16px; padding-bottom:12px; border-bottom:1px solid var(--border); }
.selected-experience h2,.selected-experience p { margin:0 0 6px; }
.instructions { width:min(490px,calc(100vw - 36px)); color:var(--ink); background:var(--surface); border:1px solid var(--border); padding:26px; border-radius:8px; }
.instructions::backdrop { background:rgb(12 23 39 / .62); }
.close { position:absolute; inset:8px 10px auto auto; padding:4px 10px; font-size:22px; }
.options { display:grid; grid-template-columns:repeat(auto-fit,minmax(180px,1fr)); gap:10px; margin-bottom:16px; }
.options button { display:grid; gap:7px; text-align:left; padding:12px; border:1px solid var(--border); background:var(--surface); color:inherit; }
.options button[aria-pressed=true] { border-color:var(--navy); background:var(--ice); }
form label { display:block; margin-bottom:12px; }
select { width:min(100%,240px); margin-inline-start:8px; padding:6px; }
.portrait,.actions { display:flex; flex-wrap:wrap; align-items:center; gap:12px; margin-top:16px; }
.portrait img { width:80px; height:80px; border-radius:8px; object-fit:cover; }
.portrait p { margin:3px 0; }
</style>
