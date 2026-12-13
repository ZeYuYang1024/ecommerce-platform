<template>
  <div class="batch-ship-page">
    <el-card v-loading="submitting">
      <template #header><span>批量发货</span></template>

      <el-tabs v-model="inputMode">
        <el-tab-pane label="手动输入" name="manual">
          <el-input v-model="rawText" type="textarea" :rows="8"
            placeholder="每行一条：订单ID,物流公司ID,运单号,重量(克)&#10;例如：&#10;1001,1,SF1234567890,1500&#10;1002,2,YT9876543210,2000" />
        </el-tab-pane>
        <el-tab-pane label="上传文件" name="file">
          <el-upload :auto-upload="false" :on-change="handleFileChange" :on-remove="handleFileRemove" :limit="1" accept=".csv,.txt"
            drag>
            <el-icon class="el-icon--upload"><UploadFilled /></el-icon>
            <div class="el-upload__text">拖拽文件到此处或点击上传</div>
            <template #tip>
              <div class="el-upload__tip">支持 CSV/TXT 格式，每行：订单ID,物流公司ID,运单号,重量(克)</div>
            </template>
          </el-upload>
        </el-tab-pane>
      </el-tabs>

      <div style="margin-top: 12px; display: flex; gap: 16px; align-items: center;">
        <span>默认物流公司：</span>
        <el-select v-model="defaultProviderId" placeholder="选择物流公司" clearable style="width: 220px;" @focus="loadProviders">
          <el-option v-for="p in providers" :key="p.id" :label="p.providerName" :value="p.id" />
        </el-select>
        <el-select v-model="defaultRoute" placeholder="批量选择发货方式" style="width: 220px" @focus="loadWarehouses">
          <el-option label="自行发货" value="self" />
          <el-option v-for="warehouse in warehouses" :key="warehouse.id"
            :label="warehouse.warehouseName + '（托管仓）'" :value="String(warehouse.id)" />
        </el-select>
        <el-button type="primary" :loading="parsing" @click="parseInput">解析数据</el-button>
      </div>
      <div v-if="parseErrors.length && isCurrentPreview" role="alert" style="margin-top: 12px; color: var(--el-color-danger);">
        <p>请修正以下行后重新解析</p>
        <ul>
          <li v-for="error in parseErrors" :key="error">{{ error }}</li>
        </ul>
      </div>
    </el-card>

    <el-card v-if="parsedItems.length > 0 && isCurrentPreview" v-loading="submitting" style="margin-top: 16px;">
      <template #header>
        <span>预览数据</span>
        <span style="margin-left: 8px; color: #909399; font-size: 13px;">共 {{ parsedItems.length }} 条</span>
      </template>

      <el-table :data="parsedItems" stripe max-height="400">
        <el-table-column prop="lineNumber" label="行号" width="65" />
        <el-table-column prop="orderId" label="订单ID" width="120" />
        <el-table-column label="物流公司" width="180">
          <template #default="{ row }">
            <el-select v-model="row.providerId" placeholder="选择" style="width: 150px;" @focus="loadProviders">
              <el-option v-for="p in providers" :key="p.id" :label="p.providerName" :value="p.id" />
            </el-select>
          </template>
        </el-table-column>
        <el-table-column label="发货方式" width="200">
          <template #default="{ row }">
            <el-select v-model="row.route" placeholder="选择发货方式" @focus="loadWarehouses">
              <el-option label="自行发货" value="self" />
              <el-option v-for="warehouse in warehouses" :key="warehouse.id"
                :label="warehouse.warehouseName + '（托管仓）'" :value="String(warehouse.id)" />
            </el-select>
          </template>
        </el-table-column>
        <el-table-column prop="trackingNo" label="运单号" width="180">
          <template #default="{ row }">
            <el-input v-model="row.trackingNo" placeholder="运单号" size="small" />
          </template>
        </el-table-column>
        <el-table-column prop="packageWeight" label="重量(克)" width="120">
          <template #default="{ row }">
            <el-input v-model.trim="row.packageWeight" inputmode="numeric" size="small" />
          </template>
        </el-table-column>
        <el-table-column label="操作" width="80">
          <template #default="{ $index }">
            <el-button type="danger" size="small" text @click="parsedItems.splice($index, 1)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>

      <div style="margin-top: 16px; display: flex; gap: 12px;">
        <el-button type="success" :loading="submitting" @click="submitBatch">提交批量发货</el-button>
        <el-button @click="parsedItems = []; results = null">清空</el-button>
      </div>
    </el-card>

    <el-card v-if="results" style="margin-top: 16px;">
      <template #header><span>提交结果</span></template>
      <el-alert :type="results.errorCount > 0 ? 'warning' : 'success'" :closable="false" show-icon>
        <template #title>
          已发货 {{ results.dispatchedCount }} 条，待出库 {{ results.pendingCount }} 条{{ results.errorCount > 0 ? `，失败 ${results.errorCount} 条` : '' }}
        </template>
      </el-alert>
      <el-table v-if="results.errors.length > 0" :data="results.errors" style="margin-top: 12px;" stripe>
        <el-table-column prop="lineNumber" label="行号" width="65" />
        <el-table-column prop="orderId" label="订单ID" width="120" />
        <el-table-column prop="reason" label="失败原因" />
      </el-table>
    </el-card>
  </div>
