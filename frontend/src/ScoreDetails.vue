<script setup lang="ts">
import type { Result } from './practice'
defineProps<{ result: Result }>()
</script>

<template>
  <div class="results">
    <div v-if="result.scoreStatus === 'DEGRADED'" class="notice">
      <strong>本题未评分</strong>
      {{ result.degradedCode === 'AI_BUDGET_EXCEEDED' ? '今日 AI 额度不足。' : '评分服务暂时不可用。' }}
      可对照下方参考答案复习。
    </div>
    <template v-else>
      <div class="result-title">
        <h3>{{ result.mock ? '模拟评分' : '本题得分' }}</h3>
        <span><b>{{ result.totalScore }}</b> / {{ result.maxScore }}</span>
      </div>
      <ul class="points">
        <li v-for="point in result.score" :key="point.code">
          <div class="point">
            <div>
              <span v-if="point.missing" class="tag missing">缺失</span>
              <span v-else-if="point.supplementedAt" class="tag added">第 {{ point.supplementedAt }} 次追问补齐</span>
              <span v-else class="tag">初答覆盖</span>
              {{ point.description || point.code }}
            </div>
            <small>权重 {{ point.weight }} · {{ point.score }}/5</small>
          </div>
          <p v-if="point.evidence" class="evidence">“{{ point.evidence }}”</p>
        </li>
      </ul>
    </template>
    <details :open="result.scoreStatus === 'DEGRADED'">
      <summary>参考答案与口述示例</summary>
      <p>{{ result.referenceAnswer }}</p>
      <h4>面试时可以这样说</h4>
      <p>{{ result.oralSummary }}</p>
    </details>
  </div>
</template>

<style scoped>
.results { margin-top: 24px; border-top: 1px solid var(--line); padding-top: 22px }
.result-title, .point { display: flex; align-items: baseline; justify-content: space-between; gap: 12px }
.result-title b { font-size: 26px; color: var(--green) }
.points { list-style: none; margin: 8px 0 20px; padding: 0 }
li { border-bottom: 1px solid var(--line); padding: 12px 0 }
.tag { margin-right: 6px }
.missing { color: #a84420; background: #fff0e6 }
.added { background: #e5f1ff; color: #275ea2 }
small, .evidence { color: var(--quiet); font-size: 13px }
small { white-space: nowrap }
.evidence { margin: 6px 0 0 }
summary { cursor: pointer; font-weight: 600; color: var(--green) }
details p { white-space: pre-line }
@media (max-width: 560px) {
  .point { display: grid; gap: 4px }
}
</style>
