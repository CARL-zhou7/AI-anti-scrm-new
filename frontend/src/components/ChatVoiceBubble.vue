<script setup lang="ts">
import { computed } from 'vue'

const props = defineProps<{
  durationMs: number; own: boolean; unplayed: boolean; active: boolean; playing: boolean; disabled: boolean
}>()
defineEmits<{ toggle: [] }>()

const seconds = computed(() => Math.ceil(props.durationMs / 1000))
const width = computed(() => `${76 + 2.3 * Math.min(seconds.value, 60)}px`)
const label = computed(() => `${props.active ? '停止播放' : '播放'}语音，${seconds.value} 秒${props.unplayed ? '，未播放' : ''}`)
</script>

<template>
  <div class="voice-message" :class="{ 'voice-sent': own }" :style="{ '--voice-width': width }">
    <button type="button" class="voice-bubble" :class="{ 'voice-playing': playing }"
      :aria-label="label" :aria-pressed="active" :disabled="disabled" @click="$emit('toggle')">
      <span class="voice-icon" aria-hidden="true"><i></i><i></i><i></i></span>
      <span>{{ seconds }} 秒</span>
    </button>
    <span v-if="unplayed" class="voice-dot" aria-hidden="true"></span>
  </div>
</template>

<style scoped>
.voice-message { position:relative; display:flex; min-width:0; width:calc(var(--voice-width) + 14px); padding-inline-end:14px; box-sizing:border-box; }
.voice-sent { width:var(--voice-width); padding-inline-end:0; }
.voice-bubble { display:flex; align-items:center; justify-content:space-between; gap:8px; width:100%; min-height:38px;
  padding:7px 12px; border:0; border-radius:8px; background:#e7eef2; color:var(--ink); cursor:pointer; font:inherit;
  font-size:13px; font-variant-numeric:tabular-nums; white-space:nowrap; }
.voice-sent .voice-bubble { flex-direction:row-reverse; background:#dfede8; }
.voice-bubble:not(:disabled):hover { filter:brightness(.97); }
.voice-bubble:focus-visible { outline:2px solid var(--accent); outline-offset:2px; }
.voice-bubble:disabled { cursor:default; opacity:.65; }
.voice-dot { position:absolute; top:50%; right:2px; width:7px; height:7px; transform:translateY(-50%);
  border-radius:50%; background:#c63136; }
.voice-icon { position:relative; width:17px; height:20px; flex:none; }
.voice-sent .voice-icon { transform:scaleX(-1); }
.voice-icon::before { content:""; position:absolute; left:0; top:9px; width:3px; height:3px; border-radius:50%; background:currentColor; }
.voice-icon i { position:absolute; left:1px; top:50%; transform:translate(-50%,-50%); box-sizing:border-box;
  border:1.8px solid transparent; border-right-color:currentColor; border-radius:50%; }
.voice-icon i:nth-child(1) { width:11px; height:11px; }
.voice-icon i:nth-child(2) { width:18px; height:18px; }
.voice-icon i:nth-child(3) { width:25px; height:25px; }
.voice-playing .voice-icon i { animation:voice-wave 1s infinite; }
.voice-playing .voice-icon i:nth-child(2) { animation-delay:.14s; }
.voice-playing .voice-icon i:nth-child(3) { animation-delay:.28s; }
@keyframes voice-wave { 0%, 100% { opacity:.3; } 35%, 70% { opacity:1; } }
@media (prefers-reduced-motion:reduce) { .voice-playing .voice-icon i { animation:none; } }
</style>
