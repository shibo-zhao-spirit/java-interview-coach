<script setup lang="ts">
const paths = {
  code: 'm7 7-5 5 5 5m10-10 5 5-5 5M14 4l-4 16',
  panel: 'M5 4h14q2 0 2 2v12q0 2-2 2H5q-2 0-2-2V6q0-2 2-2ZM9 4v16',
  menu: 'M3 6h18M3 12h18M3 18h18',
  close: 'm6 6 12 12M6 18 18 6',
  plus: 'M12 4v16M4 12h16',
  history: 'M3 11a9 9 0 1 1 2.3 7M3 5v6h6m3-4v5l3 2',
  book: 'M5 18a2 2 0 0 1 2-2h12V3H7a2 2 0 0 0-2 2v13a2 2 0 0 0 2 2h12m-1-4v4M10 3v7l2-1.5 2 1.5V3',
  user: 'M16 8a4 4 0 1 1-8 0 4 4 0 1 1 8 0ZM4 21a8 6 0 0 1 16 0',
  quota: 'M21 12a9 9 0 1 1-9-9m4 1 1 .5m3 3 .5 1M12 7v5l3 2',
  arrow: 'M4 12h16m-6-6 6 6-6 6',
  check: 'm5 12 4 4L19 6',
  shuffle: 'M3 6h2q3 0 6 5l2 3q3 4 5 4h3m-3-3 3 3-3 3M3 18h2q2 0 4-3m5-6q2-3 4-3h3m-3-3 3 3-3 3',
  cup: 'M3 9h14v5a7 7 0 0 1-7 7 7 7 0 0 1-7-7ZM17 10h2a3 3 0 0 1 0 6h-2M6 3v2m4-3v3m4-2v2',
  chip: 'M5 5h14v14H5ZM9 9h6v6H9ZM9 2v3m6-3v3M9 19v3m6-3v3M2 9h3m-3 6h3m14-6h3m-3 6h3',
  database: 'M20 6a8 3 0 1 1-16 0 8 3 0 1 1 16 0ZM4 6v12a8 3 0 0 0 16 0V6M4 12a8 3 0 0 0 16 0',
  layers: 'm12 3 10 5-10 5L2 8Zm-10 9 10 5 10-5M2 16l10 5 10-5',
  leaf: 'M20 3C15 7 5 3 5 13a7 7 0 0 0 7 7c9 0 10-10 8-17ZM3 21l12-11',
  branch: 'M6 8a2.5 2.5 0 1 1 0-5 2.5 2.5 0 1 1 0 5Zm12 0a2.5 2.5 0 1 1 0-5 2.5 2.5 0 1 1 0 5Zm-6 13a2.5 2.5 0 1 1 0-5 2.5 2.5 0 1 1 0 5ZM6 8v1q0 3 3 3h6q3 0 3-3V8m-6 4v4'
}
defineProps<{ name: keyof typeof paths }>()
</script>

<template>
  <svg width="20" height="20" viewBox="0 0 24 24" aria-hidden="true" fill="none"
    stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round">
    <path :d="paths[name]" />
  </svg>
</template>
