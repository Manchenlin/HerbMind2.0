<template>
  <div class="home">
    <div class="portal">
      <!-- 读书横幅：搜索是最高频动作，放在最显眼处 -->
      <section class="banner">
        <div class="banner-copy">
          <div class="banner-kicker">HERBMIND · 本草心智</div>
          <h1>正是读书<span>好时节</span></h1>
          <p>搜方剂、查条文、读典籍，一搜即得</p>
          <form class="banner-search" @submit.prevent="goSearch">
            <svg viewBox="0 0 24 24" aria-hidden="true"><circle cx="11" cy="11" r="7"/><path d="M16 16l5 5"/></svg>
            <input
              v-model="keyword"
              placeholder="试试：桂枝汤、无汗而喘、白虎汤"
              aria-label="搜索"
            />
            <button type="submit">搜索</button>
          </form>
        </div>
        <div class="banner-art" aria-hidden="true">
          <svg viewBox="0 0 420 260" fill="none">
            <ellipse cx="215" cy="238" rx="168" ry="11" fill="rgba(6,70,150,.16)"/>
            <path d="M56 158c46-28 100-28 146 0v66c-46-26-100-26-146 0v-66Z" fill="#fff"/>
            <path d="M202 158c46-28 100-28 146 0v66c-46-26-100-26-146 0v-66Z" fill="#EDF1F3"/>
            <path d="M56 158c46-28 100-28 146 0M202 158c46-28 100-28 146 0" stroke="#BBD9F5" stroke-width="2"/>
            <path d="M56 224c46-26 100-26 146 0 46-26 100-26 146 0" stroke="#CFE4F8" stroke-width="7" stroke-linecap="round"/>
            <path d="M254 96c0-18 14-32 32-32s32 14 32 32-14 32-32 32-32-14-32-32Z" fill="#F6CBA9"/>
            <path d="M250 92c-3-21 13-36 32-36 18 0 33 13 33 32-9-7-18-9-28-7-13 2-24 0-37-11Z" fill="#4A3428"/>
            <circle cx="316" cy="62" r="11" fill="#4A3428"/>
            <path d="M248 128c9-11 22-15 38-15s29 4 38 15l13 66h-102l13-66Z" fill="#FF5E57"/>
            <path d="M254 138c-17 9-30 24-36 41l17 8c8-15 18-25 30-30M304 138c17 9 30 24 36 41l-17 8c8-15 18-25 30-30" fill="#F6CBA9"/>
            <path d="M214 178c15-13 32-19 51-19v27c-17 0-34 6-51 15v-23ZM336 159c19 0 36 6 51 19v23c-17-9-34-15-51-15v-27Z" fill="#FBE0CC"/>
            <path d="M38 62c19-23 47-30 71-19-19 23-47 30-71 19Z" fill="rgba(255,255,255,.28)"/>
            <path d="M362 32c19-15 42-15 59 0-19 15-42 15-59 0Z" fill="rgba(255,255,255,.22)"/>
          </svg>
        </div>
      </section>

      <!-- 继续阅读：只在真的读过时出现，数据来自 GET /api/app/progress -->
      <RouterLink v-if="lastRead" class="resume" :to="lastRead.to">
        <span class="resume-tag">继续</span>
        <span class="resume-text">
          <b>{{ lastRead.title }}</b>
          <span>{{ lastRead.sub }}</span>
        </span>
        <span class="resume-go">接着读 →</span>
      </RouterLink>

      <!-- 六个入口：只放后端已实现、前端已接通的页面 -->
      <div class="section-title">
        <span class="bar"></span>
        <h2>开始学习</h2>
        <p>找方证 → 读典籍 → 练题目 → 复习巩固 → 问疑惑 → 我的</p>
      </div>
      <section class="portal-grid" aria-label="核心功能">
        <RouterLink
          v-for="m in modules"
          :key="m.name"
          class="portal-card"
          :to="m.to"
        >
          <span class="card-step">{{ m.step }}</span>
          <span v-if="m.name === '复习' && dueCount" class="card-badge">{{ dueCount }}</span>
          <span class="portal-icon" :style="{ background: m.color }">
            <svg viewBox="0 0 24 24" aria-hidden="true">
              <path v-for="(d, i) in m.paths" :key="i" :d="d" />
            </svg>
          </span>
          <b>{{ m.name }}</b>
          <span class="card-desc">{{ m.desc }}</span>
        </RouterLink>
      </section>

      <!-- 其余入口收成一行，不跟六张主卡抢注意力 -->
      <nav class="more" aria-label="更多入口">
        <span class="more-label">更多</span>
        <RouterLink v-for="x in more" :key="x.to" class="more-link" :to="x.to">{{ x.label }}</RouterLink>
      </nav>

      <!-- 内容规模：来自 GET /api/app/stats，取不到就整行不显示 -->
      <p v-if="scale" class="scale">{{ scale }}</p>
    </div>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { progress, reviewsSummary, stats, unit } from '@/api/v3/app'

