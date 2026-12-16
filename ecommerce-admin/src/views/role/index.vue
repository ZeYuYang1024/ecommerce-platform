<template>
  <div>
    <div class="toolbar">
      <div>
        <span class="section-label">角色管理</span>
        <p class="page-desc">管理系统角色，分配权限</p>
      </div>
      <el-button type="primary" @click="openCreate">
        <el-icon style="margin-right:6px"><Plus /></el-icon> 新增角色
      </el-button>
    </div>

    <el-card shadow="never" class="table-card">
      <div v-if="listError" class="list-error">
        <span role="alert">{{ listError }}</span>
        <el-button type="primary" link @click="fetchRoles">重试</el-button>
      </div>
      <el-table v-else :data="roles" v-loading="loading">
        <el-table-column prop="name" label="角色名称" min-width="150">
          <template #default="{ row }">
            <span style="font-weight:600">{{ row.name }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="code" label="角色编码" width="160">
          <template #default="{ row }">
            <el-tag size="small" type="info">{{ row.code }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="description" label="描述" min-width="200">
          <template #default="{ row }">
            <span style="font-size:13px;color:var(--text-muted)">{{ row.description || '-' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="200" align="center">
          <template #default="{ row }">
            <el-button size="small" type="primary" @click="openEdit(row)">编辑</el-button>
            <el-popconfirm title="确认删除？" @confirm="doDelete(row.id)">
              <template #reference><el-button size="small" type="danger">删除</el-button></template>
            </el-popconfirm>
          </template>
        </el-table-column>

      </el-table>

      <div class="pagination-row">
        <el-pagination
          :current-page="page"
          :page-size="size"
          :page-sizes="[10, 20, 50, 100]"
          :total="total"
          layout="total, sizes, prev, pager, next, jumper"
          @update:page-size="handleSizeChange"
          @update:current-page="changePage"
        />
      </div>
    </el-card>

    <el-dialog v-model="visible" :title="isEdit ? '编辑角色' : '新增角色'" width="560px"
      :show-close="!saving" :close-on-click-modal="!saving" :close-on-press-escape="!saving">
      <el-form :model="form" :disabled="saving" label-width="80px">
        <el-form-item label="名称">
          <el-input v-model="form.name" placeholder="角色名称" />
        </el-form-item>
        <el-form-item label="编码">
          <el-input v-model="form.code" placeholder="唯一编码，如 admin" />
        </el-form-item>
        <el-form-item label="描述">
          <el-input v-model="form.description" type="textarea" :rows="2" placeholder="角色说明" />
        </el-form-item>
        <el-form-item label="权限分配">
          <span v-if="permissionsLoading">正在加载权限…</span>
          <div v-else-if="permissionsError">
            <span role="alert">{{ permissionsError }}</span>
            <el-button link type="primary" @click="fetchPerms">重试</el-button>
          </div>
          <el-tree
            v-else-if="permissionsReady"
            ref="permTreeRef"
            :data="permTree"
            :props="{ children: 'children', label: 'name', disabled: data => saving || data.disabled }"
            node-key="id"
            show-checkbox
            check-strictly
            :default-checked-keys="form.permissionIds || []"
            @check="permissionsChanged = true"
            style="max-height:300px;overflow:auto"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="saving" @click="visible = false">取消</el-button>
        <el-button type="primary" :disabled="!permissionsReady" :loading="saving" @click="save">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, onMounted, nextTick, watch } from 'vue'
import { ElMessage } from 'element-plus'
import axios from 'axios'

const loading = ref(false)
const listError = ref('')
const roles = ref([])
const page = ref(1)
const size = ref(10)
const total = ref(0)
const permTree = ref([])
const permissionsLoading = ref(false)
const permissionsReady = ref(false)
const permissionsError = ref('')
const permissionsChanged = ref(false)
const saving = ref(false)
const visible = ref(false)
const isEdit = ref(false)
const permTreeRef = ref(null)
const form = ref({ name: '', code: '', description: '', permissionIds: [] })
let editId = null
let latestListRequest = 0

watch([visible, permTree], async ([isVisible]) => {
  if (!isVisible) return
  await nextTick()
  permTreeRef.value?.setCheckedKeys(form.value.permissionIds)
})

function handleSizeChange(nextSize) {
  size.value = nextSize
  page.value = 1
  fetchRoles()
}

function changePage(nextPage) {
  if (page.value === nextPage) return
  page.value = nextPage
  fetchRoles()
}

async function fetchRoles() {
  const requestId = ++latestListRequest
  loading.value = true
  listError.value = ''
  try {
    const { data } = await axios.get('/api/v1/admin/roles', {
      params: { page: page.value, size: size.value }
    })
    if (requestId !== latestListRequest) return
    if (data?.code !== 200) throw new Error(data?.message || '角色列表加载失败')
    roles.value = data.data?.records || []
    total.value = Number(data.data?.total) || roles.value.length
  } catch (error) {
    if (requestId !== latestListRequest) return
    roles.value = []
    listError.value = error.response?.data?.message || (axios.isAxiosError(error) ? '' : error.message) || '角色列表加载失败'
  } finally {
    if (requestId === latestListRequest) loading.value = false
  }
}

async function fetchPerms() {
  if (permissionsLoading.value) return
  permissionsLoading.value = true
  permissionsError.value = ''
  try {
    const { data } = await axios.get('/api/v1/admin/permissions')
    if (data?.code !== 200 || !Array.isArray(data.data)) {
      throw new Error(data?.message || '权限列表加载失败')
    }
    permTree.value = data.data
    permissionsReady.value = true
  } catch (error) {
    permissionsError.value = error.response?.data?.message || error.message || '权限列表加载失败'
  } finally {
    permissionsLoading.value = false
  }
}

function openCreate() {
  if (saving.value) return
  permissionsChanged.value = false
  isEdit.value = false; editId = null
  form.value = { name: '', code: '', description: '', permissionIds: [] }
  visible.value = true
}

function openEdit(row) {
  if (saving.value) return
  permissionsChanged.value = false
  isEdit.value = true; editId = row.id
  form.value = { name: row.name, code: row.code, description: row.description || '', permissionIds: row.permissionIds || [] }
  visible.value = true
}

async function save() {
  if (saving.value || !visible.value || !permissionsReady.value || !permTreeRef.value) return
  const editing = isEdit.value
  saving.value = true
  try {
    const permissionIds = permissionsChanged.value ? permTreeRef.value.getCheckedKeys() : form.value.permissionIds
    const payload = { ...form.value, permissionIds }
    const { data } = editing
      ? await axios.put(`/api/v1/admin/roles/${editId}`, payload)
      : await axios.post('/api/v1/admin/roles', payload)
    if (data?.code !== 200) throw new Error(data?.message || '保存角色失败')
    ElMessage.success(editing ? '更新成功' : '创建成功')
    visible.value = false
    fetchRoles()
  } catch (error) {
    ElMessage.error(error.response?.data?.message || error.message || '保存角色失败')
  } finally {
    saving.value = false
  }
}

async function doDelete(id) {
  try {
    const { data } = await axios.delete(`/api/v1/admin/roles/${id}`)
    if (data?.code !== 200) throw new Error(data?.message || '删除角色失败')
    fetchRoles()
  } catch (error) {
    ElMessage.error(error.response?.data?.message || (axios.isAxiosError(error) ? '' : error.message) || '删除角色失败')
  }
}

onMounted(() => { fetchRoles(); fetchPerms() })
</script>

<style scoped>
.toolbar { display: flex; justify-content: space-between; align-items: flex-start; margin-bottom: 20px; }
.page-desc { font-size: 13.5px; color: var(--text-muted); margin-top: 4px; }
.table-card { border-radius: var(--radius-lg); }
.list-error { display: flex; align-items: center; gap: 12px; padding: 18px 24px; }
.pagination-row { padding: 18px 24px; display: flex; justify-content: flex-end; border-top: 1px solid var(--border-subtle); background: var(--bg-card); }
</style>
