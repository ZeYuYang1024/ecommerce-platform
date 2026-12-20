<template>
  <div class="batch-ship-page">
    <el-card v-loading="submitting">
      <template #header><span>批量发货</span></template>

      <el-tabs v-model="inputMode">
        <el-tab-pane label="手动输入" name="manual">
          <el-input v-model="rawText" :disabled="sourceLocked" type="textarea" :rows="8"
            placeholder="每行一条：订单ID,物流公司ID,运单号,重量(克)&#10;例如：&#10;1001,1,SF1234567890,1500&#10;1002,2,YT9876543210,2000" />
        </el-tab-pane>
        <el-tab-pane label="上传文件" name="file">
          <el-upload ref="upload" :disabled="sourceLocked" :auto-upload="false" :on-change="handleFileChange" :on-remove="handleFileRemove" :limit="1" accept=".csv,.txt"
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
        <el-select v-model="defaultProviderId" :disabled="sourceLocked" placeholder="选择物流公司" clearable style="width: 220px;" @focus="loadProviders">
          <el-option v-for="p in providers" :key="p.id" :label="p.providerName" :value="p.id" />
        </el-select>
        <el-select v-model="defaultRoute" :disabled="sourceLocked" placeholder="批量选择发货方式" style="width: 220px" @focus="warehouses.ensureLoaded">
          <el-option label="自行发货" value="self" />
          <el-option v-for="warehouse in warehouses.managed" :key="warehouse.id"
            :label="warehouse.warehouseName + '（托管仓）'" :value="String(warehouse.id)" />
        </el-select>
        <el-button type="primary" :loading="parsing" :disabled="sourceLocked || currentSource.reading" @click="parseInput">解析数据</el-button>
        <span v-if="currentSource.reading" role="status">正在读取文件…</span>
      </div>
      <WarehouseOptionsStatus :source="warehouses" :managed="true" />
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
            <el-select :model-value="providerFor(row)" @update:model-value="row.providerId = $event"
              :disabled="submitting || !!row.unconfirmed" placeholder="选择" style="width: 150px;" @focus="loadProviders">
              <el-option v-for="p in providers" :key="p.id" :label="p.providerName" :value="p.id" />
            </el-select>
          </template>
        </el-table-column>
        <el-table-column label="发货方式" width="200">
          <template #default="{ row }">
            <el-select :model-value="routeFor(row)" @update:model-value="row.route = $event"
              :disabled="submitting || !!row.unconfirmed" placeholder="选择发货方式" @focus="warehouses.ensureLoaded">
              <el-option label="自行发货" value="self" />
              <el-option v-for="warehouse in warehouses.managed" :key="warehouse.id"
                :label="warehouse.warehouseName + '（托管仓）'" :value="String(warehouse.id)" />
            </el-select>
          </template>
        </el-table-column>
        <el-table-column prop="trackingNo" label="运单号" width="180">
          <template #default="{ row }">
            <el-input v-model="row.trackingNo" :disabled="submitting || !!row.unconfirmed" placeholder="运单号" size="small" />
          </template>
        </el-table-column>
        <el-table-column prop="packageWeight" label="重量(克)" width="120">
          <template #default="{ row }">
            <el-input v-model.trim="row.packageWeight" :disabled="submitting || !!row.unconfirmed" inputmode="numeric" size="small" />
          </template>
        </el-table-column>
        <el-table-column label="操作" width="80">
          <template #default="{ row, $index }">
            <el-button :disabled="submitting || !!row.unconfirmed" type="danger" size="small" text @click="parsedItems.splice($index, 1)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>

      <div style="margin-top: 16px; display: flex; gap: 12px;">
        <el-button type="success" :loading="submitting" @click="submitBatch">提交批量发货</el-button>
        <el-button :disabled="sourceLocked" @click="parsedItems = []; results = null">清空</el-button>
      </div>
    </el-card>

    <el-card v-if="results" style="margin-top: 16px;">
      <template #header><span>提交结果</span></template>
      <el-alert :type="results.errors.length ? 'warning' : 'success'" :closable="false" show-icon>
        <template #title>
          已发货 {{ results.dispatchedCount }} 条，待出库 {{ results.pendingCount }} 条{{ results.errorCount ? `，失败 ${results.errorCount} 条` : '' }}{{ results.unknownCount ? `，待确认 ${results.unknownCount} 条` : '' }}
        </template>
      </el-alert>
      <p v-if="results.unknownCount">
        待确认行已锁定，可原样重试。请先人工核实原请求未生效，再重新发货。
        <router-link :to="{ name: 'LogisticsShipping' }" target="_blank" rel="noopener">核对发货单</router-link>
      </p>
      <el-table v-if="results.errors.length > 0" :data="results.errors" style="margin-top: 12px;" stripe>
        <el-table-column prop="lineNumber" label="行号" width="65" />
        <el-table-column prop="orderId" label="订单ID" width="120" />
        <el-table-column prop="reason" label="未确认或失败原因" />
      </el-table>
    </el-card>
  </div>
</template>

<script setup>
import { computed, ref, shallowRef } from 'vue'
import { ElMessage, ElUpload } from 'element-plus'
import { UploadFilled } from '@element-plus/icons-vue'
import axios from 'axios'
import { newShippingRequestId, postShipping, shipmentOutcome, useWarehouseOptions, WarehouseOptionsStatus } from '@/utils/warehouseOptions'
import { isPositiveLongId } from '@/utils/ids'

