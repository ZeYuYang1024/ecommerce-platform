import { createApp } from 'vue'
import { createPinia } from 'pinia'
import {
  ElAlert,
  ElButton,
  ElCard,
  ElDescriptions,
  ElDescriptionsItem,
  ElDialog,
  ElDivider,
  ElEmpty,
  ElForm,
  ElFormItem,
  ElIcon,
  ElInput,
  ElInputNumber,
  ElLoadingDirective,
  ElOption,
  ElPagination,
  ElPopconfirm,
  ElProgress,
  ElResult,
  ElSelect,
  ElSwitch,
  ElTabPane,
  ElTable,
  ElTableColumn,
  ElTabs,
  ElTag,
  ElTree,
  provideGlobalConfig,
} from 'element-plus'
import zhCn from 'element-plus/es/locale/lang/zh-cn'
import 'element-plus/dist/index.css'
import './styles/theme.css'
import {
  ArrowLeft,
  ArrowRight,
  Avatar,
  Box,
  ChatDotRound,
  ChatLineRound,
  Clock,
  Close,
  Coin,
  Collection,
  DataAnalysis,
  Delete,
  Document,
  Edit,
  Goods,
  Grid,
  InfoFilled,
  Key,
  Lightning,
  Lock,
  Medal,
  Money,
  Notebook,
  Plus,
  Picture,
  Present,
  RefreshRight,
  Search,
  Select,
  Setting,
  Shop,
  SwitchButton,
  TrendCharts,
  User,
} from '@element-plus/icons-vue'
import axios from 'axios'
import App from './App.vue'
import router from './router'
import { clearAuthContext, ensureMerchantContext } from './utils/auth'

const MAX_SAFE = 9007199254740991

axios.defaults.transformResponse = [(data) => {
  if (typeof data === 'string') {
    try {
      return JSON.parse(data, (key, value) => {
        if (typeof value === 'number' && Number.isInteger(value) && (value > MAX_SAFE || value < -MAX_SAFE)) {
          return String(value)
        }
        return value
      })
    } catch {
      return data
    }
  }
  return data
}]

axios.interceptors.request.use((config) => {
  const token = localStorage.getItem('token')
  if (token) {
    config.headers.Authorization = `Bearer ${token}`
  }
  return config
})

ensureMerchantContext()

axios.interceptors.response.use(
  res => res,
  (err) => {
    const token = localStorage.getItem('token')
    if (err.response?.status === 401 && token && err.config?.headers?.get('Authorization') === `Bearer ${token}`) {
      clearAuthContext()
      router.push('/login')
    }
    return Promise.reject(err)
  }
)

const app = createApp(App)
app.use(createPinia())
app.use(router)
provideGlobalConfig({ locale: zhCn }, app, true)

const components = {
  ElAlert,
  ElButton,
  ElCard,
  ElDescriptions,
  ElDescriptionsItem,
  ElDialog,
  ElDivider,
  ElEmpty,
  ElForm,
  ElFormItem,
  ElIcon,
  ElInput,
  ElInputNumber,
  ElOption,
  ElPagination,
  ElPopconfirm,
  ElProgress,
  ElResult,
  ElSelect,
  ElSwitch,
  ElTabPane,
  ElTable,
  ElTableColumn,
  ElTabs,
  ElTag,
  ElTree,
}

for (const [name, component] of Object.entries(components)) {
  app.component(name, component)
}

app.directive('loading', ElLoadingDirective)

const icons = {
  ArrowLeft,
  ArrowRight,
  Avatar,
  Box,
  ChatDotRound,
  ChatLineRound,
  Clock,
  Close,
  Coin,
  Collection,
  DataAnalysis,
  Delete,
  Document,
  Edit,
  Goods,
  Grid,
  InfoFilled,
  Key,
  Lightning,
  Lock,
  Medal,
  Money,
  Notebook,
  Plus,
  Picture,
  Present,
  RefreshRight,
  Search,
  Select,
  Setting,
  Shop,
  SwitchButton,
  TrendCharts,
  User,
}

for (const [key, component] of Object.entries(icons)) {
  app.component(key, component)
}

app.mount('#app')
