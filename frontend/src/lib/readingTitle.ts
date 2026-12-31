import { ref } from 'vue'

/**
 * 阅读页当前书名，供顶部面包屑第三级显示（FR-211）。
 * 阅读页自己已经从书目接口拿到书名，这里共享出来，省得 App 再拉一次书单。
 */
export const readingTitle = ref('')