const inputMode = ref('manual')
const upload = ref(null)
let manualText = ''
// 每次编辑或选择文件都替换来源，即使文本相同，旧的读取、解析结果也不能复用。
const currentSource = shallowRef({ text: manualText })
const rawText = computed({
  get: () => currentSource.value.text,
  set: text => {
    manualText = text
    currentSource.value = { text }
  }
})
const defaultProviderId = ref(null)
const defaultRoute = ref(null)
const providerFor = item => item.providerId ?? defaultProviderId.value
const routeFor = item => item.route ?? defaultRoute.value
const warehouses = useWarehouseOptions({ lazy: true })
const parsedItems = ref([])
const parsedSource = shallowRef(null)
const isCurrentPreview = computed(() => parsedSource.value === currentSource.value)
const parseErrors = ref([])
const parsing = ref(false)
const providers = ref([])
const results = ref(null)
const submitting = ref(false)
const sourceLocked = computed(() => submitting.value || parsedItems.value.some(item => item.unconfirmed))

const loadProviders = async () => {
  if (providers.value.length > 0) return
  try {
    const { data } = await axios.get('/api/v1/admin/logistics/providers/all')
    if (data.code === 200) providers.value = data.data || []
  } catch { /* ignore */ }
}

const handleFileChange = (file) => {
  if (sourceLocked.value) return
  const pending = { fileUid: file.uid, text: manualText, reading: true }
  currentSource.value = pending
  const reader = new FileReader()
  reader.onload = () => {
    if (currentSource.value !== pending) return
    currentSource.value = { fileUid: file.uid, text: reader.result }
    inputMode.value = 'manual'
  }
  const readFailed = () => {
    if (currentSource.value !== pending) return
    currentSource.value = { text: manualText }
    upload.value?.clearFiles()
    ElMessage.error('文件读取失败，请重新上传或使用手动草稿重新解析')
  }
  reader.onerror = reader.onabort = readFailed
  try {
    reader.readAsText(file.raw)
  } catch {
    readFailed()
  }
}

const handleFileRemove = (file) => {
  if (sourceLocked.value) return
  if (currentSource.value.fileUid === file.uid) currentSource.value = { text: manualText }
  if (parsedSource.value?.fileUid === file.uid) {
    parsedSource.value = null
    parsedItems.value = []
    parseErrors.value = []
  }
}

const parseInput = async () => {
  const source = currentSource.value
  if (parsing.value || sourceLocked.value || source.reading) return
  parsing.value = true
  try {
    await loadProviders()
    if (source !== currentSource.value) return
    const items = []
    const errors = []
    source.text.split('\n').forEach((line, index) => {
      if (!line.trim()) return
      const parts = line.split(/[,\t]/).map(field => field.trim())
      const [orderId, providerId, trackingNo, weight] = parts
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
        providerId: providerId
          ? providers.value.find(provider => String(provider.id) === providerId)?.id ?? providerId
          : null,
        route: null,
        clientRequestId: newShippingRequestId(),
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

  const invalid = parsedItems.value.filter(item => !isPositiveLongId(providerFor(item)) || !item.trackingNo.trim() || !routeFor(item)
    || !validWeight(item.packageWeight))
  if (invalid.length > 0) {
    ElMessage.error(`请检查第 ${invalid.map(item => item.lineNumber).join('、')} 行的物流公司、发货方式、运单号和重量`)
    return
  }

  const submittedItems = parsedItems.value
  const items = submittedItems.map(item => item.unconfirmed ?? {
    clientRequestId: item.clientRequestId,
    orderId: item.orderId,
    providerId: providerFor(item),
    trackingNo: item.trackingNo.trim(),
    packageWeight: Number(item.packageWeight),
    warehouseId: routeFor(item) === 'self' ? null : routeFor(item)
  })
  submitting.value = true
  try {
    const { result, rejection } = await postShipping({ items }, true)
    if (rejection) {
      ElMessage.error(rejection)
      return
    }
    const remaining = []
    const errors = []
    let dispatchedCount = 0
    let pendingCount = 0
    let unknownCount = 0
    submittedItems.forEach((item, index) => {
      const shipment = Array.isArray(result) ? result[index] : null
      const request = items[index]
      const { status, message } = shipmentOutcome(request, shipment)
      if (status === 'pending' || status === 'dispatched') {
        if (status === 'pending') pendingCount++
        else dispatchedCount++
        return
      }
      // 批量接口可能在查询幂等键前读取订单快照失败，不能据此判定原请求未生效。
      const orderError = !shipment?.id && shipment?.shippingStatus == null && shipment?.outboundError
        && String(shipment.orderId) === String(request.orderId)
      const editable = (orderError && !item.unconfirmed) || status === 'cancelled'
      if (!editable) unknownCount++
      let reason = orderError ? shipment.outboundError : message
      if (orderError && item.unconfirmed) reason += '（原请求结果待确认，请人工核实）'
      const clientRequestId = status === 'cancelled' ? newShippingRequestId() : item.clientRequestId
      remaining.push({ ...item, clientRequestId, unconfirmed: editable ? null : request })
      errors.push({ lineNumber: item.lineNumber, orderId: item.orderId, reason })
    })
    parsedItems.value = remaining
    results.value = {
      dispatchedCount, pendingCount, unknownCount, errorCount: errors.length - unknownCount, errors
    }
    const acceptedCount = dispatchedCount + pendingCount
    if (!errors.length) ElMessage.success(`已接收 ${acceptedCount} 条发货请求`)
    else if (unknownCount) ElMessage.warning('部分发货结果待确认，已锁定对应行，请原样重试或核对发货单')
    else ElMessage.warning(`成功 ${acceptedCount} 条，失败 ${errors.length} 条`)
  } finally {
    submitting.value = false
  }
}
</script>
