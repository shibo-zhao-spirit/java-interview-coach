<script setup lang="ts">
import { onMounted, ref } from 'vue'

const status = ref('正在连接后端…')
const config = ref<null | {
  mockEnabled: boolean
  timezone: string
  guestQuestionsPerSession: number
  guestSessionsPerDay: number
  userQuestionsPerSession: number
  userSessionsPerDay: number
}>(null)

onMounted(async () => {
  try {
    const res = await fetch('/api/v1/config')
    if (!res.ok) throw new Error(String(res.status))
    config.value = await res.json()
    status.value = '后端已连接'
  } catch {
    status.value = '后端未连接（先启动后端再刷新）'
  }
})
</script>

<template>
  <main class="page">
    <h1>Java 实习面试陪练</h1>
    <p class="status">{{ status }}</p>
    <ul v-if="config">
      <li>游客：每轮 {{ config.guestQuestionsPerSession }} 题，每天 {{ config.guestSessionsPerDay }} 轮</li>
      <li>登录：每轮 {{ config.userQuestionsPerSession }} 题，每天 {{ config.userSessionsPerDay }} 轮</li>
      <li>时区：{{ config.timezone }}，AI 模式：{{ config.mockEnabled ? 'mock' : '真实模型' }}</li>
    </ul>
    <p class="note">模块 1 占位页，答题流程在后续模块。</p>
  </main>
</template>

<style scoped>
.page {
  font-family: system-ui, sans-serif;
  max-width: 640px;
  margin: 48px auto;
  padding: 0 20px;
  line-height: 1.7;
}
.status {
  font-weight: 600;
}
.note {
  color: #666;
}
</style>
