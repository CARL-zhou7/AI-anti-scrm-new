<script setup lang="ts">
import { computed } from 'vue'
import type { Profile, Level, Scenario, VictimFacts, VictimProfilePayload } from '../api/types'
import { contentApi } from '../api/content'
const props = defineProps<{ profile: Profile; selectedScenarioCode?: Scenario['code']; showFinancialSection?: boolean }>()
const selectedProfile = computed(() => 'scenarioProfiles' in props.profile
  ? props.profile.scenarioProfiles?.find(p => p.scenarioCode === props.selectedScenarioCode) : undefined)
const financialFields = [
  { key: 'incomeDescription', label: '收入', money: false },
  { key: 'monthlyExpenseYuan', label: '每月支出', money: true },
  { key: 'initialSavingsYuan', label: '初始存款', money: true },
  { key: 'availableFundsYuan', label: '可立即动用资金', money: true },
  { key: 'reservedFundsYuan', label: '预留合计', money: true },
  { key: 'generalReserveFundsYuan', label: '普通预留', money: true },
  { key: 'emergencyReserveFundsYuan', label: '应急预留', money: true },
  { key: 'reservedFundsNote', label: '预留资金安排', money: false },
] as const
const factFields = computed(() => [
  { key: 'familyStatus', label: '家庭生活', money: false },
  ...(props.showFinancialSection ? [] : financialFields),
  { key: 'generalDecisionTraits', label: '一般决策特点', money: false },
] as const)
const yuan = new Intl.NumberFormat('zh-CN')
function factValue(profile: VictimProfilePayload, field: { key: keyof VictimFacts; money: boolean }) {
  const value = profile[field.key]
  if ((profile.profileSchemaVersion ?? 1) < 2 || value == null)
    return props.showFinancialSection ? '档案未填写' : '未记录'
  if (typeof value === 'number' && field.money)
    return props.showFinancialSection ? `${yuan.format(value)} 元` : `${value}元`
  return value
}
const scenarioFields = [{ key: 'needs', label: '场景需求' }, { key: 'relevantExperience', label: '相关经验' }, { key: 'judgmentBasis', label: '判断依据' }, { key: 'verificationHabits', label: '核实习惯' }, { key: 'actionBoundaries', label: '行动边界' }, { key: 'stopConditions', label: '停止条件' }, { key: 'recentEvents', label: '近期事件' }, { key: 'consultationsTransactions', label: '咨询或交易经历' }, { key: 'sharedExperiences', label: '共同经历' }, { key: 'contactBackground', label: '接触背景' }, { key: 'initialTrustMode', label: '初始信任方式' }] as const
defineEmits<{ avatarError: [key: string] }>()
const levels: Record<Level, string> = { LOW: '低', MEDIUM: '中', HIGH: '高' }
</script>

<template>
  <article class="profile-detail" data-testid="profile-detail">
    <img :key="profile.avatar.key" class="detail-avatar" :src="contentApi.avatarUrl(profile.avatar)" :alt="profile.name + '的头像'"
      @error="$emit('avatarError', profile.avatar.key)" />
    <h3>{{ profile.name }} <small>{{ profile.age }}岁 · {{ profile.gender }}</small></h3>
    <section v-if="showFinancialSection && !('fraudExperience' in profile)" class="profile-financials"
      data-testid="profile-financials" aria-label="虚构资金设定">
      <h4>虚构资金设定</h4>
      <p>按本场开局画像列出，与体验页的演练积分分别记录。</p>
      <dl>
        <template v-for="field in financialFields" :key="field.key">
          <dt>{{ field.label }}</dt><dd>{{ factValue(profile, field) }}</dd>
        </template>
      </dl>
    </section>
    <dl>
      <dt>身份</dt><dd>{{ profile.identity }}</dd>
      <dt>人物描述</dt><dd>{{ profile.description }}</dd>
      <template v-if="'fraudExperience' in profile">
        <dt>诈骗经验</dt><dd>{{ levels[profile.fraudExperience] }}</dd>
        <dt>话术能力</dt><dd>{{ levels[profile.speechSkill] }}</dd>
        <dt>心理操控能力</dt><dd>{{ levels[profile.manipulationSkill] }}</dd>
        <dt>行为特点</dt><dd>{{ profile.behaviorTraits }}</dd>
      </template>
      <template v-else>
        <dt>防骗意识</dt><dd>{{ levels[profile.antiFraudAwareness] }}</dd>
        <dt>风险倾向</dt><dd>{{ levels[profile.riskTendency] }}</dd>
        <dt>性格特点</dt><dd>{{ profile.personalityTraits }}</dd>
        <template v-for="field in factFields" :key="field.key"><dt>{{ field.label }}</dt>
          <dd>{{ factValue(profile, field) }}</dd></template>
        <template v-if="selectedProfile"><template v-for="field in scenarioFields" :key="field.key"><dt>{{ field.label }}</dt><dd>{{ selectedProfile[field.key] }}</dd></template></template>
      </template>
      <dt>时间</dt><dd>{{ profile.contextTime }}</dd>
      <dt>地点</dt><dd>{{ profile.contextPlace }}</dd>
      <dt>当前状态</dt><dd>{{ profile.currentState }}</dd>
    </dl>
  </article>
</template>

<style scoped>
.profile-financials { margin:0 0 12px; padding:10px 12px; border:1px solid #8398a566; border-radius:6px; background:#829db01a; }
.profile-financials h4 { margin:0; }
.profile-financials p { margin:3px 0 8px; font-size:.85rem; }
.profile-financials dd { font-variant-numeric:tabular-nums; }
</style>
