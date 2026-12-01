<template>
  <div class="me-wrap">
    <section class="me-hero">
      <div class="me-id">
        <div class="avatar">{{ initial }}</div>
        <div class="me-hero-copy">
          <h1 class="serif">{{ nickname }}</h1>
          <p class="muted">{{ loggedIn ? '继续你的中医经典学习' : '登录后可同步你的学习记录' }}</p>
        </div>
      </div>
      <div class="me-actions">
        <RouterLink v-if="!loggedIn" class="btn primary" to="/login">登录 / 注册</RouterLink>
        <template v-else>
          <RouterLink class="btn ghost" to="/me/profile">学习档案</RouterLink>
          <button class="btn ghost" type="button" @click="logout">退出登录</button>
        </template>
      </div>
    </section>

    <div class="section-title">
      <span class="bar"></span>
      <h2>我的学习</h2>
      <p>从这些入口继续</p>
    </div>

    <section class="entry-grid">
      <RouterLink v-for="e in entries" :key="e.to" class="entry-card" :to="e.to">
        <span class="entry-ic" :class="e.tone">
          <svg viewBox="0 0 24 24" aria-hidden="true">
            <path v-for="(p, i) in e.paths" :key="i" :d="p" />
          </svg>
        </span>
        <div class="entry-body">
          <b>{{ e.name }}</b>
          <span class="muted">{{ e.desc }}</span>
        </div>
        <span class="entry-arrow">→</span>
      </RouterLink>
    </section>

    <p class="tip">学习记录保存在服务端，登录后可跨设备查看。</p>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { toast } from '@/utils/toast'
import { me, type UserDto } from '@/api/user'

const router = useRouter()
const user = ref<UserDto | null>(null)
const loggedIn = computed(() => !!user.value)
const nickname = computed(() => user.value?.nickname || user.value?.username || '学习者')
const initial = computed(() => nickname.value.slice(0, 1))

/**
 * 入口清单：图标沿用首页门户那套渐变块 + 白色线性图标，
 * 只留「去哪、能做什么」，不摆 0 条 0 题这类空数字。
 */
const entries = [
  {
    name: '学习档案',
    desc: '练习记录、掌握度与成长轨迹',
    to: '/me/profile',
    tone: 'ic-blue',
    paths: ['M4 19V5', 'M4 19h16', 'M8 15v-4', 'M12.5 15V7', 'M17 15v-6']
  },
  {
    name: '收藏夹',
    desc: '收藏的方剂、条文与医案',
    to: '/me/favorites',
    tone: 'ic-amber',
    paths: ['M12 4.5 14.4 9.6 20 10.4l-4 3.9 1 5.6-5-2.7-5 2.7 1-5.6-4-3.9 5.6-.8L12 4.5Z']
  },
  {
    name: '我的笔记',
    desc: '读书随手记与批注',
    to: '/me/notes',
    tone: 'ic-teal',
    paths: ['M4 20h16', 'M15.5 4.5 19.5 8.5 9 19H5v-4L15.5 4.5Z', 'M13.5 6.5 17.5 10.5']
  },
  {
    name: '错题本',
    desc: '答错的题，回头再练一遍',
    to: '/me/wrong',
    tone: 'ic-rose',
    paths: ['M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18Z', 'm9 9 6 6', 'm15 9-6 6']
  },
  {
    name: '我的方证库',
    desc: '按方看掌握度与关联医案',
    to: '/me/collection',
    tone: 'ic-indigo',
    paths: ['M4 6.5h16v13H4v-13Z', 'M4 6.5 6.5 3h11L20 6.5', 'M9.5 12h5', 'M12 9.5v5']
  },
  {
    name: '学习路径',
    desc: '下一步练什么，按图谱推进',
    to: '/me/path',
    tone: 'ic-orange',
    paths: ['M6 19a2 2 0 1 0 0-4 2 2 0 0 0 0 4Z', 'M18 9a2 2 0 1 0 0-4 2 2 0 0 0 0 4Z', 'M16 7H9a3 3 0 0 0 0 6h6a3 3 0 0 1 0 6H8']
  },
  {
    name: '讨论区',
    desc: '方证辨疑，与人切磋',
    to: '/discuss',
    tone: 'ic-purple',
    paths: ['M4 5h16v11H9l-5 4V5Z', 'M8 9h8', 'M8 12.5h5']
  }
]

async function loadUser() {
  if (!localStorage.getItem('token')) {
    user.value = null
    return
  }
  try {
    user.value = await me()
  } catch {
    user.value = null
  }
}

function logout() {
  localStorage.removeItem('token')
  user.value = null
  toast('已退出登录')
  router.push('/')
}

onMounted(loadUser)
</script>

<style scoped>
.me-wrap {
  max-width: 1040px;
  margin: 0 auto;
  padding: 6px 0 60px;
}

