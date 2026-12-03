<template>
  <div class="auth">
    <!-- 品牌侧 -->
    <aside class="auth-brand">
      <div class="logo-lg">H</div>
      <h1>一图见方证，<br />一问解经义，一练成明医。</h1>
      <p>可插拔的多语料中医知识平台 —— 以《中医经典方证案例研究》为首个语料，已接入《伤寒论》原文。</p>
      <div class="feats">
        <div>◆ 多维检索 · 语义问答（Agent 可溯源）</div>
        <div>◆ 先思后看 · AI 评分 · 错题本</div>
        <div>◆ 方-证-药-症 知识图谱 · 可插拔书架</div>
      </div>
    </aside>

    <!-- 表单侧 -->
    <main class="auth-form">
      <div class="inner">
        <div class="pill-tabs" style="margin-bottom:20px">
          <button :class="{ active: role === 'learner' }" @click="switchRole('learner')">学习者</button>
          <button :class="{ active: role === 'admin' }" @click="switchRole('admin')">管理员</button>
        </div>

        <!-- 错误提示（不引新 class，复用 form-hint + 内联色） -->
        <div v-if="error" class="form-hint" style="color:#c0392b;margin-bottom:12px">
          {{ error }}
        </div>

        <!-- 登录（新后端两个入口互不通用：学习者走 /app/auth，管理员走 /admin/auth） -->
        <form @submit.prevent="doAuth('登录')">
          <div class="field">
            <label>账号</label>
            <input v-model="username" class="input" placeholder="请输入账号" autocomplete="username" />
          </div>
          <div class="field">
            <label>密码</label>
            <input v-model="password" class="input" type="password" placeholder="请输入密码" autocomplete="current-password" />
          </div>
          <button class="btn primary" type="submit" :disabled="loading" style="width:100%;justify-content:center;margin-top:6px">
            {{ loading ? '登录中…' : role === 'admin' ? '进入管理端' : '登录' }}
          </button>
          <div class="form-hint">
            {{ role === 'admin'
              ? '管理端：书目审核、底本导入与治理。'
              : '学习者端：检索、阅读、练习与笔记。' }}
          </div>
          <div class="center" style="margin-top:16px">
            <span class="muted" style="font-size:13px">
              新后端未开放注册，学习者账号由管理员创建
            </span>
          </div>
        </form>
      </div>
    </main>
  </div>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import { toast } from '@/utils/toast'
import { loginByRole, type LoginRole } from '@/api/user'

const role = ref<LoginRole>('learner')
const username = ref('')
const password = ref('')
const loading = ref(false)
const error = ref('')
const router = useRouter()

function switchRole(next: LoginRole) {
  role.value = next
  error.value = ''
}

/** 登录：成功后存 token（与角色）再跳转；失败只提示，不跳转。 */
async function doAuth(what: string) {
  error.value = ''

  if (!username.value.trim() || !password.value) {
    error.value = '请输入账号和密码'
    return
  }

  loading.value = true
  try {
    const res = await loginByRole(role.value, username.value.trim(), password.value)

    // 只存 token 与角色标识，前端不解析 JWT
    localStorage.setItem('token', res.token)
    localStorage.setItem('role', res.user.role)
    localStorage.setItem('account', res.user.username)
    if (role.value === 'admin') localStorage.setItem('isAdmin', '1')
    else localStorage.removeItem('isAdmin')

    toast(`${what}成功，正在进入…`)
    router.push(role.value === 'admin' ? '/admin' : '/')
  } catch (e: any) {
    // request 拦截器已把 code!=0 转成 Error(msg)，这里直接取
    const msg = e?.message || `${what}失败，请稍后重试`
    error.value = msg
    toast(msg)
  } finally {
    loading.value = false
  }
}
</script>
