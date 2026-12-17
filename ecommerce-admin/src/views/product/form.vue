<template>
  <div class="product-form">
    <div class="form-header">
      <el-button text @click="$router.back()" class="back-btn">
        <el-icon><ArrowLeft /></el-icon> 返回
      </el-button>
      <h2>{{ isEdit ? '编辑商品' : '新增商品' }}</h2>
    </div>

    <el-card v-if="loadingProduct" shadow="never" role="status">商品资料加载中…</el-card>
    <el-alert v-else-if="productLoadError" :title="productLoadError" type="error" :closable="false" show-icon>
      <el-button text type="primary" @click="loadProduct">重新加载</el-button>
    </el-alert>
    <div v-else class="form-body">
      <el-card shadow="never" class="form-card">
        <template #header><span class="card-title">基本信息</span></template>
        <el-form label-position="top">
          <div class="form-grid-2">
            <el-form-item label="商品名称" required>
              <el-input v-model="form.spu.name" placeholder="请输入商品名称" size="large" />
            </el-form-item>
            <el-form-item label="商品分类" required>
              <el-tree-select
                v-model="form.spu.categoryId"
                :data="categories"
                :props="{ children: 'children', label: 'name', value: 'id' }"
                :placeholder="loadingCategories ? '商品分类加载中…' : '请选择分类'"
                :disabled="loadingCategories || categoryLoadFailed"
                check-strictly
                style="width: 100%"
              />
              <div v-if="categoryLoadFailed">
                <span role="alert">商品分类加载失败</span>
                <el-button type="primary" link :loading="loadingCategories" @click="loadCategories">重试加载分类</el-button>
              </div>
            </el-form-item>
          </div>

          <el-form-item label="品牌">
            <el-select v-model="form.spu.brandId" filterable remote clearable :value-on-clear="null"
              :remote-method="loadBrands" :loading="loadingBrands" placeholder="搜索已审核品牌">
              <template v-if="brandError" #empty>
                <span role="alert">{{ brandError }}</span>
                <el-button link type="primary" @mousedown.prevent @click.stop="loadBrands(brandKeyword)">重试加载品牌</el-button>
              </template>
              <el-option v-if="!brandError && originalBrandId && !brands.some(brand => brand.id === originalBrandId)"
                :value="originalBrandId" :label="`原关联品牌 ${originalBrandId}`" :disabled="form.spu.brandId !== originalBrandId" />
              <el-option v-for="brand in brands" :key="brand.id" :value="brand.id" :label="brand.name" />
            </el-select>
          </el-form-item>

          <el-form-item label="商品主图">
            <div class="upload-zone">
              <div v-if="form.spu.mainImage" class="upload-preview">
                <img :src="imageUrl(form.spu.mainImage)" />
                <div class="preview-overlay">
                  <el-button circle size="small" type="danger" @click="form.spu.mainImage = ''">
                    <el-icon><Delete /></el-icon>
                  </el-button>
                </div>
              </div>
              <el-upload
                v-else
                class="upload-box"
                :http-request="({ file }) => uploadImage(file, form.spu, 'mainImage')"
                :show-file-list="false"
                :before-upload="beforeUpload"
                :disabled="saving || uploadingTargets.has(form.spu)"
                accept="image/*"
                drag
              >
                <el-icon :size="32" class="upload-icon"><Plus /></el-icon>
                <span class="upload-text">拖拽图片到这里，或点击上传</span>
                <span class="upload-hint">支持 JPG / PNG / WebP，最大 10MB</span>
              </el-upload>
            </div>
          </el-form-item>

          <el-form-item label="商品简介">
            <el-input v-model="form.spu.description" type="textarea" :rows="2" placeholder="请输入商品简介" />
          </el-form-item>
          <el-form-item label="商品详情">
            <el-input
              v-model="form.spu.detail"
              type="textarea"
              :rows="4"
              placeholder="请输入商品详情描述，支持 HTML"
            />
          </el-form-item>
        </el-form>
      </el-card>

      <el-card shadow="never" class="form-card">
        <template #header>
          <div class="sku-card-header">
            <span class="card-title">SKU 规格</span>
            <el-button size="small" type="primary" plain @click="addSku">
              <el-icon><Plus /></el-icon> 添加 SKU
            </el-button>
          </div>
        </template>

        <div class="sku-list">
          <div v-for="(sku, idx) in form.skus" :key="sku.formKey" class="sku-block">
            <div class="sku-block-header">
              <span class="sku-num">SKU #{{ idx + 1 }}</span>
              <el-button
                v-if="form.skus.length > 1"
                text
                type="danger"
                size="small"
                @click="form.skus.splice(idx, 1)"
              >
                移除
              </el-button>
            </div>

            <div class="sku-fields">
              <div class="sku-upload-area">
                <span class="sku-field-label">图片</span>
                <div v-if="sku.image" class="sku-img-preview">
                  <img :src="imageUrl(sku.image)" />
                  <el-button circle size="small" type="danger" class="img-remove" @click="sku.image = ''">
                    <el-icon :size="12"><Close /></el-icon>
                  </el-button>
                </div>
                <el-upload
                  v-else
                  class="sku-upload-box"
                  :http-request="({ file }) => uploadImage(file, sku, 'image')"
                  :show-file-list="false"
                  :before-upload="beforeUpload"
                  :disabled="saving || uploadingTargets.has(sku)"
                  accept="image/*"
                >
                  <el-icon :size="20"><Plus /></el-icon>
                </el-upload>
              </div>

              <div class="spec-area">
                <span class="sku-field-label">规格属性</span>
                <div class="spec-pairs">
                  <div v-for="(pair, pi) in sku.specPairs" :key="pi" class="spec-row">
                    <el-input
                      v-model="pair.key"
                      placeholder="属性名"
                      class="spec-key"
                      size="small"
                    />
                    <span class="spec-sep">:</span>
                    <el-input
                      v-model="pair.value"
                      placeholder="属性值"
                      class="spec-val"
                      size="small"
                    />
                    <el-button
                      v-if="sku.specPairs.length > 1"
                      text
                      type="danger"
                      size="small"
                      @click="sku.specPairs.splice(pi, 1)"
                    >
                      <el-icon><Delete /></el-icon>
                    </el-button>
                  </div>
                </div>
                <el-button text type="primary" size="small" @click="addSpecPair(idx)">
                  <el-icon><Plus /></el-icon> 添加属性
                </el-button>
              </div>

              <el-input v-model="sku.name" placeholder="SKU 名称，例如 128GB 黑色" class="sku-name" />

              <div class="price-row">
                <el-input v-model="sku.price" placeholder="售价" inputmode="decimal" aria-required="true" class="price-inp">
                  <template #prepend>售价</template>
                </el-input>
                <el-input v-model="sku.originalPrice" placeholder="原价" inputmode="decimal" class="price-inp">
                  <template #prepend>原价</template>
                </el-input>
              </div>
            </div>
          </div>
        </div>
      </el-card>

      <div class="submit-bar">
        <el-button type="primary" size="large" @click="submit" :loading="saving" :disabled="uploadingImages">
          {{ isEdit ? '保存修改' : '创建商品' }}
        </el-button>
        <el-button size="large" @click="$router.back()">取消</el-button>
        <span v-if="uploadingImages" role="status">图片上传中…</span>
      </div>
    </div>
  </div>
