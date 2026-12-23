<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { categories, categoryText } from '../api/cases'
import { useAuthStore } from '../stores/auth'

const props = defineProps<{ modelValue: string; loadTypes: () => Promise<string[]>; admin?: boolean }>()
const emit = defineEmits<{ select: [type: string] }>()
const auth = useAuthStore()
const maxPinned = 15
const defaultTypes = categories.map(type => type.value)
const pinnedKey = `${props.admin ? 'admin-' : ''}community-pinned-types:${auth.account?.id ?? 'guest'}`
const pinnedTypes = ref(readPinnedTypes())
const draftTypes = ref<string[]>([]), foundTypes = ref<string[]>([])
const typeDialog = ref<HTMLDialogElement | null>(null)
const typeMode = ref<'other' | 'custom'>('other'), typeSearch = ref(''), typeMessage = ref('')
const catalogStatus = ref<'idle' | 'loading' | 'ready' | 'error'>('idle')
const visiblePinned = computed(() => pinnedTypes.value.filter(type => foundTypes.value.includes(type)))

const otherCategory = computed(() => props.modelValue && !visiblePinned.value.includes(props.modelValue) ? props.modelValue : '')
const typeOptions = computed(() => {
  const query = typeSearch.value.trim().toLocaleLowerCase()
  return foundTypes.value
    .filter(type => (typeMode.value === 'custom' || !pinnedTypes.value.includes(type))
      && categoryText(type).toLocaleLowerCase().includes(query))
})

function readPinnedTypes() {
  try {
    const saved: unknown = JSON.parse(localStorage.getItem(pinnedKey) ?? 'null')
    if (Array.isArray(saved)) {
      return [...new Set(saved.filter((value): value is string => typeof value === 'string' && Boolean(value.trim())))].slice(0, maxPinned)
    }
  } catch { /* Ignore unavailable or invalid preferences. */ }
  return [...defaultTypes]
}

async function loadTypes() {
  if (catalogStatus.value === 'loading' || catalogStatus.value === 'ready') return
  catalogStatus.value = 'loading'
  try {
    foundTypes.value = [...new Set(await props.loadTypes())]
    catalogStatus.value = 'ready'
  } catch { catalogStatus.value = 'error' }
}

function openTypes(mode: 'other' | 'custom') {
  typeMode.value = mode
  typeSearch.value = ''
  typeMessage.value = ''
  draftTypes.value = [...visiblePinned.value]
  typeDialog.value?.showModal()
  void loadTypes()
}

function togglePinned(type: string) {
  typeMessage.value = ''
  if (draftTypes.value.includes(type)) draftTypes.value = draftTypes.value.filter(value => value !== type)
  else if (draftTypes.value.length < maxPinned) draftTypes.value = [...draftTypes.value, type]
  else typeMessage.value = `已选满 ${maxPinned} 个类型，请先取消一项。`
}

function typeLabel(type: string) {
  return categoryText(type)
}

function saveTypes() {
  pinnedTypes.value = [...draftTypes.value]
  try { localStorage.setItem(pinnedKey, JSON.stringify(pinnedTypes.value)) } catch { /* Keep the current page selection. */ }
  typeDialog.value?.close()
}

function selectCategory(type: string) { emit('select', type) }
onMounted(loadTypes)
</script>

