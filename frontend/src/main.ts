import { createApp } from 'vue'
import { createPinia } from 'pinia'
// 视觉基线：直接复用原型的 theme.css（三人共用一套 class，保证页面一致）
import './styles/theme.css'
// 动效层：页面进入编排、页头流光、卡片跟随光标的高光（在 theme 之后加载）
import './styles/motion.css'
// 纸墨层：宣纸底 + 纸卡 + 朱砂，负责材质与配色，必须最后加载才能压住前两层的玻璃皮肤
import './styles/paper.css'
import App from './App.vue'
import router from './router'
import { initMotion } from './utils/motion'

createApp(App).use(createPinia()).use(router).mount('#app')

// 挂载后再启用指针动效：首屏渲染的关键路径上不多做一件事
initMotion()