</template>

<script setup>
import { computed, ref, reactive, onMounted, onUnmounted, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElTreeSelect, ElUpload } from 'element-plus'
import axios from 'axios'
import { resolveImageUrl, resolveImageUrls } from '@/utils/image'

const route = useRoute()
const router = useRouter()
const isEdit = computed(() => !!route.params.id)
const isMerchantMode = computed(() => route.path.startsWith('/merchant/products'))
const productBaseUrl = computed(() => (isMerchantMode.value ? '/api/v1/admin/merchant/products' : '/api/v1/admin/products'))
const detailUrl = computed(() => (isMerchantMode.value ? `/api/v1/admin/merchant/products/${route.params.id}` : `/api/v1/admin/products/${route.params.id}`))
const listRoute = computed(() => (isMerchantMode.value ? '/merchant/products' : '/products'))
const saving = ref(false)
const loadingProduct = ref(false)
const productLoadError = ref('')
let productVersion = 0
const categories = ref([])
const loadingCategories = ref(false)
const categoryLoadFailed = ref(false)
const brands = ref([])
const originalBrandId = ref(null)
const loadingBrands = ref(false)
const brandKeyword = ref('')
const brandError = ref('')
let brandRequest = 0

async function loadBrands(keyword = '') {
  const version = ++brandRequest
  brandKeyword.value = keyword
  brandError.value = ''
  brands.value = []
  loadingBrands.value = true
  try {
    const { data } = await axios.get(`${productBaseUrl.value}/brand-options`, { params: { keyword } })
    if (version !== brandRequest) return
    if (data?.code !== 200 || !Array.isArray(data.data)) throw new Error(data?.message || '品牌加载失败')
    brands.value = data.data
  } catch (error) {
    if (version !== brandRequest) return
    brandError.value = error.response?.data?.message || (axios.isAxiosError(error) ? '' : error.message) || '品牌加载失败'
  } finally {
    if (version === brandRequest) loadingBrands.value = false
  }
}
const imageMap = ref({})

