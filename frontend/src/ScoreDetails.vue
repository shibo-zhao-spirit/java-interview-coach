<script setup lang="ts">
import type { Result } from './practice'
defineProps<{ result: Result, expanded?: boolean }>()
const outcomes: Record<string, string> = {
  BASIC_COMPLETE: '基础题，无需追问',
  CORRECTION: '基础题，已引导纠正一次',
  HINT_ANSWERED: '提示后答出，本题得分上限为满分的 60%',
  HINT_MISSED: '提示后仍未答出',
  DEEP: '深挖追问已计入对应评分点'
}
const reasons: Record<string, string> = {
  AI_BUDGET_EXCEEDED: '今日 AI 额度不足。',
  AI_TIMEOUT: '评分超时。',
  AI_RESTARTED: '服务重启，评分中断。'
}
</script>

<template>
  <div class="results">
    <div v-if="result.scoreStatus === 'DEGRADED'" class="notice">
      <strong>本题未评分</strong>
      {{ reasons[result.degradedCode || ''] || '评分服务暂时不可用。' }}
      可对照下方参考答案复习。
    </div>
    <template v-else>
      <div class="result-title">
        <h3>{{ result.mock ? '模拟评分' : '本题得分' }}</h3>
        <span><b>{{ result.totalScore }}</b> / {{ result.maxScore }}</span>
      </div>
      <p v-if="result.outcome && outcomes[result.outcome]">{{ outcomes[result.outcome] }}</p>
      <ul class="points">
        <li v-for="point in result.score" :key="point.code">
          <div class="point">
            <div>
              <span v-if="point.score == null" class="tag">未评分，不计入满分</span>
              <span v-else-if="point.score > 0 && !point.evidence && point.evidenceAt == null" class="tag">引文未核实</span>
              <span v-else-if="point.missing && point.score > 0" class="tag">部分覆盖</span>
              <span v-else-if="point.missing" class="tag missing">缺失</span>
              <span v-else-if="point.supplementedAt" class="tag added">第 {{ point.supplementedAt }} 次追问补齐</span>
              <span v-else class="tag">初答覆盖</span>
              {{ point.description || point.code }}
            </div>
            <small>权重 {{ point.weight }} <template v-if="point.score != null">· {{ point.score }}/5</template></small>
          </div>
          <p v-if="point.conceptError || (point.initialMissing && point.supplementedAt)" class="evidence">
            {{ point.conceptError ? '初答概念错误' : '初答未完整覆盖' }}
            <template v-if="point.initialScore != null"> · 初答 {{ point.initialScore }}/5</template>
            <template v-if="point.supplementedAt"> · 补答最高 4/5</template>
          </p>
          <template v-if="point.sources?.length">
            <p v-for="(source, index) in point.sources" :key="index" class="evidence">
              {{ source.turn ? '第 ' + source.turn + ' 次追答' : '初答' }} “{{ source.quote }}”
            </p>
          </template>
          <p v-else-if="point.evidence" class="evidence">
            {{ (point.evidenceAt ?? point.supplementedAt) ? '第 ' + (point.evidenceAt ?? point.supplementedAt) + ' 次追答' : '初答' }}
            “{{ point.evidence }}”
          </p>
          <p v-if="point.deepEvidence" class="evidence">深挖追答 “{{ point.deepEvidence }}”</p>
        </li>
      </ul>
    </template>
    <details :open="expanded || result.scoreStatus === 'DEGRADED'">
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
.result-title b { font-size: 26px }
.points { list-style: none; margin: 8px 0 20px; padding: 0 }
li { border-bottom: 1px solid var(--line); padding: 12px 0 }
.tag { margin-right: 6px }
.missing { border-color: black; font-weight: 600 }
.added { border-style: dashed }
small, .evidence { font-size: 13px }
small { white-space: nowrap }
.evidence { margin: 6px 0 0; white-space: pre-line }
summary { cursor: pointer; font-weight: 600 }
details p { white-space: pre-line }
@media (max-width: 560px) {
  .point { display: grid; gap: 4px }
}
</style>
