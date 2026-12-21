import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

export default defineConfig({
  plugins: [vue()],
  server: {
    port: 5173,
    proxy: {
      // 保留浏览器访问的 Host，后端会校验写请求的 Origin。
      '/api': { target: 'http://localhost:8080', changeOrigin: false },
      '/actuator': 'http://localhost:8080',
    },
  },
})
