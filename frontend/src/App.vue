<script setup lang="ts">
import { ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { useInterview, message } from './store'
const s = useInterview()
const router = useRouter()
const guide = ref<HTMLDialogElement>()
const loginBox = ref<HTMLDialogElement>()
const confirmBox = ref<HTMLDialogElement>()
const password = ref(''),
  token = ref(''),
  error = ref(''),
  waiting = ref(false)
const manual = ref<HTMLDetailsElement>()
let controller: AbortController | undefined
s.loadMode()
watch(
  () => s.pending,
  (action) => {
    if (action) {
      error.value = ''
      loginBox.value?.showModal()
    }
  },
)
watch(
  () => s.confirm,
  (ask) => {
    if (ask) confirmBox.value?.showModal()
  },
)
function closeLogin() {
  controller?.abort()
  s.pending = null
  token.value = password.value = ''
  if (manual.value) manual.value.open = false
}
async function login(byToken: boolean) {
  if (waiting.value) return
  waiting.value = true
  error.value = ''
  controller = new AbortController()
  const signal = controller.signal
  try {
    let key = token.value.trim().replace(/^Bearer\s+/i, '')
    if (byToken) {
      const r = await fetch('/hello', {
        signal,
        headers: { Authorization: 'Bearer ' + key },
        cache: 'no-store',
      })
      if (!key || !r.ok || r.headers.get('content-type')?.includes('application/json'))
        throw Error('Token 无效或已过期。')
    } else {
      const body = new URLSearchParams({ username: 'admin', password: password.value })
      const r = await fetch('/user/login', { method: 'POST', body, signal })
      key = (await r.text()).split('Token:')[1]?.trim()
      if (!r.ok || !key) throw Error('登录失败，请检查演示账号密码。')
    }
    if (signal.aborted) return
    s.token = key
    loginBox.value?.close()
    s.pending?.()
  } catch (e) {
    error.value = message(e)
  } finally {
    waiting.value = false
    password.value = token.value = ''
  }
}
function confirm() {
  if (confirmBox.value?.returnValue === 'ok') {
    s.reset(s.confirm === 'logout')
    router.push('/')
  }
  s.confirm = ''
  if (confirmBox.value) confirmBox.value.returnValue = ''
}
</script>
<template>
  <header class="topbar">
    <div class="wrap top">
      <RouterLink class="brand" to="/"
        ><img src="/assets/logo.svg" alt="" width="37" height="37" />智能面试平台</RouterLink
      >
      <nav aria-label="主导航">
        <RouterLink to="/" id="practiceNav"
          ><svg><use href="#i-chat" /></svg>模拟面试</RouterLink
        >
        <RouterLink to="/history" id="historyNav"
          ><svg><use href="#i-history" /></svg>练习记录</RouterLink
        >
        <RouterLink v-if="s.done" to="/report" id="reportNav"
          ><svg><use href="#i-chart" /></svg>面试报告</RouterLink
        >
      </nav>
      <div class="tools">
        <button class="link" id="guideButton" aria-label="使用指南" @click="guide?.showModal()">
          <svg><use href="#i-help" /></svg><span>使用指南</span>
        </button>
        <span id="modeBadge" role="status" :class="{ mock: s.mode === 'MOCK' }">{{
          s.mode === 'MOCK' ? '本地模拟' : s.mode ? '真实模型' : s.offline ? '模式未知' : '连接中'
        }}</span>
        <button
          id="account"
          class="account"
          :class="{ logged: s.token }"
          :disabled="s.busy"
          :title="s.token ? '退出登录' : '登录'"
          @click="s.token ? (s.confirm = 'logout') : s.authorize(() => {})"
        >
          <svg><use href="#i-user" /></svg><span id="accountName">{{ s.token ? 'admin' : '登录' }}</span>
        </button>
      </div>
    </div>
  </header>
  <main class="wrap">
    <div v-if="s.offline" class="notice" role="alert">
      无法确认模型模式，暂时不能提交。<button class="link" @click="s.loadMode()">重新连接</button>
    </div>
    <RouterView />
  </main>
  <dialog ref="loginBox" id="loginDialog" aria-labelledby="loginTitle" @close="closeLogin">
    <button class="icon close" aria-label="关闭" @click="loginBox?.close()">
      <svg><use href="#i-x" /></svg>
    </button>
    <h2 id="loginTitle">登录面试平台</h2>
    <form @submit.prevent="login(false)">
      <label for="password">演示账号 · admin</label>
      <input
        type="password"
        id="password"
        v-model="password"
        placeholder="输入演示账号密码"
        autocomplete="current-password"
        :disabled="waiting"
        required
      />
      <p class="sub">
        {{
          s.mode === 'MOCK'
            ? '使用 Compose 启动时，密码见 .env.mock 中的 DEMO_LOGIN_PASSWORD。'
            : '请输入服务启动时配置的 DEMO_LOGIN_PASSWORD。'
        }}
      </p>
      <button id="loginButton" class="primary" :disabled="waiting">登录</button>
    </form>
    <details ref="manual">
      <summary>使用已有 Token 登录</summary>
      <form @submit.prevent="login(true)">
        <input
          type="password"
          id="tokenInput"
          v-model="token"
          aria-label="JWT Token"
          placeholder="粘贴 JWT，无需 Bearer 前缀"
          autocomplete="off"
          required
        />
        <button class="secondary" :disabled="waiting">验证并登录</button>
      </form>
    </details>
    <p class="status" id="loginStatus" role="status">{{ waiting ? '正在验证…' : error }}</p>
  </dialog>
  <dialog ref="guide" id="guideDialog" aria-labelledby="guideTitle">
    <button class="icon close" aria-label="关闭" @click="guide?.close()">
      <svg><use href="#i-x" /></svg>
    </button>
    <h2 id="guideTitle">使用指南</h2>
    <RouterLink id="monitor" to="/monitor" class="link" @click="guide?.close()"
      >查看服务监控与请求合并指标 <svg><use href="#i-right" /></svg
    ></RouterLink>
    <h3>如何开始练习？</h3>
    <p>登录后上传可提取文字的 PDF。{{ s.modeHint }}</p>
    <h3>如何切换题目？</h3>
    <p>点击题目列表逐题作答，切换时保留各题草稿。按 Ctrl / ⌘ + Enter 提交当前回答。</p>
    <h3>如何查看结果？</h3>
    <p>
      评分过程中会显示分片预览，看到「评分已保存」后再查看完整建议。可修改回答重新提交，或在练习记录中回顾已保存的答案。
    </p>
    <button class="primary close" @click="guide?.close()">知道了</button>
  </dialog>
  <dialog ref="confirmBox" aria-labelledby="confirmTitle" @close="confirm">
    <h2 id="confirmTitle">{{ s.confirm === 'logout' ? '退出登录？' : '更换简历？' }}</h2>
    <p>
      当前题目和草稿将清空。{{
        s.confirm === 'logout' ? '本页练习记录也会清空。' : '已评分的回答可在练习记录中查看。'
      }}
    </p>
    <form method="dialog" class="actions">
      <button class="secondary" value="cancel" autofocus>取消</button
      ><button class="primary" id="confirmAction" value="ok">确认</button>
    </form>
  </dialog>
</template>
