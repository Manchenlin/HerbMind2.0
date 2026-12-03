<template>

  <!-- 加载 / 错误 -->
  <div v-if="loading" class="card">
    <p class="muted">正在加载你的学习记录…</p>
  </div>

  <div v-else-if="error" class="card">
    <p class="muted" style="color:#A32D2D;margin-bottom:12px">{{ error }}</p>
    <button class="btn ghost sm" @click="load">重试</button>
  </div>

  <template v-else-if="dash">
    <!-- 个人横幅：与首页同一套渐变 + 印章水印 -->
    <section class="me-hero">
      <div class="me-hero-copy">
        <div class="me-kicker">HERBMIND · 本草心智</div>
        <div class="me-identity">
          <div class="me-avatar">{{ initial }}</div>
          <div>
            <h1>{{ nickname }}</h1>
            <p>{{ subtitle }}</p>
          </div>
        </div>
        <div class="me-actions">
          <RouterLink class="me-btn solid" to="/train">去练习台</RouterLink>
          <RouterLink class="me-btn ghost" to="/me/profile">学习档案 →</RouterLink>
          <!-- 退出登录：清掉本地 token 与选书状态。
               后端换库/重置后旧 token 里的 userId 在新库里不存在，
               会一路走到写接口触发外键报错；这里给一条自救出口。 -->
          <button class="me-btn ghost" type="button" @click="logout">退出登录</button>
        </div>
      </div>
      <div class="me-hero-art" aria-hidden="true">
        <span class="seal">本</span>
        <span class="seal-small">草</span>
      </div>
    </section>

    <!-- 快捷入口 -->
    <div class="sec-head">
      <span class="bar"></span>
      <h2>我的学习</h2>
      <p>收藏、笔记、错题与掌握度，都在这里</p>
    </div>

    <section class="sc-grid">
      <RouterLink v-for="s in entries" :key="s.to" class="sc-card" :to="s.to">
        <span class="sc-icon" :style="{ background: s.color }">
          <svg viewBox="0 0 24 24" aria-hidden="true">
            <path v-for="(d, i) in s.paths" :key="i" :d="d" />
          </svg>
        </span>
        <b>{{ s.name }}</b>
        <span class="sc-meta">{{ s.meta }}</span>
      </RouterLink>
    </section>

    <div class="me-body">
      <!-- 能力雷达 -->
      <section class="panel">
        <div class="panel-head">
          <h3>能力雷达</h3>
          <span class="panel-note">按答题得分与练习分布计算</span>
        </div>

        <template v-if="radar.length && !radarEmpty">
          <svg
            class="radar"
            :viewBox="`${RADAR_PAD} ${RADAR_PAD} ${RADAR_SIZE - RADAR_PAD * 2} ${RADAR_SIZE - RADAR_PAD * 2}`"
          >
            <polygon
              v-for="k in [0.5, 1]"
              :key="k"
              class="radar-ring"
              :points="ringPoints(k)"
            />
            <g v-for="(d, i) in radar" :key="d.key">
              <line
                :x1="RADAR_C"
                :y1="RADAR_C"
                :x2="axisPoint(i).x"
                :y2="axisPoint(i).y"
                stroke="#DCE9F7"
              />
              <text
                :x="labelPoint(i).x"
                :y="labelPoint(i).y"
                text-anchor="middle"
                font-size="11"
                fill="#5C7B9E"
              >
                {{ d.label }}
              </text>
            </g>
            <polygon class="radar-shape" :points="shapePoints()" />
          </svg>

          <RouterLink class="panel-link" to="/me/profile">查看完整学习档案 →</RouterLink>
        </template>

        <!-- 空态：还没练过 -->
        <div v-else class="radar-empty">
          <div class="radar-empty-ic">◎</div>
          <p class="muted">还没有练习数据。<br />完成 3 道题后，这里会长出你的能力雷达。</p>
          <RouterLink class="btn primary sm" to="/train">去练习台</RouterLink>
        </div>
      </section>

      <!-- 成长时间轴 -->
      <section class="panel">
        <div class="panel-head">
          <h3>成长时间轴</h3>
          <span class="panel-note">最近的学习轨迹</span>
        </div>

        <div v-if="timeline.length" class="timeline">
          <div v-for="(t, i) in timeline" :key="i" class="ev">
            <b class="ev-time">{{ t.time }}</b>
            <span class="ev-text">{{ t.text }}</span>
          </div>
        </div>

        <div v-else class="tl-empty muted">
          还没有学习记录。做一次练习、收藏一个方剂，这里就会开始记下你的轨迹。
          <RouterLink to="/train" class="tl-empty-link">去练习台 →</RouterLink>
        </div>
      </section>
    </div>
  </template>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { getMeDashboard, type MeDashboard, type RadarItem } from '@/api/me'

