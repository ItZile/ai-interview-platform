import { createApp } from 'vue'
import { createPinia } from 'pinia'
import { createRouter, createWebHashHistory } from 'vue-router'
import App from './App.vue'
import Practice from './Practice.vue'
import './interview.css'

const router = createRouter({
  history: createWebHashHistory(),
  routes: [
    { path: '/monitor', component: () => import('./Monitor.vue'), meta: { title: '服务监控' } },
    { path: '/review', component: () => import('./Report.vue'), meta: { title: '历史报告' } },
    { path: '/report', component: () => import('./Report.vue'), meta: { title: '面试报告' } },
    { path: '/', component: Practice, meta: { title: '模拟面试' } },
    { path: '/history', component: () => import('./History.vue'), meta: { title: '练习记录' } },
    { path: '/:pathMatch(.*)*', redirect: '/' },
  ],
  scrollBehavior: () => ({ top: 0 }),
})
router.afterEach((to) => {
  document.title = to.meta.title + ' · 智能面试平台'
})
createApp(App).use(createPinia()).use(router).mount('#app')