const emptyProduct = () => ({ name: '', categoryId: null, mainImage: '', description: '', detail: '', images: '', brandId: null })
const form = reactive({
  spu: emptyProduct(),
  skus: []
})
const uploadingTargets = reactive(new Set())
const uploadingImages = computed(() => uploadingTargets.has(form.spu) || form.skus.some(sku => uploadingTargets.has(sku)))
let nextSkuKey = 0

function emptySku() {
  return { formKey: ++nextSkuKey, name: '', specPairs: [{ key: '', value: '' }], price: '', originalPrice: '', image: '' }
}

function addSku() {
  form.skus.push(emptySku())
}

function addSpecPair(idx) {
  form.skus[idx].specPairs.push({ key: '', value: '' })
}

async function uploadImage(file, target, field) {
  const version = productVersion
  const isCurrentTarget = () => version === productVersion && (target === form.spu || form.skus.includes(target))
  if (saving.value || uploadingTargets.has(target) || !isCurrentTarget()) return

  uploadingTargets.add(target)
  try {
    const formData = new FormData()
    formData.append('file', file)
    const { data: uploadRes } = await axios.post('/api/v1/files/upload', formData, {
      headers: { 'Content-Type': 'multipart/form-data' }
    })
    if (uploadRes?.code !== 200) {
      throw new Error(uploadRes?.message || '图片上传失败')
    }
    const objectName = uploadRes.data
    if (typeof objectName !== 'string' || !objectName.trim()) throw new Error('图片上传失败')
    if (isCurrentTarget()) {
      // 表单保存对象名，预览使用文件服务解析后的地址。
      target[field] = objectName
      void resolveImageUrl(objectName).then(url => {
        if (isCurrentTarget()) imageMap.value = { ...imageMap.value, [objectName]: url }
      })
    }
    return objectName
  } catch (error) {
    if (isCurrentTarget()) {
      const message = axios.isAxiosError(error) ? error.response?.data?.message : error.message
      ElMessage.error(message || '图片上传失败')
    }
    throw error
  } finally {
    uploadingTargets.delete(target)
  }
}

const ALLOWED_IMG_TYPES = ['image/jpeg', 'image/png', 'image/gif', 'image/webp', 'image/bmp', 'image/avif']
const MAX_IMAGE_BYTES = 10 * 1024 * 1024

function beforeUpload(file) {
  if (!ALLOWED_IMG_TYPES.includes(file.type)) {
    ElMessage.error('仅支持 JPG / PNG / GIF / WebP / BMP / AVIF 图片')
    return false
  }
  if (file.size > MAX_IMAGE_BYTES) {
    ElMessage.error('图片大小不能超过 10MB')
    return false
  }
  return true
}

function imageUrl(objectName) {
  if (!objectName) return ''
  return imageMap.value[objectName] || ''
}

async function loadCategories() {
  if (loadingCategories.value) return
  loadingCategories.value = true
  try {
    const { data } = await axios.get('/api/v1/categories')
    categoryLoadFailed.value = data?.code !== 200 || !Array.isArray(data.data)
    if (!categoryLoadFailed.value) categories.value = data.data
  } catch {
    categoryLoadFailed.value = true
  } finally {
    loadingCategories.value = false
  }
}

onMounted(loadCategories)

function hasSpecInput({ key, value }) {
  return key.trim() !== '' || (value != null && (typeof value !== 'string' || value.trim() !== ''))
}

function loadSpec(raw) {
  let spec = raw
  if (typeof raw === 'string') {
    try { spec = JSON.parse(raw) } catch { /* 历史文本规格保留原值 */ }
  }
  const isObject = spec !== null && typeof spec === 'object' && !Array.isArray(spec)
  const pairs = isObject ? Object.entries(spec).map(([key, value]) => ({ key, value })) : []
  return {
    originalSpec: isObject && typeof raw !== 'string' ? JSON.stringify(raw) : raw,
    // 加载和保存时都忽略空白行，避免将未编辑的历史规格误判为已修改。
    originalPairs: JSON.stringify(pairs.filter(hasSpecInput)),
    specPairs: pairs.length ? pairs : [{ key: '', value: '' }]
  }
}