</template>

<script setup>
import { computed, ref } from 'vue'
import { ElMessage, ElUpload } from 'element-plus'
import { UploadFilled } from '@element-plus/icons-vue'
import axios from 'axios'
import { isPositiveLongId } from '@/utils/ids'

const inputMode = ref('manual')
const manualText = ref('')
const importedText = ref(null)
let selectedFileUid = null
const rawText = computed({
  get: () => importedText.value?.text ?? manualText.value,
  set: text => {
    selectedFileUid = null
    manualText.value = text
    importedText.value = null
  }
})
const defaultProviderId = ref(null)
const defaultRoute = ref(null)
const warehouses = ref([])
const parsedItems = ref([])
const parsedSource = ref(null)
const currentFileUid = computed(() => importedText.value?.uid ?? null)
const isCurrentPreview = computed(() => parsedSource.value?.text === rawText.value
  && parsedSource.value.fileUid === currentFileUid.value)
const parseErrors = ref([])
const parsing = ref(false)
const providers = ref([])
const results = ref(null)
const submitting = ref(false)

const loadProviders = async () => {
  if (providers.value.length > 0) return
  try {
    const { data } = await axios.get('/api/v1/admin/logistics/providers/all')
    if (data.code === 200) providers.value = data.data || []
  } catch { /* ignore */ }
}

const loadWarehouses = async () => {
  if (warehouses.value.length > 0) return
  try {
    const { data } = await axios.get('/api/v1/admin/warehouses', { params: { size: 999 } })
    if (data.code !== 200) throw new Error(data.message)
    warehouses.value = (data.data?.records || []).filter(warehouse => warehouse.stockMode === 1 && warehouse.status === 1)
  } catch {
    ElMessage.warning('暂时无法加载托管仓，请稍后重试')
  }
}

const handleFileChange = (file) => {
  selectedFileUid = file.uid
  const reader = new FileReader()
  reader.onload = () => {
    if (selectedFileUid !== file.uid) return
    importedText.value = { uid: file.uid, text: reader.result }
    inputMode.value = 'manual'
  }
  reader.readAsText(file.raw)
}

const handleFileRemove = (file) => {
  if (selectedFileUid === file.uid) selectedFileUid = null
  if (currentFileUid.value === file.uid) importedText.value = null
  if (parsedSource.value?.fileUid === file.uid) {
    parsedSource.value = null
    parsedItems.value = []
    parseErrors.value = []
  }
}

