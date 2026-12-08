<script setup lang="ts">
import { sourceTypes } from '../api/cases'
import type { SourceInput, SourceType } from '../api/cases'

const props = withDefaults(defineProps<{ modelValue: SourceInput[]; max?: number; disabled?: boolean }>(), {
  max: 20,
  disabled: false,
})
const emit = defineEmits<{ 'update:modelValue': [value: SourceInput[]] }>()

function update(index: number, patch: Partial<SourceInput>) {
  emit('update:modelValue', props.modelValue.map((source, at) => at === index ? { ...source, ...patch } : source))
}
function add() {
  if (props.modelValue.length < props.max) {
    emit('update:modelValue', [...props.modelValue, { type: 'TESTIMONY', quote: '' }])
  }
}
function remove(index: number) {
  emit('update:modelValue', props.modelValue.filter((_, at) => at !== index))
}
</script>

<template>
  <fieldset class="source-editor" :disabled="disabled">
    <legend>来源与摘录 <span class="quiet-label">（可选，最多 {{ max }} 条）</span></legend>
    <p class="field-help">没有来源也可以提交，但完整度不会超过 3 星；未核实的内容请不要填写真实个人信息。</p>
    <ol v-if="modelValue.length" class="source-list">
      <li v-for="(source, index) in modelValue" :key="index" class="source-row">
        <label>
          <span>来源类型</span>
          <select :value="source.type" data-testid="source-type" @change="update(index, { type: ($event.target as HTMLSelectElement).value as SourceType })">
            <option v-for="option in sourceTypes" :key="option.value" :value="option.value">{{ option.label }}</option>
          </select>
        </label>
        <label>
          <span>位置或说明（可选）</span>
          <input :value="source.locator ?? ''" maxlength="500" placeholder="例如：聊天记录第 3 页" data-testid="source-locator" @input="update(index, { locator: ($event.target as HTMLInputElement).value })">
        </label>
        <label class="source-quote">
          <span>摘录</span>
          <textarea :value="source.quote" maxlength="4000" rows="2" placeholder="与案例相关的原文摘录" data-testid="source-quote" @input="update(index, { quote: ($event.target as HTMLTextAreaElement).value })"></textarea>
        </label>
        <button type="button" class="button button-light source-remove" data-testid="source-remove" @click="remove(index)">删除来源</button>
      </li>
    </ol>
    <button type="button" class="button button-light" data-testid="source-add" :disabled="disabled || modelValue.length >= max" @click="add">添加来源</button>
  </fieldset>
</template>

<style scoped>
.source-editor { border:1px solid var(--border); border-radius:4px; padding:14px 16px; margin:18px 0; min-width:0; }
.source-editor legend { padding:0 6px; font-weight:700; }
.source-list { list-style:none; padding:0; margin:0; display:grid; gap:12px; }
.source-row { display:grid; grid-template-columns:minmax(130px,.45fr) minmax(0,1fr); gap:8px 12px; border-top:1px solid var(--border); padding-top:12px; }
.source-row label { margin:0; }
.source-row label span { display:block; margin-bottom:4px; font-size:13px; font-weight:650; }
.source-quote { grid-column:1/-1; }
.source-remove { justify-self:start; }
.source-editor select,.source-editor textarea { display:block; width:100%; border:1px solid #b6c8d7; border-radius:4px; padding:10px 12px; background:#fff; color:var(--ink); font:inherit; }
@media(max-width:640px) { .source-row { grid-template-columns:1fr; } }
</style>
