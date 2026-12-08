<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ApiError } from '../api/http'
import { membershipApi, statusLabel, type ListedUser } from '../api/membership'

const search = ref(''), query = ref(''), nextCursor = ref<string>()
const users = ref<ListedUser[]>([]), selected = ref<ListedUser>()
const reason = ref(''), busy = ref(false), error = ref(''), message = ref('')
const action = (user: ListedUser) => user.volunteerStatus === 'ACTIVE' ? '暂停' : user.volunteerStatus === 'SUSPENDED' ? '恢复' : '授予'

async function load(cursor?: string) {
  if (busy.value) return
  busy.value = true
  error.value = message.value = ''
  const filter = cursor ? query.value : search.value.trim()
  try {
    const page = await membershipApi.users(filter, cursor)
    users.value = cursor ? [...users.value, ...page.items] : page.items
    query.value = filter
    nextCursor.value = page.nextCursor
    if (!cursor) selected.value = undefined
  } catch (e) {
    error.value = e instanceof Error ? e.message : '用户列表加载失败'
  } finally { busy.value = false }
}

function edit(user: ListedUser) {
  if (selected.value !== user) reason.value = ''
  selected.value = user
  error.value = message.value = ''
}

async function save() {
  const user = selected.value
  if (busy.value || !user || !reason.value.trim()) return
  busy.value = true
  error.value = ''
  try {
    const status = user.volunteerStatus === 'ACTIVE' ? 'SUSPENDED' : 'ACTIVE'
    const updated = await membershipApi.change(user.userId, status, reason.value.trim(), user.version)
    user.volunteerStatus = updated.status
    user.version = updated.version
    message.value = `${user.displayName} 的志愿者资格已更新`
    selected.value = undefined
  } catch (e) {
    if (e instanceof ApiError && e.status === 409) {
      try {
        let cursor: string | undefined
        do {
          const page = await membershipApi.users(user.displayName, cursor)
          const fresh = page.items.find(row => row.userId === user.userId)
          if (fresh) {
            Object.assign(user, fresh)
            error.value = '资格已被其他管理员修改，请核对最新状态后再操作。'
            return
          }
          cursor = page.nextCursor
        } while (cursor)
        error.value = '找不到该用户，请重新查询。'
      } catch { error.value = '资格已变更，刷新失败，请重新查询。' }
    } else {
      error.value = e instanceof Error ? e.message : '资格更新失败'
    }
  } finally { busy.value = false }
}

onMounted(() => load())
</script>

<template>
  <div class="home-layout admin-layout">
    <h1>志愿者资格</h1>
    <form class="admin-panel admin-row-heading" @submit.prevent="load()">
      <label>用户名 <input v-model="search" type="search" maxlength="256" :disabled="busy" /></label>
      <button class="button button-primary" :disabled="busy">查询</button>
    </form>
    <p v-if="error" role="alert">{{ error }}</p>
    <p v-if="message" role="status">{{ message }}</p>
    <div class="admin-split" :aria-busy="busy">
      <section class="admin-panel">
        <h2>用户列表</h2>
        <p v-if="!users.length && !error">{{ busy ? '正在查询…' : '未找到用户' }}</p>
        <div v-for="user in users" :key="user.userId" class="admin-record" :class="{ 'admin-row-active': selected === user }">
          <span>{{ user.displayName }} #{{ user.userId }}</span>
          <span class="admin-badge">{{ statusLabel[user.volunteerStatus ?? 'NONE'] }}</span>
          <button class="button admin-toggle" :disabled="busy" @click="edit(user)">{{ action(user) }}资格</button>
        </div>
        <button v-if="nextCursor" class="text-button" :disabled="busy" @click="load(nextCursor)">加载更多</button>
      </section>
      <form v-if="selected" class="admin-panel admin-inspector" @submit.prevent="save">
        <h2>{{ action(selected) }}志愿者资格</h2>
        <p>{{ selected.displayName }} #{{ selected.userId }} · 当前{{ statusLabel[selected.volunteerStatus ?? 'NONE'] }}</p>
        <label>变更原因<textarea v-model="reason" rows="4" required maxlength="16000" :disabled="busy" /></label>
        <div class="admin-actions">
          <button class="button button-primary" :disabled="busy || !reason.trim()">确认{{ action(selected) }}</button>
          <button class="text-button" type="button" :disabled="busy" @click="selected = undefined">取消</button>
        </div>
      </form>
    </div>
  </div>
</template>