const parseInput = async () => {
  if (parsing.value || submitting.value) return
  const source = { text: rawText.value, fileUid: currentFileUid.value }
  parsing.value = true
  try {
    await loadProviders()
    if (source.text !== rawText.value || source.fileUid !== currentFileUid.value) return
    const items = []
    const errors = []
    source.text.split('\n').forEach((line, index) => {
      if (!line.trim()) return
      const parts = line.split(/[,\t]/).map(field => field.trim())
      const [orderId, providerIdInput, trackingNo, weight] = parts
      const providerId = providerIdInput || defaultProviderId.value
      const packageWeight = weight || '0'
      const lineNumber = index + 1
      const problems = []
      if (parts.length < 3 || parts.length > 4) problems.push('应为 3 或 4 列')
      if (!isPositiveLongId(orderId)) problems.push('订单 ID 无效')
      if (providerId && !isPositiveLongId(providerId)) problems.push('物流公司 ID 无效')
      if (!trackingNo) problems.push('运单号不能为空')
      if (!validWeight(packageWeight)) problems.push('重量须为 0 到 2147483647 克的整数')
      if (problems.length) {
        errors.push(`第 ${lineNumber} 行：${problems.join('、')}`)
        return
      }
      items.push({
        lineNumber,
        orderId,
        providerId: providers.value.find(provider => String(provider.id) === String(providerId))?.id ?? providerId,
        route: defaultRoute.value,
        clientRequestId: Array.from(crypto.getRandomValues(new Uint8Array(16)), value => value.toString(16).padStart(2, '0')).join(''),
        trackingNo,
        packageWeight
      })
    })
    parsedSource.value = source
    parseErrors.value = errors
    parsedItems.value = errors.length ? [] : items
    results.value = null
    if (!errors.length && items.length) ElMessage.success(`解析完成，共 ${items.length} 条`)
    if (!errors.length && !items.length) ElMessage.warning('没有可解析的数据')
  } finally {
    parsing.value = false
  }
}

function validWeight(weight) {
  return /^\d+$/.test(weight) && Number(weight) <= 2147483647
}

const submitBatch = async () => {
  if (submitting.value || parsing.value || !isCurrentPreview.value) return
  if (parsedItems.value.length === 0) {
    ElMessage.warning('没有可提交的数据')
    return
  }

  const invalid = parsedItems.value.filter(item => !item.providerId || !item.trackingNo.trim() || !item.route
    || !validWeight(item.packageWeight))
  if (invalid.length > 0) {
    ElMessage.error(`请检查第 ${invalid.map(item => item.lineNumber).join('、')} 行的物流公司、发货方式、运单号和重量`)
    return
  }

  submitting.value = true
  try {
    const submittedItems = parsedItems.value
    const { data } = await axios.post('/api/v1/admin/logistics/shipping/batch', {
      items: submittedItems.map(({ route, lineNumber, packageWeight, trackingNo, ...item }) => ({
        ...item, trackingNo: trackingNo.trim(), packageWeight: Number(packageWeight),
        warehouseId: route === 'self' ? null : route
      }))
    })
    if (data.code === 200) {
      const list = data.data || []
      const failedItems = []
      const errors = []
      let dispatchedCount = 0
      let pendingCount = 0
      submittedItems.forEach((item, index) => {
        const result = list[index]
        if (result?.id) {
          if (result.shippingStatus === 0) pendingCount++
          else dispatchedCount++
        } else {
          failedItems.push(item)
          errors.push({
            lineNumber: item.lineNumber,
            orderId: item.orderId,
            reason: result?.outboundError || '发货失败，请检查参数'
          })
        }
      })
      if (parsedItems.value === submittedItems) parsedItems.value = failedItems
      results.value = {
        dispatchedCount,
        pendingCount,
        errorCount: errors.length,
        errors
      }
      const acceptedCount = dispatchedCount + pendingCount
      if (errors.length === 0) {
        ElMessage.success(`已接收 ${acceptedCount} 条发货请求`)
      } else {
        ElMessage.warning(`成功 ${acceptedCount} 条，失败 ${errors.length} 条`)
      }
    } else {
      ElMessage.error(data.message || '提交失败')
    }
  } catch (e) {
    ElMessage.error('批量发货请求失败')
  } finally {
    submitting.value = false
  }
}
</script>
