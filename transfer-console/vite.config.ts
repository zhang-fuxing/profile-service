import { defineConfig, type ProxyOptions } from 'vite';
import vue from '@vitejs/plugin-vue';
import Components from 'unplugin-vue-components/vite';
import { AntDesignVueResolver } from 'unplugin-vue-components/resolvers';
import { fileURLToPath, URL } from 'node:url';

/**
 * 前后端分离：浏览器只同源访问 Vite dev server，/api 由这里代理到后端。
 *
 * <p>不用「前端直连后端」那条路：后端没有开 CORS，
 * 直连会被浏览器拦掉；走代理同源，Cookie 票据也能自然带上。</p>
 *
 * <p>默认指向主应用（application.yml 里 server.port=3000），
 * 换端口或指向另一台机器用 VITE_API_TARGET 覆盖。</p>
 */
const target = process.env.VITE_API_TARGET || 'http://127.0.0.1:3000';

/**
 * dev server 与 preview 共用的代理。
 *
 * <p>preview 也要代理，否则「构建产物能不能跑」这件事验证不了——
 * 预览时前端同源访问 /api，后端才会认。</p>
 */
const apiProxy: Record<string, ProxyOptions> = {
    '/api': {
        target,
        changeOrigin: true,
        // 控制台打包后挂在 /transfer/ 下，接口在 /transfer/api；开发期同源访问 /api，
        // 这里补上前缀再转给后端，行为与生产保持一致。
        rewrite: (path) => `/transfer${path}`,
        // 后端的同源校验比的是 Origin 的 host 与请求的 Host（AuthFilter#isCrossSite）。
        // 代理只改 Host 不改 Origin 的话，后端会看到 Origin: localhost:5173 + Host: 127.0.0.1:3000，
        // 直接判成跨站（40303）。生产环境用 Nginx 反代时同样要 proxy_set_header Origin。
        configure: (proxy) => {
            proxy.on('proxyReq', (proxyReq, req) => {
                if (req.headers.origin) {
                    proxyReq.setHeader('origin', target);
                }
            });
        },
    },
};

export default defineConfig({
    /**
     * 产物挂在 /transfer/ 下（jar 内为 classpath:/console/）。
     * 用相对路径，这样改前缀（transfer.web.prefix）或加 context-path 都不会 404。
     */
    base: './',
    plugins: [
        /**
         * 关掉静态提升（hoistStatic）。
         *
         * <p>开着的时候，模板里「静态容器 + 唯一动态组件」这类结构会走 block 快路径，
         * 切页时 patchBlockChildren 会拿到一个 el 已被清空的旧 vnode，
         * 直接抛 "Cannot read properties of null"，表现为菜单和标题都变了、内容区却停在上一页。
         * 管理台页面渲染量很小，关掉这点优化换「切页一定生效」是划算的。</p>
         */
        vue({
            template: {
                compilerOptions: {
                    hoistStatic: false,
                },
            },
        }),
        /**
         * Ant Design Vue 按需引入：模板里写 <a-table> 就自动 import 对应组件，
         * 不用在每个 <script setup> 里堆一堆 import，包体也只包含用到的部分。
         *
         * <p>ant-design-vue 4.x 是 CSS-in-JS，样式运行时注入，
         * 所以 importStyle 必须是 false，否则 resolver 会去找不存在的 less 文件。</p>
         */
        Components({
            dts: 'src/components.d.ts',
            resolvers: [AntDesignVueResolver({ importStyle: false, resolveIcons: true })],
        }),
    ],
    resolve: {
        alias: {
            '@': fileURLToPath(new URL('./src', import.meta.url)),
        },
    },
    server: {
        port: 5173,
        strictPort: false,
        proxy: apiProxy,
    },
    preview: {
        port: 4173,
        strictPort: false,
        proxy: apiProxy,
    },
    build: {
        // 故意不放在 static/ 下：static/ 会被 Boot 无条件当静态资源暴露，
        // 控制台关闭时页面仍能打开。放到 console/ 后只由 TransferWebConfiguration 的
        // 资源映射对外提供，开关一关就彻底没有入口。
        outDir: '../src/main/resources/console',
        emptyOutDir: true,
        chunkSizeWarningLimit: 1200,
        rollupOptions: {
            output: {
                /**
                 * 组件库单独切一块。
                 *
                 * <p>antd 的体积占了大头，而它只在升级时变；和业务代码分开之后，
                 * 改一行业务代码用户只需要重下几百 KB，不是整个包。</p>
                 */
                manualChunks: {
                    antd: ['ant-design-vue', '@ant-design/icons-vue'],
                },
            },
        },
    },
});
