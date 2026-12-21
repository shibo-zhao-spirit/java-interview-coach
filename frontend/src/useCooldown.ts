import { onBeforeUnmount, ref } from 'vue'

// 三个操作的短窗互相独立。只记截止时间，切换标签页或刷新都不延长等待。
export function useCooldown(action: 'login' | 'start' | 'answer') {
  const key = 'coach.retry.' + action
  const seconds = ref(0)
  let timer: number | undefined

  function countdown(until: number) {
    window.clearInterval(timer)
    function tick() {
      seconds.value = Math.max(0, Math.ceil((until - Date.now()) / 1000))
      if (!seconds.value) {
        window.clearInterval(timer)
        sessionStorage.removeItem(key)
      }
    }
    tick()
    if (seconds.value) timer = window.setInterval(tick, 1000)
  }

  function wait(delay: number) {
    const until = Date.now() + delay * 1000
    sessionStorage.setItem(key, String(until))
    countdown(until)
  }

  const saved = Number(sessionStorage.getItem(key))
  if (saved) countdown(saved)
  onBeforeUnmount(() => window.clearInterval(timer))
  return { seconds, wait }
}
