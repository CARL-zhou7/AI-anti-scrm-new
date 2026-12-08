<script setup lang="ts">
export type AmountMode = 'UNKNOWN' | 'ZERO' | 'AMOUNT' | 'INHERIT' | 'CLEAR'

const props = defineProps<{
  mode: AmountMode
  amount: string
  options: { value: AmountMode; label: string }[]
}>()
const emit = defineEmits<{ 'update:mode': [value: AmountMode]; 'update:amount': [value: string] }>()
</script>

<template>
  <div class="amount-field">
    <label>
      <span>涉案金额</span>
      <select :value="mode" data-testid="amount-mode" @change="emit('update:mode', ($event.target as HTMLSelectElement).value as AmountMode)">
        <option v-for="option in options" :key="option.value" :value="option.value">{{ option.label }}</option>
      </select>
    </label>
    <label v-if="mode === 'AMOUNT'">
      <span>金额（整元）</span>
      <input :value="amount" inputmode="numeric" pattern="[0-9]*" maxlength="10" placeholder="例如：5000" data-testid="amount-value" @input="emit('update:amount', ($event.target as HTMLInputElement).value.replace(/\D/g, ''))">
    </label>
    <p class="field-help">金额未知与明确为零是不同的信息，请按真实情况选择；不要编造金额。</p>
  </div>
</template>

<style scoped>
.amount-field { margin:18px 0; }
.amount-field label { margin:0 0 10px; max-width:320px; }
.amount-field label span { display:block; margin-bottom:4px; font-size:14px; font-weight:650; }
.amount-field select { display:block; width:100%; border:1px solid #b6c8d7; border-radius:4px; padding:10px 12px; background:#fff; color:var(--ink); font:inherit; }
</style>
