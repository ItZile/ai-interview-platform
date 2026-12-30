<script setup lang="ts">
import { ref, onBeforeUnmount } from 'vue'
import { message, useInterview, type Entry } from './store'
import { readFollowUp } from './stream'
const props = defineProps<{ entry: Entry }>()
const s = useInterview()
const draft = ref(''),
  partial = ref(''),
  error = ref(''),
  busy = ref(false)
let controller: AbortController | undefined
function follow() {
  if (busy.value) return
  s.authorize(async () => {
    const entry = props.entry
    const user = entry.turns?.length ? draft.value.trim() : '请根据我的回答继续追问。'
    if (!user) return
    error.value = partial.value = ''
    busy.value = true
    controller = new AbortController()
    try {
      const body = new URLSearchParams({
        sessionId: entry.session,
        question: entry.question,
        answer: entry.answer,
        message: user,
      })
      const r = await s.request('/ai/follow-up', { method: 'POST', body, signal: controller.signal })
      if (!r.body || !r.headers.get('content-type')?.includes('text/event-stream'))
        throw Error('未能开启追问。')
      const reply = await readFollowUp(r.body, (text) => {
        partial.value = text
      })
      entry.turns ??= []
      entry.turns.push({ user, reply })
      draft.value = ''
    } catch (e) {
      error.value = controller.signal.aborted ? '已停止生成。' : message(e)
    } finally {
      busy.value = false
      partial.value = ''
    }
  })
}
onBeforeUnmount(() => controller?.abort())
</script>
<template>
  <section class="panel follow">
    <div class="inline">
      <h2>
        <svg><use href="#i-chat" /></svg>面试官追问
      </h2>
      <button v-if="busy" class="link" @click="controller?.abort()">停止生成</button>
      <button v-else-if="!entry.turns?.length" id="follow" class="secondary" @click="follow">
        继续追问
      </button>
    </div>
    <p class="sub">围绕这道题继续练习，追问不计入总分。切题或离开会停止生成。</p>
    <div v-for="(turn, i) in entry.turns" :key="i">
      <p v-if="i" class="bubble me">{{ turn.user }}</p>
      <p class="bubble reply">{{ turn.reply }}</p>
    </div>
    <p v-if="busy" class="bubble" role="status">{{ partial || '面试官正在思考…' }}</p>
    <p role="status" class="status">{{ error }}</p>
    <form v-if="entry.turns?.length" @submit.prevent="follow">
      <textarea
        v-model="draft"
        aria-label="回答追问"
        maxlength="4000"
        :disabled="busy"
        rows="3"
        placeholder="回答面试官的追问…"
      ></textarea>
      <button class="primary" :disabled="busy || !draft.trim()">发送回答</button>
    </form>
  </section>
</template>
<style scoped>
.bubble {
  margin-top: 14px;
  border-radius: 0 12px 12px;
  background: #f2f5fc;
  padding: 14px 18px;
  max-width: 92%;
  overflow-wrap: anywhere;
  white-space: pre-wrap;
}
.me {
  background: #e8eeff;
  color: #244398;
  margin-left: auto;
  border-radius: 12px 0 12px 12px;
}
form {
  margin-top: 18px;
}
.primary {
  margin: 10px 0 0 auto;
}
.secondary {
  font-size: 14px;
  padding: 8px 12px;
  min-height: 38px;
}
</style>
