import { createRouter, createWebHistory } from 'vue-router'
import { authStore } from '@/stores/authStore'
import AppLayout from '@/layouts/AppLayout.vue'
import LoginView from '@/views/auth/LoginView.vue'

// 路由懒加载，减少首屏体积
const SearchView = () => import('@/views/agent/SearchView.vue')
const ChatHomeView = () => import('@/views/agent/ChatHomeView.vue')
const ChatSessionView = () => import('@/views/agent/ChatSessionView.vue')
const MemoryView = () => import('@/views/agent/MemoryView.vue')
const IngestView = () => import('@/views/agent/IngestView.vue')
const NotesView = () => import('@/views/agent/NotesView.vue')
const ExamListView = () => import('@/views/agent/ExamListView.vue')
const ExamDetailView = () => import('@/views/agent/ExamDetailView.vue')
const PlanListView = () => import('@/views/agent/PlanListView.vue')
const PlanDetailView = () => import('@/views/agent/PlanDetailView.vue')

const routes = [
  {
    path: '/login',
    name: 'Login',
    component: LoginView,
    meta: {
      title: '用户登录',
      requiresAuth: false
    }
  },
  {
    path: '/register',
    redirect: '/login'
  },
  // 主应用：统一由 AppLayout 包裹（顶部导航 + 内容区）
  {
    path: '/',
    component: AppLayout,
    meta: {
      requiresAuth: true
    },
    children: [
      { path: '', redirect: '/chat' },
      {
        path: 'search',
        name: 'Search',
        component: SearchView,
        meta: { title: '搜索笔记', requiresAuth: true }
      },
      // /chat 本身只做 redirect 收口，固定指向首页；不绑定组件、不读 restoreActive，
      // 与 ChatGPT/KIMI 一致：关闭窗口重进总是落首页而非恢复上次会话。
      { path: 'chat', redirect: '/chat/home' },
      {
        path: 'chat/home',
        name: 'ChatHome',
        component: ChatHomeView,
        meta: { title: '智能问答', requiresAuth: true }
      },
      {
        path: 'chat/:sessionId',
        name: 'ChatSession',
        component: ChatSessionView,
        meta: { title: '智能问答', requiresAuth: true },
        props: true
      },
      {
        path: 'memory',
        name: 'Memory',
        component: MemoryView,
        meta: { title: '记忆', requiresAuth: true }
      },
      {
        path: 'ingest',
        name: 'Ingest',
        component: IngestView,
        meta: { title: '导入笔记', requiresAuth: true }
      },
      {
        path: 'notes',
        name: 'Notes',
        component: NotesView,
        meta: { title: '笔记管理', requiresAuth: true }
      },
      {
        path: 'quiz',
        name: 'Quiz',
        component: ExamListView,
        meta: { title: '知识测验', requiresAuth: true }
      },
      {
        path: 'quiz/:examId',
        name: 'ExamDetail',
        component: ExamDetailView,
        meta: { title: '测验作答', requiresAuth: true }
      },
      // 旧链接形态兜底：历史消息里残留的 /exam?examId=x 统一跳到测验详情
      {
        path: 'exam',
        redirect: (to) => (to.query && to.query.examId)
          ? { name: 'ExamDetail', params: { examId: String(to.query.examId) } }
          : { name: 'Quiz' }
      },
      {
        path: 'study-plan',
        name: 'StudyPlan',
        component: PlanListView,
        meta: { title: '学习计划', requiresAuth: true }
      },
      // 旧链接形态兜底：/plan?planId=x 统一跳到计划详情
      {
        path: 'plan',
        redirect: (to) => (to.query && to.query.planId)
          ? { name: 'StudyPlanDetail', params: { planId: String(to.query.planId) } }
          : { name: 'StudyPlan' }
      },
      {
        path: 'study-plan/:planId',
        name: 'StudyPlanDetail',
        component: PlanDetailView,
        meta: { title: '计划详情', requiresAuth: true }
      }
    ]
  },
  // 兜底
  { path: '/:pathMatch(.*)*', redirect: '/chat' }
]

const router = createRouter({
  history: createWebHistory(),
  routes
})

router.beforeEach((to, from, next) => {
  document.title = to.meta.title ? `${to.meta.title} - 临星` : '临星'

  // 兼容旧形态站内链接（历史消息里可能残留 /study-plan?planId=12、/quiz?examId=3）：
  // 统一重定向到参数式路由，避免落到列表页。其余旧路径（/exam、/plan）由上方 redirect 路由处理。
  if (to.query && to.query.planId && to.path === '/study-plan') {
    next({ name: 'StudyPlanDetail', params: { planId: String(to.query.planId) }, replace: true })
    return
  }
  if (to.query && to.query.examId && to.path === '/quiz') {
    next({ name: 'ExamDetail', params: { examId: String(to.query.examId) }, replace: true })
    return
  }

  const isAuthenticated = authStore.isAuthenticated()

  if (to.meta.requiresAuth && !isAuthenticated) {
    next('/login')
  } else if ((to.path === '/login' || to.path === '/register') && isAuthenticated) {
    next('/chat')
  } else {
    next()
  }
})

export default router