const router = useRouter()

/* ---------- 退出登录 ----------
   只清本地登录态，不调后端。清 token 是必须的；bookId/bookTitle 是「选书」
   这一步的上下文，换账号后没有意义，一并清掉，回到书库重新选。 */
function logout() {
  localStorage.removeItem('token')
  localStorage.removeItem('bookId')
  localStorage.removeItem('bookTitle')
  router.push('/login')
}

/* ---------- 状态 ---------- */
const dash = ref<MeDashboard | null>(null)
const loading = ref(true)
const error = ref('')

/* ---------- 派生 ---------- */
const stats = computed(() => dash.value?.stats)
const radar = computed<RadarItem[]>(() => dash.value?.radar ?? [])
const timeline = computed(() => dash.value?.timeline ?? [])
const shortcuts = computed(
  () => dash.value?.shortcuts ?? { favorites: 0, notes: 0, wrong: 0 }
)

const nickname = computed(
  () => dash.value?.user?.nickname || dash.value?.user?.username || '学习者'
)
const initial = computed(() => nickname.value.slice(0, 1))

/** 头像下方的一行学习概况（只留答题数，不再堆指标） */
const subtitle = computed(() => {
  const s = stats.value
  if (!s || s.answerCount === 0) {
    return '还没有练习记录 · 做完第一道题，这里就会开始记录你的成长'
  }
  return `已完成 ${s.answerCount} 题练习`
})

/** 快捷入口：图标、渐变与首页模块卡同一套语言 */
const entries = computed(() => [
  {
    to: '/me/favorites',
    name: '收藏夹',
    color: 'linear-gradient(150deg,#4A94FF,#1F6FE8)',
    meta: `${shortcuts.value.favorites} 条收藏`,
    paths: ['M12 4l2.4 5.2 5.6.8-4.1 3.9 1 5.6L12 16.8 7.1 19.5l1-5.6L4 10l5.6-.8Z']
  },
  {
    to: '/me/notes',
    name: '我的笔记',
    color: 'linear-gradient(150deg,#5C8CFF,#3A63E0)',
    meta: `${shortcuts.value.notes} 条笔记`,
    paths: ['M4 20h4l10-10-4-4L4 16v4Z', 'M14 6l4 4']
  },
  {
    to: '/me/wrong',
    name: '错题本',
    color: 'linear-gradient(150deg,#FF7A9C,#E8426B)',
    meta: `${shortcuts.value.wrong} 题待复习`,
    paths: ['M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18Z', 'm9 9 6 6', 'm15 9-6 6']
  },
  {
    to: '/me/collection',
    name: '我的方证库',
    color: 'linear-gradient(150deg,#4CC85E,#22923C)',
    meta: '按方看掌握度',
    paths: ['M12 3 3 8l9 5 9-5-9-5Z', 'm3 13 9 5 9-5']
  },
  {
    to: '/me/path',
    name: '学习路径',
    color: 'linear-gradient(150deg,#FFB74D,#F08A00)',
    meta: '下一步练什么',
    paths: ['M6 3v18', 'M6 4h9l-2 4 2 4H6']
  },
  {
    to: '/discuss',
    name: '讨论区',
    color: 'linear-gradient(150deg,#8E7CF7,#5B49E0)',
    meta: '方证辨疑',
    paths: ['M4 5h16v11H9l-5 4V5Z', 'M8 9h8', 'M8 12h5']
  }
])

/* ---------- 雷达几何（与原型 me.html 同一套算法） ---------- */
const RADAR_SIZE = 300
const RADAR_C = 150
const RADAR_R = 100
/** 裁掉图形四周的空白，让雷达在卡片里显得更饱满（不要裁太狠，否则维度名会贴上标题） */
const RADAR_PAD = 14

const radarEmpty = computed(
  () => radar.value.length === 0 || radar.value.every((d) => (d.value ?? 0) === 0)
)

function angleOf(i: number, n: number) {
  return -Math.PI / 2 + (i * 2 * Math.PI) / n
}