const router = useRouter()
const keyword = ref('')

function goSearch() {
  const q = keyword.value.trim()
  router.push({ path: '/v3/search', query: q ? { q } : {} })
}

/* 首页不拥有接口，只编排既有资源：进度、复习概览、内容规模三个只读调用并行发。
   任一失败只隐藏对应模块，不用错误替换整页。 */
const lastRead = ref<{ to: string; title: string; sub: string } | null>(null)
const dueCount = ref(0)
const scale = ref('')

onMounted(async () => {
  const [p, s, st] = await Promise.allSettled([progress(), reviewsSummary(), stats()])
  if (s.status === 'fulfilled') dueCount.value = s.value.dueCount
  if (st.status === 'fulfilled') {
    const n = st.value
    scale.value = `已收录 ${n.books} 部典籍 · ${n.units} 段原文 · ${n.formulas} 首方剂 · ${n.cases} 则医案`
  }
  if (p.status !== 'fulfilled' || !p.value) return
  const row = p.value
  let title = '上次阅读'
  let sub = ''
  try {
    const u = await unit(row.unitId)
    title = u.source.bookTitle
    sub = [u.source.chapterTitle, u.clauseNo ? `第 ${u.clauseNo} 条` : '']
      .filter(Boolean).join(' · ')
  } catch {
    /* 出处取不到就只保留书名入口，不影响跳转 */
  }
  lastRead.value = {
    to: `/v3/read/${row.bookId}?chapterId=${row.chapterId}&unitId=${row.unitId}`,
    title,
    sub
  }
})

/**
 * 六张主卡只对应真实可用的功能：
 * 检索、典籍（书库+阅读）、练习、复习、问答、我的。
 * 图谱与每日一方没有后端接口，医案没有列表页，均不放在首页。
 */
const modules: Array<{
  name: string; to: string; color: string; paths: string[]; step: string; desc: string
}> = [
  { name: '检索', to: '/v3/search', step: '01 找',
    color: 'linear-gradient(150deg,#4F9BFF,#2F6BFF)',
    paths: ['M11 4a7 7 0 1 0 0 14 7 7 0 0 0 0-14Z', 'M16 16l5 5'],
    desc: '按方名、症状、原文快速找方剂与条文' },
  { name: '典籍', to: '/v3', step: '02 读',
    color: 'linear-gradient(150deg,#4F9BFF,#2F6BFF)',
    paths: ['M12 6c-2-1.5-5-2-9-1v13c4-1 7-.5 9 1 2-1.5 5-2 9-1V5c-4-1-7-.5-9 1Z', 'M12 6v13'],
    desc: '按章节精读伤寒论、金匮要略原文' },
  { name: '练习', to: '/v3/practice', step: '03 练',
    color: 'linear-gradient(150deg,#FFB13D,#FF8A00)',
    paths: ['M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18Z', 'M12 7v5l3.5 2'],
    desc: '三种题型随章出题，答完给原文依据' },
  { name: '复习', to: '/v3/review', step: '04 复',
    color: 'linear-gradient(150deg,#3ED36B,#1FA84A)',
    paths: ['M20 12a8 8 0 1 1-2.34-5.66', 'M20 4v5h-5'],
    desc: '到期条目按 1/2/4/7/15/30 天排期回看' },
  { name: '问答', to: '/v3/ask', step: '05 问',
    color: 'linear-gradient(150deg,#9B7BFF,#7A4DFF)',
    paths: ['M4 5h16v11H9l-5 4V5Z', 'M8 9h8', 'M8 12h5'],
    desc: '用自然语言提问，答案附典籍出处' },
  { name: '我的', to: '/v3/me', step: '06 我',
    color: 'linear-gradient(150deg,#45CBD8,#25A6B8)',
    paths: ['M12 8a4 4 0 1 0 0 8 4 4 0 0 0 0-8Z', 'M4 21c0-4 3.6-7 8-7s8 3 8 7'],
    desc: '学习记录、到期复习、收藏与笔记' }
]

