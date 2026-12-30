<script setup lang="ts">
import { computed, nextTick, ref, watch, onBeforeUnmount } from 'vue'
import { useRouter } from 'vue-router'
import { useInterview } from './store'
import ScoreCard from './ScoreCard.vue'
import Home from './Home.vue'
import FollowUp from './FollowUp.vue'
const s = useInterview()
const router = useRouter()
const now = ref(Date.now())
const interval = setInterval(() => {
  now.value = Date.now()
}, 1000)
onBeforeUnmount(() => clearInterval(interval))
const remaining = computed(() =>
  Math.max(0, s.limit - Math.max(0, Math.floor((now.value - s.started) / 1000))),
)
const answer = ref<HTMLTextAreaElement>(),
  result = ref<HTMLElement>()
const score = computed(() => s.preview ?? (s.item?.error ? null : s.saved[s.current]?.score))
watch(
  () => s.busy,
  async (busy) => {
    if (!busy && score.value) {
      await nextTick()
      result.value?.scrollIntoView({ block: 'nearest' })
    }
  },
)
function next() {
  if (s.done === s.items.length) return router.push('/report')
  for (let offset = 1; offset <= s.items.length; offset++) {
    const index = (s.current + offset) % s.items.length
    if (!s.saved[index]) {
      s.current = index
      break
    }
  }
  window.scrollTo(0, 0)
}
function shortcut(event: KeyboardEvent) {
  if ((event.ctrlKey || event.metaKey) && !event.isComposing) {
    event.preventDefault()
    s.submit()
  }
}
</script>
<template>
  <Home v-if="!s.session" />
  <div id="workspace" v-else>
    <div class="page-head">
      <h1>模拟面试</h1>
      <span class="sub" v-if="s.limit">{{
        remaining
          ? '剩余 ' + Math.floor(remaining / 60) + ':' + String(remaining % 60).padStart(2, '0')
          : '时间到，可继续作答'
      }}</span>
      <button id="restart" class="secondary" :disabled="s.busy" @click="s.confirm = 'reset'">
        更换简历
      </button>
    </div>
    <div class="work-grid">
      <aside class="panel questions">
        <div class="inline">
          <h2>本轮题目</h2>
          <span id="progress">{{ s.done }} / {{ s.items.length }} 已完成</span>
        </div>
        <div class="track"><div :style="{ width: (100 * s.done) / s.items.length + '%' }"></div></div>
        <div id="questionList" aria-label="选择面试题">
          <button
            v-for="(q, i) in s.items"
            :key="i"
            :class="{ complete: s.saved[i] }"
            :disabled="s.busy"
            :aria-current="i === s.current ? 'true' : undefined"
            @click="s.current = i"
            :aria-label="'第' + (i + 1) + '题 ' + q.question"
          >
            <b>{{ String(i + 1).padStart(2, '0') }}{{ s.saved[i] ? ' ✓' : '' }}</b
            ><span>{{ q.question }}</span>
          </button>
        </div>
        <p class="hint">
          <svg><use href="#i-doc" /></svg><span id="activeFile">{{ s.fileName }}</span>
        </p>
      </aside>
      <div class="responses">
        <section class="panel editor">
          <p class="eyebrow" id="number">第 {{ s.current + 1 }} 题 / 共 {{ s.items.length }} 题</p>
          <h2 id="questionText">{{ s.item.question }}</h2>
          <label for="userAnswer">你的回答</label>
          <textarea
            ref="answer"
            id="userAnswer"
            maxlength="16000"
            v-model="s.item.answer"
            :disabled="s.busy"
            @input="s.item.error = ''"
            @keydown.enter="shortcut"
            rows="6"
            placeholder="可以从项目背景、技术选择、实施过程和验证结果展开…"
          ></textarea>
          <div class="inline">
            <span id="count">{{ Array.from(s.item.answer).length }} 字</span>
            <button
              class="primary"
              id="submitButton"
              :disabled="s.busy || !s.item.answer.trim()"
              @click="s.submit()"
            >
              <svg><use href="#i-spark" /></svg><span>提交答案并评分</span>
            </button>
          </div>
          <p role="status" class="status" id="answerStatus">{{ s.item.error }}</p>
        </section>
        <section v-if="score" class="panel result" id="resultSection" ref="result">
          <div class="inline">
            <h2>
              <svg><use href="#i-chart" /></svg>评分与建议
            </h2>
            <span id="scoreState" role="status" :class="{ saved: !s.preview, working: s.preview }">{{
              s.preview ? '评分中…' : '评分已保存'
            }}</span>
          </div>
          <ScoreCard :score="score" />
          <div class="inline" id="resultActions" v-if="!s.preview">
            <button class="link" id="revise" @click="answer?.focus()">
              <svg><use href="#i-edit" /></svg>修改回答
            </button>
            <button class="primary" id="next" @click="next">
              {{ s.done === s.items.length ? '查看面试报告' : '下一题'
              }}<svg><use href="#i-right" /></svg>
            </button>
          </div>
        </section>
        <FollowUp
          v-if="s.saved[s.current] && score && !s.preview"
          :key="s.saved[s.current]!.date"
          :entry="s.saved[s.current]!"
        />
      </div>
    </div>
  </div>
</template>