/** 底环（等比缩放的多边形） */
function ringPoints(k: number) {
  const n = radar.value.length
  return radar.value
    .map((_, i) => {
      const a = angleOf(i, n)
      return `${RADAR_C + RADAR_R * k * Math.cos(a)},${RADAR_C + RADAR_R * k * Math.sin(a)}`
    })
    .join(' ')
}

/** 能力形状（按各维 value 0-100 缩放） */
function shapePoints() {
  const n = radar.value.length
  return radar.value
    .map((d, i) => {
      const a = angleOf(i, n)
      const v = Math.max(0, Math.min(100, d.value ?? 0))
      const r = (RADAR_R * v) / 100
      return `${RADAR_C + r * Math.cos(a)},${RADAR_C + r * Math.sin(a)}`
    })
    .join(' ')
}

function axisPoint(i: number) {
  const a = angleOf(i, radar.value.length)
  return { x: RADAR_C + RADAR_R * Math.cos(a), y: RADAR_C + RADAR_R * Math.sin(a) }
}

function labelPoint(i: number) {
  const a = angleOf(i, radar.value.length)
  const r = RADAR_R + 22
  return { x: RADAR_C + r * Math.cos(a), y: RADAR_C + r * Math.sin(a) }
}

/* ---------- 加载 ---------- */
async function load() {
  loading.value = true
  error.value = ''
  try {
    dash.value = await getMeDashboard()
  } catch (e) {
    // request.ts 已把 R 的 msg 抛成 Error；401 会被拦截器处理跳登录
    error.value = e instanceof Error ? e.message : '加载失败，请稍后重试'
  } finally {
    loading.value = false
  }
}

onMounted(load)
</script>

<style scoped>
/* ---------- 个人横幅：与首页 .banner 同一套渐变与光晕 ---------- */
.me-hero {
  position: relative;
  overflow: hidden;
  display: flex;
  align-items: center;
  gap: 20px;
  padding: clamp(26px, 3.4vw, 42px) clamp(24px, 3.6vw, 52px);
  border-radius: 28px;
  color: #fff;
  background: linear-gradient(120deg, #2E7FA8 0%, #1F6491 52%, #123D5C 100%);
  box-shadow: 0 22px 54px rgba(18, 61, 92, 0.32);
}

.me-hero::before {
  content: '';
  position: absolute;
  width: 340px;
  height: 340px;
  right: -80px;
  top: -170px;
  border-radius: 50%;
  background: rgba(255, 255, 255, 0.1);
}

.me-hero::after {
  content: '';
  position: absolute;
  width: 220px;
  height: 220px;
  right: 240px;
  bottom: -150px;
  border-radius: 50%;
  background: rgba(255, 255, 255, 0.08);
}

.me-hero-copy {
  position: relative;
  z-index: 2;
  min-width: 0;
  /* 右侧印章是绝对定位的装饰，正文别压上去 */
  max-width: min(100%, 660px);
}

.me-kicker {
  font-size: 12.5px;
  letter-spacing: 3px;
  opacity: 0.9;
  margin-bottom: 16px;
}

.me-identity {
  display: flex;
  align-items: center;
  gap: 18px;
}

.me-avatar {
  width: 74px;
  height: 74px;
  border-radius: 22px;
  flex: none;
  display: grid;
  place-items: center;
  font-family: 'Noto Serif SC', serif;
  font-weight: 800;
  font-size: 32px;
  color: #1B5479;
  background: linear-gradient(160deg, #FFFDF7, #F1EAD9);
  box-shadow: 0 12px 26px rgba(74, 58, 34, 0.28), inset 0 1px 0 rgba(255, 255, 255, 0.9);
}

.me-identity h1 {
  margin: 0;
  font-size: clamp(24px, 2.8vw, 34px);
  letter-spacing: 1.5px;
  color: #fff;
  line-height: 1.25;
}

.me-identity p {
  margin: 6px 0 0;
  font-size: 14px;
  opacity: 0.92;
}

.me-actions {
  display: flex;
  gap: 10px;
  flex-wrap: wrap;
  margin-top: 22px;
}

.me-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 10px 22px;
  border-radius: 999px;
  font-size: 14px;
  font-weight: 700;
  /* 「退出登录」用的是 <button>，不补这两条会继承浏览器默认字体和箭头光标，
     和旁边两个 RouterLink 摆在一起会明显不一致 */
  font-family: inherit;
  cursor: pointer;
  transition: transform 0.18s var(--ease), background 0.18s var(--ease);
}

.me-btn.solid {
  color: #1B5479;
  background: #fff;
  box-shadow: 0 10px 24px rgba(74, 58, 34, 0.22);
}

.me-btn.solid:hover {
  transform: translateY(-2px);
}

.me-btn.ghost {
  color: #fff;
  background: rgba(255, 255, 255, 0.16);
  border: 1px solid rgba(255, 255, 255, 0.42);
}

.me-btn.ghost:hover {
  background: rgba(255, 255, 255, 0.26);
  transform: translateY(-2px);
}

.me-hero-art {
  position: absolute;
  right: clamp(24px, 5vw, 72px);
  top: 50%;
  transform: translateY(-50%);
  z-index: 1;
  pointer-events: none;
}

.seal {
  display: grid;
  place-items: center;
  width: 112px;
  height: 112px;
  border-radius: 26px;
  font-family: 'Noto Serif SC', serif;
  font-size: 60px;
  font-weight: 800;
  color: rgba(255, 255, 255, 0.92);
  background: rgba(255, 255, 255, 0.14);
  border: 2px solid rgba(255, 255, 255, 0.34);
  box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.4);
}

