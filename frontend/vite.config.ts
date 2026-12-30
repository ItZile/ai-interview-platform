import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

export default defineConfig({
  plugins: [vue()],
  build: {
    rollupOptions: {
      output: {
        manualChunks: (id) => (id.includes('/node_modules/zrender/') ? 'chart-renderer' : undefined),
      },
    },
  },
  server: {
    proxy: { '^/(ai|user|interview|resume|demo|hello|actuator)(/|$)': 'http://127.0.0.1:18080' },
  },
})
