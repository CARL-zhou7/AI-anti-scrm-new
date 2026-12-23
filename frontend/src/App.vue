<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import AppNav from './components/AppNav.vue'
import AdminNav from './components/AdminNav.vue'
import { useAuthStore } from './stores/auth'
import { useChatConnection } from './stores/chatConnection'
import { useChatCalls } from './stores/chatCalls'
import ChatCallBar from './components/ChatCallBar.vue'
import ChatAlerts from './components/ChatAlerts.vue'

const { currentRoute } = useRouter()
const auth = useAuthStore()
const chatConnection = useChatConnection()
const chatCalls = useChatCalls()
const accountKey = computed(() => auth.account ? `${auth.account.role}:${auth.account.id}` : 'guest')
watch(accountKey, () => {
  chatConnection.stop()
  chatCalls.stop()
  if (auth.account?.role === 'USER') {
    chatConnection.start(auth.account.id)
    void chatCalls.initialize(auth.account.id)
  }
}, { flush: 'sync', immediate: true })
onBeforeUnmount(() => {
  chatConnection.stop()
  chatCalls.stop()
})
const main = ref<HTMLElement>()
const pageMotion = ref('route-fade')

watch(currentRoute, (to, from) => {
  document.title = `${String(to.meta.title || '首页')} · AI反诈情景推演平台`
  if (to.path === from?.path) return
  const depth = Number(to.meta.depth ?? 0) - Number(from?.meta.depth ?? 0)
  pageMotion.value = from?.meta.fullscreen ? 'route-from-stage' : depth > 0 ? 'route-deeper' : depth < 0 ? 'route-back' : 'route-fade'
}, { immediate: true })
watch(() => currentRoute.value.path, () => main.value?.focus({ preventScroll: true }), { flush: 'post' })

function leaveStage(element: Element) {
  element.setAttribute('inert', '')
  if (element.getAttribute('data-stage-owner') !== accountKey.value) element.classList.add('route-discard')
}
</script>

<template>
  <RouterView v-slot="{ Component, route }">
    <template v-if="!route.meta.fullscreen">
      <a class="skip-link" href="#main">跳转到主要内容</a>
      <AppNav />
      <AdminNav v-if="route.meta.role === 'ADMIN'" />
      <main id="main" :key="accountKey" ref="main" tabindex="-1">
        <Transition :name="pageMotion" leave-active-class="route-discard" appear>
          <component :is="Component" v-if="route.meta.public || auth.account?.role === route.meta.role" :key="route.path" />
        </Transition>
      </main>
      <footer class="site-footer"><span>知御 · 在情景中识别风险</span><span>AI反诈情景推演平台</span></footer>
    </template>
    <Transition name="route-stage" :css="!!auth.account" @before-leave="leaveStage">
      <component :is="Component" v-if="route.meta.fullscreen && auth.account?.role === route.meta.role"
        :key="`${accountKey}:${route.path}`" :data-stage-owner="accountKey" />
    </Transition>
  </RouterView>
  <ChatCallBar v-if="auth.account?.role === 'USER'" :account-id="auth.account.id" />
  <ChatAlerts v-if="auth.account?.role === 'USER'" :key="accountKey" :account-id="auth.account.id" />
</template>