.seal-small {
  position: absolute;
  right: -34px;
  bottom: -26px;
  display: grid;
  place-items: center;
  width: 56px;
  height: 56px;
  border-radius: 16px;
  font-family: 'Noto Serif SC', serif;
  font-size: 28px;
  font-weight: 800;
  color: rgba(255, 255, 255, 0.8);
  background: rgba(255, 255, 255, 0.1);
  border: 1.5px solid rgba(255, 255, 255, 0.26);
}

/* ---------- 分区标题 ---------- */
.sec-head {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  margin: clamp(28px, 3.4vw, 40px) 4px 18px;
}

.sec-head .bar {
  width: 5px;
  height: 24px;
  border-radius: 3px;
  background: linear-gradient(180deg, #2C7CA9, #1B5479);
}

.sec-head h2 {
  margin: 0;
  font-size: 22px;
  letter-spacing: 1px;
  color: var(--primary-deep);
}

.sec-head p {
  margin: 0;
  font-size: 14px;
  color: var(--text-3);
}

/* ---------- 快捷入口卡片 ---------- */
.sc-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: clamp(12px, 1.4vw, 18px);
}

.sc-card {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 4px;
  padding: 22px 22px 20px;
  border-radius: 22px;
  background: rgba(255, 255, 255, 0.72);
  border: 1px solid rgba(255, 255, 255, 0.9);
  -webkit-backdrop-filter: saturate(170%) blur(22px);
  backdrop-filter: saturate(170%) blur(22px);
  box-shadow: 0 14px 34px rgba(18, 61, 92, 0.14), inset 0 1px 0 rgba(255, 255, 255, 0.95);
  transition: transform 0.22s var(--ease), box-shadow 0.22s var(--ease), background 0.22s var(--ease);
}

.sc-card:hover {
  transform: translateY(-6px);
  background: rgba(255, 255, 255, 0.92);
  box-shadow: 0 24px 48px rgba(18, 61, 92, 0.24), inset 0 1px 0 rgba(255, 255, 255, 1);
}

.sc-icon {
  width: 52px;
  height: 52px;
  border-radius: 16px;
  display: grid;
  place-items: center;
  margin-bottom: 10px;
  box-shadow: 0 10px 22px rgba(18, 61, 92, 0.26), inset 0 1px 0 rgba(255, 255, 255, 0.45);
}

.sc-icon svg {
  width: 27px;
  height: 27px;
  fill: none;
  stroke: #fff;
  stroke-width: 1.9;
  stroke-linecap: round;
  stroke-linejoin: round;
}

.sc-card b {
  font-size: 17px;
  letter-spacing: 1px;
  color: var(--primary-deep);
}

.sc-meta {
  font-size: 13px;
  color: var(--text-3);
}

/* ---------- 下方面板：雷达 + 时间轴 ---------- */
.me-body {
  display: grid;
  grid-template-columns: 380px 1fr;
  gap: clamp(14px, 1.6vw, 20px);
  margin-top: clamp(16px, 2vw, 22px);
  align-items: start;
}

.panel {
  padding: 22px 24px 24px;
  border-radius: 24px;
  background: rgba(255, 255, 255, 0.72);
  border: 1px solid rgba(255, 255, 255, 0.9);
  -webkit-backdrop-filter: saturate(170%) blur(22px);
  backdrop-filter: saturate(170%) blur(22px);
  box-shadow: 0 14px 34px rgba(18, 61, 92, 0.14), inset 0 1px 0 rgba(255, 255, 255, 0.95);
}