async function loadProduct() {
  const version = ++productVersion
  const editing = isEdit.value
  loadingProduct.value = editing
  productLoadError.value = ''
  saving.value = false
  brandRequest++
  brands.value = []
  brandError.value = ''
  loadingBrands.value = false
  originalBrandId.value = null
  imageMap.value = {}
  form.spu = emptyProduct()
  form.skus = editing ? [] : [emptySku()]
  if (!editing) return

  try {
    const { data } = await axios.get(detailUrl.value)
    if (version !== productVersion) return
    if (data?.code !== 200) throw new Error(data?.message || '商品资料加载失败')
    const { spu, skus } = data?.data || {}
    if (!spu || !Array.isArray(skus) || skus.some(sku => sku?.id == null)) {
      throw new Error('商品资料加载失败')
    }
    originalBrandId.value = spu.brandId ?? null
    form.spu = {
      name: spu.name || '', categoryId: spu.categoryId ?? null, mainImage: spu.mainImage || '',
      description: spu.description || '', detail: spu.detail || '', images: spu.images || '', brandId: spu.brandId ?? null
    }
    form.skus = skus.map(sku => ({
      formKey: ++nextSkuKey,
      id: sku.id,
      name: sku.name || '',
      ...loadSpec(sku.spec),
      price: sku.price ?? '',
      originalPrice: sku.originalPrice ?? '',
      image: sku.image || ''
    }))
    void resolveImageUrls([spu.mainImage, ...skus.map(sku => sku.image)]).then(images => {
      if (version === productVersion) imageMap.value = { ...images, ...imageMap.value }
    })
  } catch (error) {
    if (version === productVersion) productLoadError.value = error.response?.data?.message || error.message || '商品资料加载失败'
  } finally {
    if (version === productVersion) loadingProduct.value = false
  }
}

watch(detailUrl, loadProduct, { immediate: true, flush: 'sync' })
onUnmounted(() => {
  productVersion++
  brandRequest++
})

function isEmptyPrice(price) {
  return price == null || price === ''
}

function priceError(price, label) {
  if (Number(price) < 0) return `${label}不能为负数`
  // 按输入文本检查 DECIMAL(10,2)，避免浮点转换抹去多余的小数位。
  const text = String(price)
  const [integer, fraction = ''] = text.split('.')
  if (!/^(?:\d+(?:\.\d*)?|\.\d+)$/.test(text) ||
      integer.replace(/^0+/, '').length > 8 || /[1-9]/.test(fraction.slice(2))) {
    return `${label}应在 0 到 99999999.99 之间，最多保留两位小数`
  }
}

function buildSku(sku, index) {
  const label = `SKU #${index + 1}`
  if (isEmptyPrice(sku.price)) return { error: `请输入 ${label} 的售价` }
  const error = priceError(sku.price, `${label} 的售价`) ||
    (!isEmptyPrice(sku.originalPrice) && priceError(sku.originalPrice, `${label} 的原价`))
  if (error) return { error }

  const spec = Object.create(null)
  const populatedPairs = []
  for (const [i, pair] of sku.specPairs.entries()) {
    if (!hasSpecInput(pair)) continue
    const key = pair.key.trim()
    if (!key) return { error: `请输入 ${label} 第 ${i + 1} 行的属性名` }
    if (Object.hasOwn(spec, key)) return { error: `${label} 第 ${i + 1} 行属性名“${key}”重复` }
    populatedPairs.push(pair)
    spec[key] = typeof pair.value === 'string' ? pair.value.trim() : pair.value
  }

  return { data: {
    id: sku.id,
    name: sku.name,
    spec: sku.originalSpec !== undefined && sku.originalPairs === JSON.stringify(populatedPairs)
      ? sku.originalSpec : JSON.stringify(spec),
    price: sku.price,
    originalPrice: isEmptyPrice(sku.originalPrice) ? null : sku.originalPrice,
    image: sku.image
  } }
}

async function submit() {
  if (saving.value || uploadingImages.value || loadingProduct.value || productLoadError.value) return
  if (!form.spu.name.trim()) return ElMessage.warning('请输入商品名称')
  if (form.spu.categoryId == null || form.spu.categoryId === '') return ElMessage.warning('请选择商品分类')
  if (!form.skus.length) return ElMessage.warning('商品至少需要一个 SKU')
  const skus = []
  for (const [index, sku] of form.skus.entries()) {
    const { error, data } = buildSku(sku, index)
    if (error) return ElMessage.warning(error)
    skus.push(data)
  }

  const version = productVersion
  saving.value = true
  try {
    const payload = {
      spu: {
        name: form.spu.name,
        categoryId: form.spu.categoryId,
        brandId: form.spu.brandId,
        description: form.spu.description,
        mainImage: form.spu.mainImage,
        images: form.spu.images,
        detail: form.spu.detail
      },
      skus
    }

    const { data } = isEdit.value
      ? await axios.put(`${productBaseUrl.value}/${route.params.id}`, { ...payload.spu, skus: payload.skus, clearBrand: Boolean(originalBrandId.value && !form.spu.brandId) })
      : await axios.post(productBaseUrl.value, payload)
    if (version !== productVersion) return
    if (data?.code !== 200) throw new Error(data?.message || '保存失败')
    ElMessage.success(isEdit.value ? '保存成功' : '创建成功')
    router.push(listRoute.value)
  } catch (e) {
    if (version === productVersion) ElMessage.error(e.response?.data?.message || e.message || '保存失败')
  } finally {
    if (version === productVersion) saving.value = false
  }
}
</script>

