import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

/**
 * Vite 前端构建与本地开发代理配置：
 * 将 /api 接口（含 SSE 长连接）与 /files 静态媒体资源代理至后端 Spring Boot 8080 端口。
 */
export default defineConfig({
  plugins: [vue()],
  server: {
    port: 5173,
    proxy: {
      '/api': {
        target: 'http://localhost:8080',
        changeOrigin: true
      },
      '/files': {
        target: 'http://localhost:8080',
        changeOrigin: true
      }
    }
  }
})