.panel-head {
  display: flex;
  align-items: baseline;
  gap: 10px;
  flex-wrap: wrap;
  padding-bottom: 14px;
  margin-bottom: 14px;
  border-bottom: 1px solid rgba(220, 233, 247, 0.9);
}

.panel-head h3 {
  margin: 0;
  font-size: 17px;
  letter-spacing: 1px;
  color: var(--primary-deep);
}

.panel-note {
  font-size: 12.5px;
  color: var(--text-3);
}

.radar {
  width: 100%;
  display: block;
}

/* 雷达配色跟蓝色主题走（全局 .radar-shape 还是旧的墨绿填充） */
.radar-ring {
  stroke: rgba(206, 226, 246, 0.95);
}

.radar-shape {
  fill: rgba(31, 100, 145, 0.18);
  stroke: #1F6491;
  stroke-width: 2;
  filter: drop-shadow(0 8px 16px rgba(18, 61, 92, 0.18));
}

.panel-link {
  display: block;
  margin-top: 12px;
  padding-top: 12px;
  border-top: 1px solid rgba(220, 233, 247, 0.9);
  font-size: 13.5px;
  font-weight: 600;
  color: var(--primary-deep);
  text-align: center;
  transition: color 0.16s var(--ease);
}

.panel-link:hover {
  color: var(--primary);
}

/* 雷达空态 */
.radar-empty {
  padding: 30px 12px 24px;
  text-align: center;
  display: grid;
  gap: 12px;
  justify-items: center;
}

.radar-empty-ic {
  width: 56px;
  height: 56px;
  border-radius: 50%;
  background: var(--primary-soft);
  color: var(--primary);
  display: grid;
  place-items: center;
  font-size: 26px;
}

.radar-empty .muted {
  line-height: 1.8;
}

/* 时间轴：时间做成小徽章，正文单独一行 */
.panel .timeline {
  padding-left: 20px;
}

.panel .timeline::before {
  left: 4px;
  background: rgba(206, 226, 246, 0.95);
}

.panel .timeline .ev {
  display: flex;
  align-items: baseline;
  gap: 10px;
  flex-wrap: wrap;
  padding: 0 0 16px 12px;
}

.panel .timeline .ev:last-child {
  padding-bottom: 0;
}

.panel .timeline .ev::before {
  left: -20px;
  width: 11px;
  height: 11px;
  background: #fff;
  border: 3px solid var(--primary);
  box-shadow: 0 0 0 4px rgba(31, 100, 145, 0.12);
}

.ev-time {
  font-size: 12.5px;
  font-weight: 700;
  color: var(--primary-deep);
  background: var(--primary-soft);
  border-radius: 999px;
  padding: 1px 10px;
  flex: none;
}

.ev-text {
  font-size: 14px;
  color: var(--text-2);
  line-height: 1.6;
}

.tl-empty {
  padding: 8px 2px 6px;
  line-height: 1.9;
}

.tl-empty-link {
  color: var(--primary-deep);
  font-weight: 600;
}

/* ---------- 响应式 ---------- */
@media (max-width: 1080px) {
  .me-body {
    grid-template-columns: 1fr;
  }
  .sc-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

/* 窄屏下印章会压到昵称，直接收掉 */
@media (max-width: 900px) {
  .me-hero-art {
    display: none;
  }
  .me-hero-copy {
    max-width: 100%;
  }
}

@media (max-width: 620px) {
  .me-hero {
    padding: 24px 20px;
  }
  .me-hero-art {
    display: none;
  }
  .me-avatar {
    width: 60px;
    height: 60px;
    border-radius: 18px;
    font-size: 26px;
  }
  .me-identity {
    gap: 14px;
  }
  .sc-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 10px;
  }
  .sc-card {
    padding: 16px 14px 14px;
    border-radius: 18px;
  }
  .sc-icon {
    width: 44px;
    height: 44px;
    border-radius: 13px;
    margin-bottom: 8px;
  }
  .sc-icon svg {
    width: 23px;
    height: 23px;
  }
  .sc-card b {
    font-size: 15px;
    letter-spacing: 0;
  }
  .sc-meta {
    font-size: 12px;
  }
  .panel {
    padding: 18px 16px 20px;
    border-radius: 20px;
  }
}
</style>
