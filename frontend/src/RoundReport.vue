<script setup lang="ts">
import { onMounted } from 'vue'
import { scoreLabels, type Report } from './practice'
import ScoreDetails from './ScoreDetails.vue'

const props = defineProps<{ report: Report, questionId?: string }>()

onMounted(() => {
  const target = props.questionId && document.getElementById('question-' + props.questionId)
  if (target) {
    target.focus({ preventScroll: true })
    target.scrollIntoView({ block: 'start' })
  } else {
    window.scrollTo(0, 0)
  }
})
</script>

<template>
  <section class="report-head">
    <div>
      <div class="eyebrow">本轮共 {{ report.questions.length }} 题 · {{ scoreLabels[report.scoreStatus] }}</div>
      <h1>本轮报告</h1>
    </div>
    <div v-if="report.scoreStatus !== 'DEGRADED' && report.totalScore !== null" class="total">
      <b>{{ report.totalScore }}</b> / {{ report.scoredMaxScore }} 分
    </div>
  </section>
  <p v-if="report.scoreStatus !== 'SCORED'" class="notice">
    {{ report.scoreStatus === 'PARTIAL' ? '本轮未完整评分，得分和满分只统计已评分题。' : '本轮未评分，可逐题查看参考答案。' }}
  </p>
  <article v-for="(item, i) in report.questions" :id="'question-' + item.originalQuestion.questionId"
    :key="item.id" class="card" tabindex="-1" :class="{ selected: questionId === item.originalQuestion.questionId }">
    <div class="eyebrow">
      第 {{ i + 1 }} 题 · {{ item.originalQuestion.category }} · 追问 {{ item.followUpCount }} 次
    </div>
    <h2>{{ item.originalQuestion.prompt }}</h2>
    <ScoreDetails :result="item.result" :expanded="questionId === item.originalQuestion.questionId" />
  </article>
</template>

<style scoped>
.selected { border-color: black; scroll-margin-top: 76px }
</style>
