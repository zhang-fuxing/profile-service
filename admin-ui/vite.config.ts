import { defineConfig } from 'vite';
import vue from '@vitejs/plugin-vue';
import { fileURLToPath, URL } from 'node:url';

/**
 * 两种产物：
 *  - `npm run build:jar`        产物直接写进 src/main/resources/static/gateway/spa，随 jar 发布
 *  - `npm run build:standalone` 产物写进 admin-ui/dist，交给 nginx 等静态服务器
 *
 * base 用相对路径 `./`：jar 内嵌时 admin-path 可以改（例如 /admin），
 * 相对引用能自动跟着 /admin/ui/ 走，不必在构建期写死。
 * 配合 hash 路由（#/config），任意部署路径刷新都不会 404，也不需要后端做 history fallback。
 */
export default defineConfig(({ mode }) => ({
  plugins: [vue()],
  base: './',
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url))
    }
  },
  build: {
    outDir: mode === 'jar' ? '../src/main/resources/static/gateway/spa' : 'dist',
    emptyOutDir: true,
    chunkSizeWarningLimit: 900
  },
  server: {
    port: 5173,
    // 本地开发直连后端，避免跨域；后端默认 3000 端口
    proxy: {
      '/__gateway': {
        target: 'http://127.0.0.1:3000',
        changeOrigin: true
      }
    }
  }
}));
