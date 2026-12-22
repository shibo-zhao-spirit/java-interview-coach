<script setup lang="ts">
import { computed, ref } from 'vue'
import { quotaNotice, type Workspace } from './practice'
import Icon from './Icon.vue'

const props = defineProps<{ workspace: Workspace, busy: boolean, cooldown: number }>()
defineEmits<{ start: [category: string | null], account: [], retry: [] }>()

const icons: Record<string, InstanceType<typeof Icon>['$props']['name']> = {
  Java基础与集合: 'cup', JVM: 'chip', MySQL: 'database', Redis: 'layers', Spring: 'leaf', 并发: 'branch'
}
const category = ref<string | null>(null)
const config = computed(() => props.workspace.config)
const count = computed(() => props.workspace.user
  ? config.value.userQuestionsPerSession : config.value.guestQuestionsPerSession)
const selected = computed(() => props.workspace.categories?.find(c => c.category === category.value))
const supplement = computed(() => selected.value ? Math.max(count.value - selected.value.questionCount, 0) : 0)
</script>

<template>
  <form @submit.prevent="$emit('start', category)">
    <div class="intro">
      <div>
        <h1>新建练习</h1>
        <p v-if="workspace.user">每天 {{ config.userSessionsPerDay }} 轮，每轮 {{ count }} 题。每题最多追问两次。</p>
        <p v-else>游客每天 {{ config.guestSessionsPerDay }} 轮，每轮 {{ count }} 题。仅第一题可追问一次。</p>
      </div>
      <svg class="sketch" viewBox="0 0 152 90" fill="white" stroke="currentColor" stroke-width="2"
        stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
        <path d="M6 81h139M14 76h88l9-53q.5-4-4-4H32q-4 0-5 4L17 76M10 76h109q-1 5-6 5H17q-5 0-7-5Z"/>
        <path d="m54 41-9 7 7 7m22-14 7 7-9 7m-6-19-7 24" stroke-width="2.6"/>
        <path d="M133 56q15-2 10 9-3 5-11 5M104 52h31l-3 23q-1 6-7 6h-11q-6 0-7-6ZM105 58h29"/>
        <path d="M117 45c5-6-5-8 1-14m7 14c6-7-5-10 2-18M11 32v10m-5-5h10M94 5v7m-3.5-3.5h7"/>
      </svg>
    </div>

    <fieldset v-if="workspace.categories?.length" :disabled="busy">
      <legend>选择分类</legend>
      <div class="choices">
        <label class="choice all" :class="{ selected: !category }">
          <input v-model="category" type="radio" name="category" :value="null" />
          <Icon name="shuffle" />
          <span><b>综合练习</b><small>从全部分类中随机抽题</small></span>
          <i><Icon v-if="!category" name="check" /></i>
        </label>
        <label v-for="item in workspace.categories" :key="item.category"
          class="choice" :class="{ selected: category === item.category }">
          <input v-model="category" type="radio" name="category" :value="item.category" />
          <Icon :name="icons[item.category] || 'code'" />
          <span>
            <b>{{ item.category }}</b>
            <small>{{ item.questionCount }} 道题<span v-if="item.privateQuestionCount"> · 含私有题 {{ item.privateQuestionCount }} 道</span></small>
          </span>
          <i><Icon v-if="category === item.category" name="check" /></i>
        </label>
      </div>
    </fieldset>
    <div v-else class="notice error" role="alert">
      {{ workspace.categories ? '暂无可练习的题目。' : '分类加载失败。' }}
      <button type="button" class="link" :disabled="busy" @click="$emit('retry')">重新加载</button>
    </div>

    <div class="start-row">
      <div aria-live="polite">
        <strong>本轮 {{ count }} 题</strong>
        <p v-if="!config.remainingSessionsToday">{{ quotaNotice(workspace) }}</p>
        <p v-else-if="cooldown">新建练习过于频繁，请在 {{ cooldown }} 秒后重试。</p>
        <p v-else-if="supplement">该分类有 {{ selected?.questionCount }} 题，将从其他公开题中补齐 {{ supplement }} 题。</p>
        <p v-else-if="!workspace.user">游客模式，<button type="button" class="link"
          :disabled="busy" @click="$emit('account')">登录</button>后每天可练 {{ config.userSessionsPerDay }} 轮，每轮 {{ config.userQuestionsPerSession }} 题。</p>
        <p v-else>{{ category || '综合练习' }} · 每轮消耗 1 次练习机会</p>
      </div>
      <button v-if="!config.remainingSessionsToday && !workspace.user" type="button" class="primary"
        :disabled="busy" @click="$emit('account')">登录或注册 <Icon name="arrow" /></button>
      <button v-else class="primary" :disabled="busy || !!cooldown || !workspace.categories?.length || !config.remainingSessionsToday">
        {{ config.remainingSessionsToday ? '开始练习' : '今日次数已用完' }} <Icon v-if="config.remainingSessionsToday" name="arrow" />
      </button>
    </div>
  </form>