<template>
  <div class="case-type-row" role="group" aria-label="诈骗类型筛选">
    <div class="type-scroll" data-testid="community-type-scroll">
      <button class="chip" type="button" :class="{ 'chip-active': !modelValue }" :aria-pressed="!modelValue"
        @click="selectCategory('')">全部类型</button>
      <button v-for="type in visiblePinned" :key="type" class="chip" type="button"
        :class="{ 'chip-active': modelValue === type }" :aria-pressed="modelValue === type"
        @click="selectCategory(type)">{{ typeLabel(type) }}</button>
    </div>
    <div class="type-actions">
      <button class="chip" type="button" :class="{ 'chip-active': otherCategory }" aria-haspopup="dialog"
        @click="openTypes('other')">其他<span v-if="otherCategory"> · {{ typeLabel(otherCategory) }}</span></button>
      <button class="chip type-custom" type="button" aria-haspopup="dialog" @click="openTypes('custom')">自定义</button>
    </div>
  </div>
  <dialog ref="typeDialog" class="type-dialog" aria-labelledby="type-dialog-title">
    <header class="section-heading">
      <h2 id="type-dialog-title">{{ typeMode === 'custom' ? '自定义诈骗类型' : '其他诈骗类型' }}</h2>
      <button class="text-button" type="button" aria-label="关闭类型选择" @click="typeDialog?.close()">关闭</button>
    </header>
    <label class="type-search">查找诈骗类型<input v-model="typeSearch" type="search" placeholder="输入类型名称" autofocus /></label>
    <p v-if="typeMode === 'custom'" class="field-help" aria-live="polite">已选 {{ draftTypes.length }} / {{ maxPinned }} 个快捷类型</p>
    <p v-if="catalogStatus === 'loading'" class="field-help" role="status">正在读取社区案例类型…</p>
    <p v-if="catalogStatus === 'error'" class="field-help" role="alert">部分案例类型暂未加载。<button class="text-button" type="button" @click="loadTypes">重试</button></p>
    <div class="type-options" role="group" aria-label="可选诈骗类型">
      <template v-if="typeMode === 'custom'">
        <label v-for="type in typeOptions" :key="type" class="type-option">
          <input type="checkbox" :checked="draftTypes.includes(type)"
            @change="togglePinned(type); ($event.target as HTMLInputElement).checked = draftTypes.includes(type)" />
          {{ typeLabel(type) }}
        </label>
      </template>
      <button v-for="type in typeMode === 'other' ? typeOptions : []" :key="type" type="button" class="type-option"
        @click="selectCategory(type); typeDialog?.close()">{{ typeLabel(type) }}</button>
    </div>
    <p v-if="!typeOptions.length && catalogStatus === 'ready'" class="field-help">{{ typeSearch ? '没有匹配的诈骗类型。' : '当前没有其他可选类型。' }}</p>
    <p v-if="typeMessage" class="field-help" role="status">{{ typeMessage }}</p>
    <footer v-if="typeMode === 'custom'" class="type-dialog-actions">
      <button class="button button-light" type="button" @click="typeDialog?.close()">取消</button>
      <button class="button button-primary" type="button" @click="saveTypes">保存</button>
    </footer>
  </dialog>
</template>

<style scoped>
.chip { border:1px solid var(--border); background:var(--surface); border-radius:999px; padding:6px 12px; cursor:pointer; }
.chip-active { background:var(--navy); color:#fff; border-color:var(--navy); }
.case-type-row { display:flex; align-items:flex-start; gap:10px; margin-top:12px; padding-top:12px; border-top:1px solid var(--border); }
.type-scroll { display:flex; gap:8px; min-width:0; overflow-x:auto; overscroll-behavior-x:contain; padding:4px 3px 6px; }
.type-scroll .chip { flex:none; white-space:nowrap; }
.type-actions { display:flex; gap:6px; flex:none; padding-top:4px; margin-left:auto; }
.type-actions button { white-space:nowrap; max-width:10rem; overflow:hidden; text-overflow:ellipsis; }
.type-custom { color:#254e70; font-weight:700; }
.type-dialog { width:min(620px,calc(100% - 28px)); max-height:calc(100dvh - 32px); padding:20px; color:var(--ink); background:var(--surface); border:1px solid var(--border); border-radius:6px; }
.type-dialog::backdrop { background:rgb(12 23 39 / .5); }
.type-search { display:grid; gap:5px; margin:12px 0; font-size:14px; }
.type-options { display:grid; grid-template-columns:repeat(auto-fit,minmax(190px,1fr)); gap:6px; max-height:36vh; overflow:auto; padding:5px; }
.type-option { display:flex; gap:8px; align-items:center; padding:8px; text-align:left; font:inherit; color:var(--ink); border:1px solid var(--border); background:#fff; border-radius:4px; }
.type-option:hover,.type-option:has(input:checked) { background:var(--ice); }
.type-dialog-actions { display:flex; justify-content:flex-end; gap:8px; margin-top:12px; }

.type-search input { width:100%; min-width:0; padding:8px; border:1px solid var(--border); border-radius:4px; color:var(--ink); background:#fff; }
@media (max-width:560px) { .type-actions button:first-child { max-width:5.5rem; } }
</style>