/** 面向学习者与维护者的次级入口，收在门户下方一行。
 *  导入底本属管理员动作，入口在管理端（/admin/index.html#/import），不放这里。 */
const more = [
  { to: '/v3/wrong', label: '错题本' },
  { to: '/shelf', label: '书架 · 语料库' },
  { to: '/admin', label: '治理后台' }
]
</script>

<style scoped>
.home{
  min-height:calc(100vh - 62px);
  background:linear-gradient(180deg,#EAF4FF 0%,#DCEBFF 55%,#CFE3FF 100%);
}
.portal{max-width:1040px;margin:0 auto;padding:28px clamp(16px,4vw,28px) 56px}

/* 读书横幅 */
.banner{
  position:relative;overflow:hidden;
  min-height:300px;display:flex;align-items:center;
  padding:40px clamp(26px,4.5vw,52px);
  border-radius:20px;color:#fff;
  background:linear-gradient(118deg,#2F7BFF 0%,#1F63F2 55%,#1B57E6 100%);
  box-shadow:0 18px 44px rgba(31,99,242,.26);
}
.banner::before{content:"";position:absolute;width:340px;height:340px;right:-60px;top:-170px;border-radius:50%;background:rgba(255,255,255,.10)}
.banner::after{content:"";position:absolute;width:220px;height:220px;right:240px;bottom:-150px;border-radius:50%;background:rgba(255,255,255,.08)}
.banner-copy{position:relative;z-index:2;max-width:620px}
.banner-kicker{font-size:11px;letter-spacing:2.6px;opacity:.88;margin-bottom:14px}
.banner h1{
  margin:0;
  font-family:'Noto Serif SC','Songti SC',Georgia,serif;
  font-size:clamp(36px,4.2vw,52px);font-weight:800;letter-spacing:4px;line-height:1.2;color:#fff;
}
.banner h1 span{color:#FFD45E}
.banner p{margin:12px 0 0;font-size:15px;opacity:.92}
.banner-search{display:flex;align-items:center;gap:8px;margin-top:24px;max-width:520px;
  background:#fff;border-radius:999px;padding:6px 6px 6px 20px;
  box-shadow:0 10px 24px rgba(12,50,140,.18)}
.banner-search svg{width:20px;height:20px;fill:none;stroke:#8FA6C6;stroke-width:2;stroke-linecap:round;flex:none}
.banner-search input{flex:1;min-width:0;border:0;outline:none;font-size:14.5px;color:#22345C;background:transparent}
.banner-search input::placeholder{color:#9CB0CC}
.banner-search button{border:0;border-radius:999px;padding:11px 30px;font-size:14px;font-weight:700;color:#fff;
  background:linear-gradient(180deg,#3D86FF,#2F6BFF);cursor:pointer;white-space:nowrap;
  box-shadow:0 6px 14px rgba(47,107,255,.35)}
.banner-search button:hover{filter:brightness(1.05)}
.banner-art{position:absolute;right:36px;bottom:0;width:clamp(280px,30vw,340px);z-index:1}
.banner-art svg{width:100%;height:auto;display:block}

/* 继续阅读 */
.resume{
  display:flex;align-items:center;gap:14px;margin-top:18px;padding:14px 20px;
  border-radius:14px;background:#fff;border:1px solid #DCEBFF;
  box-shadow:0 6px 18px rgba(47,123,255,.07);transition:transform .18s var(--ease),box-shadow .18s var(--ease);
}
.resume:hover{transform:translateY(-2px);box-shadow:0 14px 28px rgba(47,123,255,.14);border-color:#C3DDFF}
.resume-tag{flex:none;padding:3px 10px;border-radius:999px;background:#EAF1FF;color:#1E56C8;
  font-size:12px;font-weight:600;letter-spacing:1px}
.resume-text{display:flex;flex-direction:column;gap:2px;min-width:0}
.resume-text b{font-size:15px;font-weight:700;color:#17418F;letter-spacing:.5px}
.resume-text span{font-size:12.5px;color:#8AA3C4;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.resume-go{margin-left:auto;flex:none;font-size:13px;font-weight:600;color:#2F6BFF}

/* 分区标题 */
.section-title{display:flex;align-items:center;gap:10px;margin:34px 2px 18px;flex-wrap:wrap}
.section-title .bar{width:4px;height:20px;border-radius:2px;background:#2F7BFF}
.section-title h2{margin:0;font-family:inherit;font-size:17px;font-weight:700;letter-spacing:1px;color:#17418F}
.section-title p{margin:0;font-size:12.5px;color:#8AA3C4}

/* 六张核心功能卡：3×2 */
.portal-grid{display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:18px}
.portal-card{
  position:relative;min-height:232px;padding:44px 18px 24px;border-radius:16px;
  background:#F8FBFF;border:1px solid #E3EEFF;
  box-shadow:0 6px 18px rgba(47,123,255,.06);
  display:flex;flex-direction:column;align-items:center;text-align:center;gap:12px;
  transition:transform .2s var(--ease),box-shadow .2s var(--ease),background .2s var(--ease);
}
.portal-card:hover{transform:translateY(-4px);background:#fff;border-color:#CFE2FF;
  box-shadow:0 16px 34px rgba(47,123,255,.15)}
.card-step{position:absolute;top:16px;left:18px;font-size:12.5px;font-weight:600;color:#A6BADA;letter-spacing:.5px}
.card-badge{position:absolute;top:13px;right:16px;min-width:22px;padding:2px 7px;border-radius:999px;
  background:#FF6B5E;color:#fff;font-size:11px;font-weight:700;text-align:center;
  box-shadow:0 4px 10px rgba(255,107,94,.32)}
.portal-icon{width:70px;height:70px;border-radius:20px;display:grid;place-items:center;
  box-shadow:0 10px 22px rgba(47,123,255,.22),inset 0 1px 0 rgba(255,255,255,.45)}
.portal-icon svg{width:34px;height:34px;fill:none;stroke:#fff;stroke-width:1.8;stroke-linecap:round;stroke-linejoin:round}
.portal-card b{font-size:19px;font-weight:700;letter-spacing:3px;color:#1E56C8}
.card-desc{font-size:12.5px;line-height:1.7;color:#7E93B4;max-width:225px}

/* 更多入口：一行细链，不抢主卡 */
.more{display:flex;align-items:center;gap:8px;flex-wrap:wrap;margin:26px 2px 0;font-size:13px}
.more-label{color:#8AA3C4;letter-spacing:1px;margin-right:2px}
.more-link{padding:6px 14px;border-radius:999px;color:#4B6A93;
  background:#F4F9FF;border:1px solid #E1EDFF;transition:.16s var(--ease)}
.more-link:hover{color:#1E56C8;background:#fff;border-color:#CFE2FF;transform:translateY(-1px)}

/* 内容规模 */
.scale{margin:24px 0 0;text-align:center;font-size:12px;letter-spacing:.4px;color:#8AA3C4}

@media(max-width:980px){
  .portal-grid{grid-template-columns:repeat(2,minmax(0,1fr))}
  .banner-art{width:260px;opacity:.9}
}
@media(max-width:620px){
  .banner{min-height:0;padding:26px 20px}
  .banner-art{display:none}
  .banner h1{font-size:32px;letter-spacing:2px}
  .banner-search{max-width:none;padding-left:14px}
  .banner-search button{padding:10px 20px}
  .portal-grid{gap:12px}
  .portal-card{min-height:190px;padding:38px 12px 18px}
  .portal-icon{width:58px;height:58px;border-radius:16px}
  .portal-icon svg{width:28px;height:28px}
  .portal-card b{font-size:17px}
  .card-desc{font-size:12px}
}
</style>
