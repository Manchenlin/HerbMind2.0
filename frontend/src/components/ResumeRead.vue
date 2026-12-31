<template>
  <RouterLink v-if="item" class="resume" :to="to">
    <span class="resume-tag">继续</span>
    <span class="resume-text">
      <b>{{ item.bookName }}</b>
      <span>{{ where }}</span>
    </span>
    <span class="resume-go">接着读 →</span>
  </RouterLink>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import type { BookProgress } from '@/api/v3/app'

/**
 * 续读条（FR-211）：书库首屏与主页共用同一份数据、同一副长相。
 * 只在真的读过时出现；点击直接落到该书上次那一章那一段。
 */
const props = defineProps<{ item: BookProgress | null }>()

const to = computed(() => {
  const p = props.item
  return p ? `/v3/read/${p.bookId}?chapterId=${p.chapterId}&unitId=${p.unitId}` : '/v3'
})

const where = computed(() => {
  const p = props.item
  if (!p) return ''
  return [p.chapterName, p.clauseNo ? `第 ${p.clauseNo} 条` : ''].filter(Boolean).join(' · ')
})
</script>

<style scoped>
.resume {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 14px 20px;
  border-radius: 14px;
  background: #fff;
  border: 1px solid #dcebff;
  box-shadow: 0 6px 18px rgba(47, 123, 255, 0.07);
  transition: transform 0.18s var(--ease), box-shadow 0.18s var(--ease);
  text-decoration: none;
}
.resume:hover {
  transform: translateY(-2px);
  box-shadow: 0 14px 28px rgba(47, 123, 255, 0.14);
  border-color: #c3ddff;
}
.resume-tag {
  flex: none;
  padding: 3px 10px;
  border-radius: 999px;
  background: #eaf1ff;
  color: #1e56c8;
  font-size: 12px;
  font-weight: 600;
  letter-spacing: 1px;
}
.resume-text {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}
.resume-text b {
  font-size: 15px;
  font-weight: 700;
  color: #17418f;
  letter-spacing: 0.5px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.resume-text span {
  font-size: 12.5px;
  color: #8aa3c4;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.resume-go {
  margin-left: auto;
  flex: none;
  font-size: 13px;
  font-weight: 600;
  color: #2f6bff;
}
</style>
