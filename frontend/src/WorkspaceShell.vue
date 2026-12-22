<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from 'vue'
import type { ReviewSection, Workspace } from './practice'
import Icon from './Icon.vue'

const props = defineProps<{ workspace?: Workspace, busy: boolean, active: boolean, review?: ReviewSection }>()
const emit = defineEmits<{ account: [], create: [], review: [section: ReviewSection] }>()
const media = window.matchMedia('(max-width: 760px)')
const narrow = ref(media.matches)
const collapsed = ref(false)
const sidebar = ref<HTMLElement>()
const dailyLimit = computed(() => props.workspace?.user
  ? props.workspace.config.userSessionsPerDay : props.workspace?.config.guestSessionsPerDay)

function resize() {
  narrow.value = media.matches
}
media.addEventListener('change', resize)
onBeforeUnmount(() => media.removeEventListener('change', resize))

function toggle() {
  if (sidebar.value instanceof HTMLDialogElement) sidebar.value.showModal()
  else collapsed.value = !collapsed.value
}

function close() {
  if (sidebar.value instanceof HTMLDialogElement) sidebar.value.close()
}
</script>

<template>
  <component :is="narrow ? 'dialog' : 'aside'" v-show="narrow || !collapsed" ref="sidebar"
    class="sidebar" aria-label="工作台导航" @click.self="close">
    <div class="rail">
      <div class="brand">
        <Icon name="code" /> Java 面试陪练
        <button v-if="narrow" class="icon-button" aria-label="收起侧栏" @click="close">
          <Icon name="close" />
        </button>
      </div>
      <nav aria-label="练习">
        <button class="new" :disabled="busy || !workspace" @click="close(); emit('create')">
          <Icon name="plus" />{{ active && review ? '继续练习' : '新建练习' }}
        </button>
        <button :disabled="busy || !workspace" :aria-current="review === 'history' ? 'page' : undefined"
          @click="close(); emit('review', 'history')"><Icon name="history" />历史记录</button>
        <button :disabled="busy || !workspace" :aria-current="review === 'mistakes' ? 'page' : undefined"
          @click="close(); emit('review', 'mistakes')"><Icon name="book" />错题本</button>
      </nav>
      <div v-if="workspace" class="account">
        <Icon name="user" />
        <span v-if="workspace.user" class="email" tabindex="0">{{ workspace.user.email }}</span>
        <span v-else>游客</span>
        <div v-if="workspace.user" class="email-tip" aria-hidden="true">{{ workspace.user.email }}</div>
        <button :disabled="busy" @click="close(); emit('account')">
          {{ workspace.user ? '退出登录' : '登录' }}
        </button>
      </div>
    </div>
  </component>

  <div class="workspace" :class="{ practicing: active && !review }">
    <header>
      <button class="icon-button" :aria-label="narrow || collapsed ? '展开侧栏' : '收起侧栏'" @click="toggle">
        <Icon :name="narrow ? 'menu' : 'panel'" />
      </button>
      <strong>{{ active && !review ? '练习中' : '面试工作台' }}</strong>
      <div v-if="workspace" class="meta">
        <span v-if="workspace.config.mockEnabled" class="tag">模拟评分</span>
        <span class="quota"><Icon name="quota" />今日剩余 {{ workspace.config.remainingSessionsToday }} / {{ dailyLimit }} 轮</span>
      </div>
    </header>
    <main><slot /></main>
  </div>
</template>

<style scoped>
.sidebar {
  flex: 0 0 244px;
  min-width: 0;
  background: white;
  color: inherit;
  border: 0;
  border-right: 1px solid var(--line);
  padding: 0;
  position: sticky;
  top: 0;
  height: 100dvh;
}
.rail { display: flex; flex-direction: column; height: 100%; padding: 0 18px; overflow-y: auto }
.brand, .account, nav button, header, .meta, .quota { display: flex; align-items: center; gap: 12px }
.brand { min-height: 78px; padding: 0 10px; font-weight: 700; font-size: 18px; gap: 10px }
.brand svg:first-child { width: 28px; height: 28px; stroke-width: 2.2 }
.brand button { margin-left: auto }
nav { margin: 16px 0 32px; display: grid; gap: 8px }
nav button { justify-content: flex-start; padding: 11px 15px; font-weight: 500; font-size: 15px }
nav .new { border: 1px solid var(--line); font-weight: 600; margin-bottom: 6px }
nav button[aria-current] { border-color: black; font-weight: 600 }
.account { position: relative; margin-top: auto; padding: 18px 6px; border-top: 1px solid var(--line); font-size: 14px; gap: 9px }
.account span { flex: 1; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; min-width: 0 }
.email-tip {
  display: none; position: absolute; bottom: calc(100% - 8px); left: 0; right: 0;
  background: white; border: 1px solid var(--line); border-radius: 8px; padding: 10px;
  overflow-wrap: anywhere; line-height: 1.5; z-index: 1;
}
.email:hover + .email-tip, .email:focus + .email-tip { display: block }
.account button { padding: 5px 12px; border: 1px solid var(--line); font-size: 13px }
.workspace { flex: 1; min-width: 0 }
header { height: 68px; padding: 0 32px 0 24px; border-bottom: 1px solid var(--line); gap: 10px }
header strong { font-size: 15px; font-weight: 600 }
.meta { margin-left: auto; font-size: 14px; gap: 20px }
.quota { gap: 7px; white-space: nowrap }
.quota svg { width: 17px; height: 17px }
main { max-width: 876px; padding: 0 32px; margin: clamp(38px, 7vh, 84px) auto 56px; overflow-wrap: anywhere }
.practicing { display: flex; flex-direction: column; height: 100dvh; min-height: 510px }
.practicing header { flex: none }
.practicing main {
  display: flex; flex-direction: column; flex: 1; width: 100%; min-height: 0;
  margin-block: clamp(14px, 3vh, 32px) 0;
}
@media (max-width: 760px) {
  /* 视口变窄时先让出侧栏空间，避免等待 matchMedia 回调的一帧横向溢出。 */
  aside.sidebar { display: none }
  dialog.sidebar { position: fixed; margin: 0; width: min(284px, 90vw); max-height: none; border: 0 }
  header { padding: 0 16px 0 10px; height: 58px; gap: 6px }
  .meta { gap: 10px; font-size: 12px }
  .quota svg { display: none }
  main { margin: 28px auto 32px; padding: 0 18px }
}
@media (max-width: 380px) {
  header strong { font-size: 13px }
  .meta { gap: 5px }
  .tag { font-size: 11px; padding: 1px 4px }
}
</style>
