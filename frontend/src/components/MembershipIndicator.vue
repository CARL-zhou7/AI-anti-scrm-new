<script setup lang="ts">
import { onMounted, onUnmounted, ref } from 'vue'
import { membershipApi, statusLabel } from '../api/membership'

const label = ref('加载中…')
let latest = 0
async function refresh() {
  const request = ++latest
  try {
    const membership = await membershipApi.mine()
    if (request === latest) label.value = statusLabel[membership.status]
  } catch {
    if (request === latest) label.value = '暂时无法查询'
  }
}
onMounted(() => {
  void refresh()
  window.addEventListener('focus', refresh)
})
onUnmounted(() => window.removeEventListener('focus', refresh))
</script>

<template>
  <span role="status">志愿者资格 · {{ label }}</span>
</template>
