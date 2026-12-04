import { createRouter, createWebHashHistory } from 'vue-router';
import EndpointsView from './views/EndpointsView.vue';
import RequestsView from './views/RequestsView.vue';
import ConfigView from './views/ConfigView.vue';

/**
 * 用 hash 路由（#/config）而不是 history 路由，这是刻意的：
 * 产物可以放在任意路径下（jar 内嵌/nginx 子目录/自定义 admin-path），
 * 刷新页面都不需要后端做 history fallback，也不会因为相对 base 在多级路径下解析错。
 */
export const router = createRouter({
  history: createWebHashHistory(),
  routes: [
    { path: '/', redirect: '/endpoints' },
    { path: '/endpoints', component: EndpointsView, meta: { title: '接口概览' } },
    { path: '/requests', component: RequestsView, meta: { title: '请求记录' } },
    { path: '/config', component: ConfigView, meta: { title: '配置文件' } },
    { path: '/:pathMatch(.*)*', redirect: '/endpoints' }
  ]
});

router.afterEach((to) => {
  const title = (to.meta.title as string | undefined) || '管理控制台';
  document.title = `${title} · profile-service`;
});
