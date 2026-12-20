<template>
  <div>
    <div class="toolbar">
      <div>
        <span class="section-label">分类管理</span>
        <p class="page-desc">管理商品的分类层级</p>
      </div>
      <el-button type="primary" :disabled="loading || !!loadError" @click="showDialog(null)">
        <el-icon style="margin-right:6px"><Plus /></el-icon> 新增分类
      </el-button>
    </div>

    <el-card v-if="loading" shadow="never" role="status">分类列表加载中…</el-card>
    <el-card v-else-if="loadError" shadow="never">
      <div class="list-error">
        <span role="alert">{{ loadError }}</span>
        <el-button type="primary" link @click="fetchData()">重试加载分类</el-button>
      </div>
    </el-card>

    <el-card v-if="categories.length > 0" v-show="!loading && !loadError" shadow="never">
      <el-tree
        :data="paginatedCategories"
        :props="{ children: 'children', label: 'name' }"
        node-key="id"
        default-expand-all
        highlight-current
      >
        <template #default="{ node, data }">
          <div class="tree-node">
            <span class="tree-label">
              <el-tag :type="data.level === 1 ? '' : 'info'" size="small" effect="plain" class="level-tag">
                第{{ data.level }}级
              </el-tag>
              {{ data.name }}
            </span>
            <span class="tree-actions">
              <el-button size="small" @click.stop="showDialog(data)">编辑</el-button>
              <el-button size="small" @click.stop="showDialog({ parentId: data.id })">
                <el-icon><Plus /></el-icon> 子分类
              </el-button>
              <el-popconfirm title="确认删除？仅无子分类和商品的分类可删除" @confirm="handleDelete(data.id)">
                <template #reference><el-button size="small" class="btn-danger" @click.stop>删除</el-button></template>
              </el-popconfirm>
            </span>
          </div>
        </template>
      </el-tree>

      <div class="pagination-row">
        <el-pagination
          v-model:current-page="page"
          v-model:page-size="size"
          :page-sizes="[10, 20, 50, 100]"
          :total="categoryTotal"
          layout="total, sizes, prev, pager, next, jumper"
          @size-change="handleSizeChange"
        />
      </div>
    </el-card>
    <el-empty v-else-if="!loading && !loadError" description="暂无分类" />

    <el-dialog :title="dialogTitle" v-model="dialogVisible" width="520px"
      :show-close="!saving" :close-on-click-modal="!saving" :close-on-press-escape="!saving">
      <el-form :model="form" :disabled="saving" label-position="top">
        <el-form-item label="分类名称" :error="nameError" required>
          <el-input v-model="form.name" placeholder="请输入分类名称" size="large" @input="nameError = ''" />
        </el-form-item>
        <el-form-item label="上级分类">
          <el-tree-select
            v-model="form.parentId"
            :data="categories"
            node-key="id"
            :props="{ children: 'children', label: 'name' }"
            placeholder="不选则为一级分类"
            clearable
            check-strictly
            style="width:100%"
          />
        </el-form-item>
        <el-form-item label="排序">
          <el-input-number v-model="form.sort" :min="0" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="saving" @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submit">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, reactive, computed, onMounted } from 'vue'
import { ElMessage, ElTreeSelect } from 'element-plus'
import axios from 'axios'

const categories = ref([])
const loading = ref(true)
const loadError = ref('')
const page = ref(1)
const size = ref(10)
const dialogVisible = ref(false)
const saving = ref(false)
const nameError = ref('')
const editingId = ref(null)
const form = reactive({ name: '', parentId: null, sort: 0 })
let latestRequestId = 0

const dialogTitle = computed(() => {
  if (editingId.value) return '编辑分类'
  if (form.parentId) return '新增子分类'
  return '新增分类'
})

const categoryTotal = computed(() => categories.value.length)
const paginatedCategories = computed(() => {
  const start = (page.value - 1) * size.value
  return categories.value.slice(start, start + size.value)
})

function handleSizeChange() {
  page.value = 1
}

async function fetchData(successMessage = '') {
  const requestId = ++latestRequestId
  loading.value = true
  try {
    const { data } = await axios.get('/api/v1/categories')
    if (requestId !== latestRequestId) return
    if (data?.code !== 200) throw new Error(data?.message)
    if (!Array.isArray(data.data)) throw new Error('分类列表数据格式有误')
    categories.value = data.data
    if (page.value > 1 && paginatedCategories.value.length === 0) page.value -= 1
    loadError.value = ''
  } catch (error) {
    if (requestId !== latestRequestId) return
    const message = successMessage ? `${successMessage}，但分类列表刷新失败` : '分类列表加载失败'
    const detail = error.response?.data?.message || error.message
    loadError.value = detail ? `${message}（${detail}）` : message
  } finally {
    if (requestId === latestRequestId) loading.value = false
  }
}

function showDialog(row) {
  nameError.value = ''
  if (row && row.id) {
    editingId.value = row.id
    form.name = row.name
    form.parentId = row.parentId || null
    form.sort = row.sort
  } else {
    editingId.value = null
    form.name = ''
    form.parentId = row ? row.parentId || null : null
    form.sort = 0
  }
  dialogVisible.value = true
}

async function submit() {
  if (saving.value || !dialogVisible.value) return
  const name = form.name?.trim()
  if (!name) {
    nameError.value = '请输入分类名称'
    return
  }
  if (Array.from(name).length > 64) {
    nameError.value = '分类名称不能超过 64 个字符'
    return
  }
  saving.value = true
  const payload = {
    name,
    parentId: form.parentId || 0,
    sort: form.sort
  }
  try {
    const { data } = editingId.value
      ? await axios.put(`/api/v1/admin/categories/${editingId.value}`, payload)
      : await axios.post('/api/v1/admin/categories', payload)
    if (data?.code !== 200) throw new Error(data?.message)
    await fetchData('分类已保存')
    dialogVisible.value = false
  } catch (error) {
    ElMessage.error(error.response?.data?.message || error.message || '保存分类失败')
  } finally {
    saving.value = false
  }
}

async function handleDelete(id) {
  try {
    const { data } = await axios.delete(`/api/v1/admin/categories/${id}`)
    if (data?.code !== 200) throw new Error(data?.message)
  } catch (error) {
    ElMessage.error(error.response?.data?.message || error.message || '删除分类失败')
    return
  }
  await fetchData('分类已删除')
}

onMounted(fetchData)
</script>

<style scoped>
.toolbar {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  margin-bottom: 20px;
}
.page-desc {
  font-size: 13.5px;
  color: var(--text-muted);
  margin-top: 4px;
}

.list-error {
  display: flex;
  align-items: center;
  justify-content: center;
  flex-wrap: wrap;
  gap: 12px;
  padding: 24px;
}

.tree-node {
  flex: 1;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 4px 0;
}
.tree-label {
  display: flex;
  align-items: center;
  gap: 10px;
  font-weight: 600;
  font-size: 14px;
}
.level-tag {
  font-size: 11px;
  font-weight: 700;
}
.tree-actions {
  display: flex;
  gap: 4px;
  flex-shrink: 0;
}

.pagination-row {
  margin-top: 18px;
  padding-top: 18px;
  display: flex;
  justify-content: flex-end;
  border-top: 1px solid var(--border-subtle);
}

.btn-danger {
  --el-button-text-color: var(--red);
  --el-button-hover-text-color: #fff;
  --el-button-hover-bg-color: var(--red);
  --el-button-hover-border-color: var(--red);
}
</style>
