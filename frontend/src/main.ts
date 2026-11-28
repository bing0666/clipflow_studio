import { createApp } from 'vue'
import { createPinia } from 'pinia'
// 引入 Vue Flow 核心画布、控制栏与小地图样式
import '@vue-flow/core/dist/style.css'
import '@vue-flow/core/dist/theme-default.css'
import '@vue-flow/controls/dist/style.css'
import '@vue-flow/minimap/dist/style.css'
import './style.css'
import App from './App.vue'

// 初始化 Vue 3 应用并挂载 Pinia 全局状态管理
const app = createApp(App)
app.use(createPinia())
app.mount('#app')
