<script setup lang="ts">
import { useInterview } from './store'
import ScoreCard from './ScoreCard.vue'
import { defineAsyncComponent } from 'vue'
import { useRoute } from 'vue-router'
const route = useRoute()
const Archive = defineAsyncComponent(() => import('./Archive.vue'))
const s = useInterview()
</script>
<template>
  <section id="history">
    <div class="page-head">
      <h1>练习记录</h1>
      <RouterLink to="/" class="secondary">返回练习</RouterLink>
    </div>
    <div class="tabs">
      <RouterLink to="/history" :class="{ active: !route.query.saved }">本页练习</RouterLink>
      <RouterLink id="archives" to="/history?saved=1" :class="{ active: route.query.saved }"
        >历史报告</RouterLink
      >
    </div>
    <div class="archives" v-if="route.query.saved">
      <Archive v-if="s.token" />
      <button v-else class="secondary" @click="s.authorize(() => {})">登录查看历史报告</button>
    </div>
    <template v-else>
      <p class="sub">刷新页面或退出登录后，本页记录会清空。可在面试报告中主动保存。</p>
      <div id="historyList">
        <div v-if="!s.history.length" class="panel empty">
          <svg><use href="#i-history" /></svg>
          <h3>暂无练习记录</h3>
          <p class="sub">完成评分后，回答和建议会显示在这里。</p>
          <RouterLink class="primary" to="/">去练习</RouterLink>
        </div>
        <details v-for="(entry, i) in s.history" :key="entry.date" class="panel" :open="i === 0">
          <summary>
            {{ entry.question
            }}<small>{{
              new Date(entry.date).toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit' })
            }}</small>
          </summary>
          <p class="history-answer">{{ entry.answer }}</p>
          <ScoreCard :score="entry.score" />
        </details>
      </div>
    </template>
  </section>
</template>
<style scoped>
.tabs {
  display: flex;
  gap: 22px;
  margin: 20px 0 12px;
  font-weight: 600;
}
.archives {
  display: grid;
  gap: 16px;
}
</style>
