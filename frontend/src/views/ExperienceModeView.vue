<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { communityExperienceApi, type CommunityExperience } from '../api/communityExperience'

const cases = ref<CommunityExperience[]>([])
const search = ref('')
const visibleCases = computed(() => cases.value.filter(item =>
  item.title.toLocaleLowerCase().includes(search.value.trim().toLocaleLowerCase())))
const busy = ref(true), error = ref('')
const route = useRoute()
let request = 0

async function loadCases() {
  const latest = ++request
  busy.value = true; error.value = ''
  const topic = typeof route.query.communityTopic === 'string' ? route.query.communityTopic : undefined
  try {
    const results = await communityExperienceApi.list(topic)
    if (latest === request) cases.value = results
  } catch {
    if (latest === request) error.value = '社区案例暂时无法加载。'
  } finally { if (latest === request) busy.value = false }
}

watch(() => route.query.communityTopic, loadCases, { immediate: true })
</script>

<template>
  <div class="home-layout">
    <h1>经典案例和玩法</h1>
    <div class="experience-cards">
      <RouterLink class="configuration-section" to="/configuration/watch" data-testid="experience-watch">
        <h2>观看演绎</h2>
        <p>选择场景与人物，观看双角色对话和逐轮解说。</p>
        <span>选择场景 →</span>
      </RouterLink>
      <RouterLink class="configuration-section" to="/configuration/reverse" data-testid="experience-reverse">
        <h2>AI反向演绎</h2>
        <p>在虚构情景中亲自撰写本轮台词，观察 AI 人物如何判断并回应。</p>
        <span>了解玩法 →</span>
      </RouterLink>
    </div>
    <section class="community-experiences" aria-labelledby="community-experience-title" :aria-busy="busy">
      <div class="section-heading">
        <h2 id="community-experience-title">真实案例体验</h2>
        <RouterLink v-if="route.query.communityTopic" to="/configuration">查看全部社区案例</RouterLink>
      </div>
      <label v-if="cases.length" class="experience-search">搜索案例 <input v-model="search" type="search" maxlength="120" /></label>
      <p v-if="busy" class="field-help" role="status">正在读取社区案例…</p>
      <p v-else-if="error" class="field-help" role="alert">{{ error }}
        <button class="text-button" type="button" @click="loadCases">重新加载</button>
      </p>
      <p v-else-if="!cases.length" class="field-help">社区暂时没有可体验的案例。</p>
      <p v-else-if="!visibleCases.length" class="field-help">没有匹配的案例。</p>
      <ul v-else class="experience-list">
        <li v-for="item in visibleCases" :key="item.id" class="configuration-section experience-case">
          <h3>{{ item.title }}</h3>
          <p>{{ item.introduction }}</p>
          <div class="case-actions">
            <RouterLink v-if="item.modes.includes('WATCH')" class="button button-primary"
              :to="{ path: '/configuration/watch', query: { communityExperienceId: item.id } }">观看演绎</RouterLink>
            <RouterLink v-if="item.modes.includes('REVERSE')" class="button button-light"
              :to="{ path: '/configuration/reverse', query: { communityExperienceId: item.id } }">反向演绎</RouterLink>
          </div>
        </li>
      </ul>
    </section>
  </div>
</template>

<style scoped>
.experience-cards { display:grid; grid-template-columns:repeat(2,minmax(0,1fr)); gap:18px; margin-top:20px; }
.experience-cards a { display:grid; align-content:start; gap:10px; margin:0; padding:24px; color:inherit; text-decoration:none; }
.experience-cards a:is(:hover,:focus-visible) { border-color:var(--navy); background:var(--ice); }
.experience-cards h2,.experience-cards p { margin:0; }
.experience-cards span { color:var(--navy); font-weight:700; }
.community-experiences { margin-top:32px; }
.experience-search { display:grid; gap:4px; max-width:28rem; margin:12px 0; }
.experience-list { list-style:none; padding:0; display:grid; grid-template-columns:repeat(auto-fit,minmax(min(100%,280px),1fr)); gap:14px; }
.experience-case { display:grid; align-content:start; row-gap:8px; margin:0; border-top:3px solid var(--navy); }
.experience-case h3,.experience-case p { margin:0; overflow-wrap:anywhere; }
.experience-case p { color:var(--muted); }
.case-actions { display:flex; flex-wrap:wrap; gap:8px; margin-top:6px; }
@media(max-width:640px) { .experience-cards { grid-template-columns:1fr; } }
</style>