.me-hero {
  display: flex;
  align-items: center;
  gap: 18px;
  padding: 28px 30px;
  border-radius: 24px;
  background: rgba(255, 255, 255, 0.72);
  border: 1px solid rgba(255, 255, 255, 0.9);
  box-shadow: 0 16px 40px rgba(10, 110, 220, 0.14), inset 0 1px 0 rgba(255, 255, 255, 0.95);
  flex-wrap: wrap;
}

/* 头像 + 昵称一组，按钮单独一组：窄屏时按钮整体换到下一行，昵称才不会被压成竖排 */
.me-id {
  display: flex;
  align-items: center;
  gap: 18px;
  flex: 1;
  min-width: 0;
}

.me-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  flex: none;
}

.avatar {
  width: 70px;
  height: 70px;
  border-radius: 22px;
  flex: none;
  display: grid;
  place-items: center;
  font-size: 30px;
  font-weight: 700;
  color: #fff;
  background: linear-gradient(135deg, #4fa8ff, #0a6fe8);
  box-shadow: 0 12px 26px rgba(10, 110, 220, 0.3);
}

.me-hero-copy {
  flex: 1;
  min-width: 0;
}
.me-hero-copy h1 {
  margin: 0 0 6px;
  font-size: 24px;
  color: var(--primary-deep);
}
.me-hero-copy p {
  margin: 0;
  font-size: 14px;
}

.section-title {
  display: flex;
  align-items: center;
  gap: 12px;
  margin: 34px 4px 18px;
  flex-wrap: wrap;
}
.section-title .bar {
  width: 5px;
  height: 24px;
  border-radius: 3px;
  background: linear-gradient(180deg, #3aa0ff, #0a6fe8);
}
.section-title h2 {
  margin: 0;
  font-size: 21px;
  color: var(--primary-deep);
  letter-spacing: 1px;
}
.section-title p {
  margin: 0;
  color: var(--text-3);
  font-size: 14px;
}

.entry-grid {
  display: grid;
  grid-template-columns: repeat(2, 1fr);
  gap: 14px;
}

.entry-card {
  display: flex;
  align-items: center;
  gap: 16px;
  padding: 18px 20px;
  border-radius: 18px;
  text-decoration: none;
  background: rgba(255, 255, 255, 0.72);
  border: 1px solid rgba(255, 255, 255, 0.9);
  box-shadow: 0 10px 26px rgba(10, 110, 220, 0.1);
  transition: transform 0.18s var(--ease), box-shadow 0.18s var(--ease);
}
.entry-card:hover {
  transform: translateY(-3px);
  box-shadow: 0 18px 38px rgba(10, 110, 220, 0.18);
}

.entry-ic {
  width: 50px;
  height: 50px;
  border-radius: 15px;
  flex: none;
  display: grid;
  place-items: center;
  box-shadow: 0 8px 18px rgba(10, 110, 220, 0.22), inset 0 1px 0 rgba(255, 255, 255, 0.45);
}
.entry-ic svg {
  width: 26px;
  height: 26px;
  fill: none;
  stroke: #fff;
  stroke-width: 1.8;
  stroke-linecap: round;
  stroke-linejoin: round;
}

.ic-blue {
  background: linear-gradient(135deg, #4fa8ff, #0a6fe8);
}
.ic-amber {
  background: linear-gradient(135deg, #ffc65c, #f09500);
}
.ic-teal {
  background: linear-gradient(135deg, #4ed6c1, #0e9c8a);
}
.ic-rose {
  background: linear-gradient(135deg, #ff8095, #d93a5c);
}
.ic-indigo {
  background: linear-gradient(135deg, #7f8bff, #4a52d6);
}
.ic-orange {
  background: linear-gradient(135deg, #ffb340, #ff7a00);
}
.ic-purple {
  background: linear-gradient(135deg, #a97bff, #7a45e0);
}

.entry-body {
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
}
.entry-body b {
  font-size: 15.5px;
  color: var(--text);
}
.entry-body .muted {
  font-size: 13px;
}
.entry-arrow {
  font-size: 18px;
  color: var(--primary);
  opacity: 0.55;
}

.tip {
  margin-top: 22px;
  font-size: 13px;
  color: var(--text-3);
  text-align: center;
}

@media (max-width: 760px) {
  .entry-grid {
    grid-template-columns: 1fr;
  }
}

@media (max-width: 620px) {
  .me-hero {
    padding: 18px;
    gap: 14px;
  }
  .me-id {
    flex: 1 1 100%;
    gap: 12px;
  }
  .me-actions {
    width: 100%;
    justify-content: flex-end;
  }
  .avatar {
    width: 56px;
    height: 56px;
    font-size: 24px;
    border-radius: 18px;
  }
  .me-hero-copy h1 {
    font-size: 20px;
  }
  .entry-card {
    padding: 15px 16px;
    gap: 13px;
  }
  .entry-ic {
    width: 44px;
    height: 44px;
    border-radius: 13px;
  }
  .entry-ic svg {
    width: 22px;
    height: 22px;
  }
}
</style>
