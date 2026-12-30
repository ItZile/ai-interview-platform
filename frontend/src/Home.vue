<script setup lang="ts">
import { ref } from 'vue'
import { useInterview } from './store'
const s = useInterview()
const input = ref<HTMLInputElement>()
const drag = ref(false)
const names = {
  role: '目标岗位',
  level: '面试难度',
  focus: '面试类型',
  count: '题目数量',
  timer: '计时提醒',
}
const choicesByField = {
  role: ['Java 后端', '前端', '测试开发'],
  level: ['实习', '校招', '初级', '中级'],
  focus: ['综合面试', '项目深挖', '基础八股'],
  count: ['3', '5', '10'],
  timer: ['不限时', '10 分钟', '20 分钟', '30 分钟'],
}

function select(files?: FileList | null) {
  drag.value = false
  if (s.busy) return
  const f = files?.[0]
  s.file = null
  s.analysis = null
  s.message = ''
  if (files && files.length > 1) s.message = '每次请选择一份 PDF 简历。'
  else if (f && !/\.pdf$/i.test(f.name)) s.message = '请选择 PDF 格式的简历。'
  else if (f && (!f.size || f.size > 1048576)) s.message = '请选择非空且不超过 1 MB 的 PDF。'
  else s.file = f ?? null
  if (input.value) input.value.value = ''
}
</script>
<template>
  <div id="start">
    <section class="banner">
      <div class="intro">
        <div class="eyebrow">
          <svg><use href="#i-spark" /></svg> AI INTERVIEW
        </div>
        <h1>开启你的<span>模拟面试</span></h1>
        <p>根据简历生成专属面试题，逐题练习，获取实时评分与建议。</p>
      </div>
      <img src="/assets/interviewer.svg" class="mascot" alt="" />
    </section>
    <div class="start-grid" :class="{ configured: s.custom }">
      <section class="panel import">
        <div class="inline">
          <h2>
            <svg><use href="#i-doc" /></svg>导入简历
          </h2>
          <button
            id="custom"
            class="link"
            :disabled="s.busy"
            :aria-expanded="s.custom"
            @click="s.custom = !s.custom"
          >
            {{ s.custom ? '恢复默认' : '面试设置' }} <svg><use href="#i-edit" /></svg>
          </button>
        </div>
        <div class="options" v-if="s.custom">
          <label v-for="(choices, field) in choicesByField" :key="field"
            >{{ names[field] }}
            <select v-model="s.plan[field]" :id="field" :disabled="s.busy">
              <option v-for="item in choices" :key="item">{{ item }}</option>
            </select>
          </label>
          <button
            id="analyze"
            class="link"
            :disabled="s.busy || !s.mode || (!s.file && s.mode !== 'MOCK')"
            @click="s.upload(!s.file, true)"
          >
            预览{{ s.file ? '' : '示例' }}简历分析
          </button>
        </div>
        <div class="advice" v-if="s.custom && s.analysis" id="analysis">
          <h3>识别到的技术栈</h3>
          <p>{{ s.analysis.skills.join(' · ') || '暂无匹配关键词' }}</p>
          <p>项目相关原文</p>
          <p v-for="line in s.analysis.projects" :key="line">{{ line }}</p>
          <p v-if="!s.analysis.projects.length">未识别到项目描述</p>
          <p>建议准备 {{ s.analysis.topics.join('、') || '项目背景与技术选型' }}</p>
          <small>本地关键词匹配，仅供参考，不会调用模型。</small>
        </div>
        <input
          type="file"
          ref="input"
          id="resumeFile"
          @change="select(input?.files)"
          accept=".pdf,application/pdf"
          hidden
        />
        <div
          class="drop"
          id="dropZone"
          :class="{ drag, chosen: s.file }"
          @dragover.prevent="drag = true"
          @dragleave="drag = false"
          @drop.prevent="select($event.dataTransfer?.files)"
        >
          <button type="button" id="pickFile" :disabled="s.busy" @click="input?.click()">
            <img src="/assets/upload.svg" width="86" height="72" alt="" />
            <strong id="fileLabel"
              ><template v-if="s.file">{{ s.file.name }}</template
              ><template v-else><span>点击上传</span> 或将简历拖拽到此处</template></strong
            >
            <small id="fileMeta">{{
              s.file
                ? Math.ceil(s.file.size / 1024) + ' KB · 点击重新选择'
                : '支持 PDF 格式，文件大小不超过 1 MB'
            }}</small>
          </button>
          <button
            class="icon"
            id="removeFile"
            aria-label="移除简历"
            v-if="s.file"
            :disabled="s.busy"
            @click="select()"
          >
            <svg><use href="#i-x" /></svg>
          </button>
        </div>
        <div class="actions">
          <button
            class="primary"
            id="uploadButton"
            :disabled="s.busy || !s.mode"
            @click="s.file ? s.upload(false) : input?.click()"
          >
            <svg><use href="#i-spark" /></svg><span>上传并出题</span>
          </button>
          <button
            class="secondary"
            id="sampleButton"
            v-if="s.mode === 'MOCK'"
            :disabled="s.busy"
            @click="s.upload(true)"
          >
            <svg><use href="#i-doc" /></svg>使用示例简历
          </button>
        </div>
        <p class="hint" id="modeInfo">
          <svg><use href="#i-shield" /></svg><span>{{ s.modeHint }}</span>
        </p>
        <p id="uploadStatus" class="status" role="status" :class="{ working: s.busy }">
          {{ s.message }}
        </p>
      </section>
      <aside class="panel flow">
        <h2>
          <svg><use href="#i-map" /></svg>练习流程
        </h2>
        <ol>
          <li>
            <div class="tile">
              <svg><use href="#i-doc" /></svg>
            </div>
            <div>
              <h3>上传简历</h3>
              <p>提取简历中的技能与项目经历</p>
            </div>
          </li>
          <li>
            <div class="tile">
              <svg><use href="#i-chat" /></svg>
            </div>
            <div>
              <h3>逐题作答</h3>
              <p>选择题目，结合项目经验回答</p>
            </div>
          </li>
          <li>
            <div class="tile">
              <svg><use href="#i-chart" /></svg>
            </div>
            <div>
              <h3>查看评分</h3>
              <p>从技术、表达、逻辑三方面复盘</p>
            </div>
          </li>
        </ol>
      </aside>
    </div>
  </div>
</template>
<style scoped>
.configured {
  align-items: start;
}
.configured .flow ol {
  min-height: 294px;
}
#analysis {
  margin: 14px 0 18px;
  padding: 18px;
  border-left: 3px solid #90adff;
}
.options {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
  background: var(--wash);
  border-radius: 12px;
  padding: 16px;
  margin-top: 16px;
}
label {
  margin: 0;
  font-size: 13px;
}
select {
  display: block;
  width: 100%;
  font: inherit;
  background: white;
  border: 1px solid var(--line);
  padding: 9px;
  color: var(--ink);
  border-radius: 7px;
  margin-top: 6px;
}
.options button {
  align-self: end;
  min-height: 40px;
}
@media (max-width: 560px) {
  .options {
    grid-template-columns: 1fr 1fr;
  }
}
</style>