</template>

<style scoped>
.intro, .start-row { display: flex; justify-content: space-between; align-items: center; gap: 20px }
.intro { margin-bottom: 36px }
.intro h1 { font-size: 32px; letter-spacing: .01em }
.intro p { font-size: 15px; margin-top: 8px }
.sketch { width: 142px; flex: none; margin-right: 10px }
fieldset { border: 0; padding: 0; margin: 0; min-width: 0 }
legend { font-weight: 600; font-size: 17px; padding: 0 0 15px }
.choices { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 14px }
.choice {
  position: relative; display: flex; gap: 14px; align-items: center; cursor: pointer;
  min-height: 96px; padding: 20px; border-radius: 12px; border: 1px solid var(--line);
}
.choice > svg { width: 25px; height: 25px; stroke-width: 1.5 }
.choice input { position: absolute; opacity: 0; width: 1px; height: 1px }
.choice:has(:focus-visible) { outline: 2px dashed; outline-offset: 3px }
.choice:hover { border-color: black }
.choice.selected { border-color: black; box-shadow: inset 0 0 0 1px black }
.choice i {
  flex: none; margin-left: auto; width: 18px; height: 18px; border: 1px solid #bbb;
  border-radius: 50%; display: grid; place-items: center;
}
.selected i { border-color: black }
.choice i svg { width: 14px; height: 14px; stroke-width: 2.5 }
.choice b { font-weight: 600; display: block; line-height: 1.4 }
.choice small { display: block; font-size: 13px; margin-top: 4px }
.all { grid-column: 1 / -1; min-height: 82px; padding-block: 16px }
.start-row { border-top: 1px solid var(--line); margin-top: 32px; padding-top: 24px }
.start-row p { font-size: 14px; margin-top: 3px }
.start-row .primary { min-width: 174px; flex: none }
@media (min-width: 761px) and (max-width: 1060px), (max-width: 735px) {
  .choices { grid-template-columns: repeat(2, minmax(0, 1fr)) }
  .sketch { width: 112px; margin-right: 0 }
}
@media (max-width: 560px) {
  .intro { margin-bottom: 24px; align-items: flex-start; gap: 8px }
  .sketch { width: 86px; margin-top: 8px }
  .intro h1 { font-size: 26px }
  .intro p { font-size: 14px }
  .choices { gap: 10px }
  .choice { min-height: 84px; padding: 12px; gap: 8px; flex-direction: column; align-items: flex-start }
  .choice > svg { width: 21px; height: 21px }
  .choice i { position: absolute; top: 13px; right: 12px; width: 16px; height: 16px }
  .choice b { font-size: 14px }
  .choice small { margin-top: 1px; font-size: 12px }
  .all { min-height: 72px; flex-direction: row; align-items: center; gap: 12px }
  .all i { top: auto }
  .start-row { margin-top: 22px; padding-top: 18px; align-items: stretch; flex-direction: column; gap: 14px }
}
</style>