<style scoped>
.product-form { max-width: 860px; }
.form-header {
  display: flex;
  align-items: center;
  gap: 16px;
  margin-bottom: 24px;
}
.form-header h2 {
  font-size: 22px;
  font-weight: 800;
  color: var(--text-primary);
  letter-spacing: -0.02em;
}
.back-btn {
  border: none !important;
  color: var(--text-secondary) !important;
}
.back-btn:hover { color: var(--accent) !important; background: transparent !important; }

.form-body { display: flex; flex-direction: column; gap: 20px; }

.form-card { border-radius: var(--radius-xl) !important; }
.card-title { font-size: 15px; font-weight: 700; color: var(--text-primary); }

.form-grid-2 {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 0 24px;
}

.upload-zone { position: relative; }
.upload-preview {
  position: relative;
  display: inline-block;
  border-radius: var(--radius-xl);
  overflow: hidden;
}
.upload-preview img {
  max-width: 240px;
  max-height: 240px;
  object-fit: cover;
  display: block;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-xl);
}
.preview-overlay {
  position: absolute;
  top: 8px;
  right: 8px;
  opacity: 0;
  transition: opacity var(--transition-fast);
}
.upload-preview:hover .preview-overlay { opacity: 1; }

.upload-box {
  border: 2px dashed var(--border-default) !important;
  border-radius: var(--radius-xl) !important;
  width: 240px;
  min-height: 160px;
  display: flex !important;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  transition: all var(--transition-fast);
}
.upload-box:hover {
  border-color: var(--accent) !important;
  background: var(--accent-glow);
}
.upload-box :deep(.el-upload-dragger) {
  background: transparent !important;
  border: none !important;
  width: 100%;
  min-height: 100%;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
}
.upload-icon { color: var(--text-muted); margin-bottom: 8px; }
.upload-text { font-size: 13px; color: var(--text-secondary); font-weight: 500; }
.upload-hint { font-size: 11px; color: var(--text-muted); margin-top: 4px; }

.sku-card-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
}
.sku-list { display: flex; flex-direction: column; gap: 16px; }
.sku-block {
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-lg);
  padding: 20px;
  transition: border-color var(--transition-fast);
}
.sku-block:hover { border-color: var(--border-default); }
.sku-block-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 16px;
}
.sku-num { font-weight: 700; font-size: 13px; color: var(--text-primary); }

.sku-fields { display: flex; flex-direction: column; gap: 12px; }
.sku-field-label {
  font-size: 11.5px;
  font-weight: 600;
  text-transform: uppercase;
  letter-spacing: 0.05em;
  color: var(--text-muted);
  margin-bottom: 6px;
  display: block;
}

.sku-upload-area { margin-bottom: 4px; }
.sku-img-preview {
  position: relative;
  display: inline-block;
  border-radius: var(--radius);
  overflow: hidden;
}
.sku-img-preview img {
  width: 72px;
  height: 72px;
  object-fit: cover;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius);
}
.img-remove {
  position: absolute;
  top: -4px;
  right: -4px;
  width: 20px !important;
  height: 20px !important;
  padding: 0 !important;
}
.sku-upload-box {
  width: 72px;
  height: 72px;
  border: 2px dashed var(--border-default) !important;
  border-radius: var(--radius) !important;
  display: flex !important;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  color: var(--text-muted);
  transition: all var(--transition-fast);
}
.sku-upload-box:hover {
  border-color: var(--accent) !important;
  color: var(--accent);
}

.spec-area { margin-bottom: 4px; }
.spec-pairs { display: flex; flex-direction: column; gap: 8px; }
.spec-row { display: flex; align-items: center; gap: 8px; }
.spec-key { width: 120px; }
.spec-sep { color: var(--text-muted); font-weight: 600; font-size: 16px; }
.spec-val { width: 160px; }

.sku-name { margin-bottom: 4px; }

.price-row { display: flex; gap: 10px; }
.price-inp { flex: 1; }

.submit-bar {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: 8px;
}
</style>
