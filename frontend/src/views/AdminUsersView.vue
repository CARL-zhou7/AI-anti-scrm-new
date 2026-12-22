<script setup lang="ts">
import { nextTick, onMounted, ref } from 'vue'
import { ApiError } from '../api/http'
import { membershipApi, statusLabel, type ListedUser } from '../api/membership'

const search = ref(''), query = ref(''), nextCursor = ref<string>()
const users = ref<ListedUser[]>([]), selected = ref<ListedUser>()
const reason = ref(''), busy = ref(false), error = ref(''), message = ref('')
const operation = ref<'membership' | 'password' | 'remove'>('membership')
const password = ref(''), confirmPassword = ref('')
const inspector = ref<HTMLFormElement>()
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
    if (!cursor) closeInspector()
  } catch (e) {
    error.value = e instanceof Error ? e.message : '用户列表加载失败'
  } finally { busy.value = false }
}

async function edit(user: ListedUser, next: typeof operation.value = 'membership') {
  if (selected.value !== user || operation.value !== next) {
    reason.value = ''
    password.value = confirmPassword.value = ''
  }
  operation.value = next
  selected.value = user
  error.value = message.value = ''
  await nextTick()
  inspector.value?.focus()
}

function closeInspector() {
  password.value = confirmPassword.value = ''
  selected.value = undefined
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
    closeInspector()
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

async function saveAccount() {
  const user = selected.value
  if (busy.value || !user) return
  const reset = operation.value === 'password'
  if (reset && password.value !== confirmPassword.value) { error.value = '两次密码输入不一致'; return }
  busy.value = true
  error.value = ''
  try {
    if (reset) {
      await membershipApi.resetPassword(user.userId, password.value, confirmPassword.value)
      message.value = `${user.displayName} 的密码已修改，下次登录须使用新密码。`
    } else {
      await membershipApi.removeUser(user.userId)
      users.value = users.value.filter(row => row.userId !== user.userId)
      message.value = `已删除 ${user.displayName} 的账号访问权限。`
    }
    closeInspector()
  } catch (e) {
    error.value = e instanceof Error ? e.message : '用户操作失败，请重试'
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
    <p v-if="error && !selected" role="alert">{{ error }}</p>
    <p v-if="message" role="status">{{ message }}</p>
    <div class="admin-split" :aria-busy="busy">
      <section class="admin-panel">
        <h2>用户列表</h2>
        <p v-if="!users.length && !error">{{ busy ? '正在查询…' : '未找到用户' }}</p>
        <div v-for="user in users" :key="user.userId" class="admin-record" :class="{ 'admin-row-active': selected === user }">
          <span>{{ user.displayName }} #{{ user.userId }}</span>
          <span class="admin-badge">{{ statusLabel[user.volunteerStatus ?? 'NONE'] }}</span>
          <div class="user-operations" role="group" :aria-label="`${user.displayName} 的操作`">
            <button class="button admin-toggle" type="button" :disabled="busy" @click="edit(user)">{{ action(user) }}资格</button>
            <button class="button admin-toggle" type="button" :disabled="busy" @click="edit(user, 'password')">修改密码</button>
            <button class="button admin-toggle user-danger" type="button" :disabled="busy" @click="edit(user, 'remove')">删除用户</button>
          </div>
        </div>
        <button v-if="nextCursor" class="text-button" :disabled="busy" @click="load(nextCursor)">加载更多</button>
      </section>
      <form v-if="selected" ref="inspector" tabindex="-1" class="admin-panel admin-inspector" aria-labelledby="account-operation-title"
        @submit.prevent="operation === 'membership' ? save() : saveAccount()">
        <h2 id="account-operation-title">{{ operation === 'membership' ? `${action(selected)}志愿者资格` : operation === 'password' ? '修改密码' : '删除用户' }}</h2>
        <p>{{ selected.displayName }} #{{ selected.userId }}<template v-if="operation === 'membership'"> · 当前{{ statusLabel[selected.volunteerStatus ?? 'NONE'] }}</template></p>
        <p v-if="error" class="error-message" role="alert">{{ error }}</p>
        <label v-if="operation === 'membership'">变更原因<textarea v-model="reason" rows="4" required maxlength="16000" :disabled="busy" /></label>
        <template v-else-if="operation === 'password'">
          <p class="field-help">改密后，该用户需要用新密码重新登录。</p>
          <label>新密码<input v-model="password" type="password" autocomplete="new-password" required :disabled="busy" /></label>
          <label>确认新密码<input v-model="confirmPassword" type="password" autocomplete="new-password" required :disabled="busy" /></label>
          <p class="field-help">密码为 6–24 个字符。</p>
        </template>
        <p v-else>确认后，该账号将无法登录，并从用户列表移除。已有投稿、评论、投票和演绎记录会保留。</p>
        <div class="admin-actions">
          <button v-if="operation === 'membership'" class="button button-primary" :disabled="busy || !reason.trim()">确认{{ action(selected) }}</button>
          <button v-else-if="operation === 'password'" class="button button-primary" :disabled="busy || !password || !confirmPassword">确认修改</button>
          <button v-else class="button remove-confirm" :disabled="busy">确认删除</button>
          <button class="text-button" type="button" :disabled="busy" @click="closeInspector">取消</button>
        </div>
      </form>
    </div>
  </div>
</template>

<style scoped>
.user-operations { display:flex; flex-wrap:wrap; gap:6px; }
.admin-record > span:first-child { overflow-wrap:anywhere; }
.user-danger { color:#8b2727; }
.remove-confirm { background:#8b2727; color:#fff; }
</style>
