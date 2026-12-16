import axios from 'axios'

export async function auditMerchant(id, action, comment, token) {
  const merchantId = String(id)
  // 全局拦截器从共享存储读取令牌，两个写请求发送前都要核对实际身份。
  const transformRequest = [
    (body, headers) => {
      if (!token || localStorage.getItem('token') !== token || headers.get('Authorization') !== `Bearer ${token}`) {
        throw new axios.CanceledError('登录身份已变更，请刷新页面后重新审核')
      }
      return body
    },
    ...axios.defaults.transformRequest
  ]
  const { data } = await axios.put(`/api/v1/admin/merchants/${encodeURIComponent(merchantId)}/audit`,
    { action, comment }, { transformRequest })
  if (data?.code !== 200) throw new Error(data?.message || '审核提交失败')
  const merchant = data.data
  if (action !== 1) return { merchant }

  if (merchant?.status !== 1 || String(merchant.id) !== merchantId) {
    return { warning: '审核返回的商家信息不匹配，请核对审核结果和账号权限' }
  }

  // 旧版异步开户只创建账号，通过幂等接口补齐角色。并发插入可能返回 500，限重试开户一次。
  const provision = () => axios.post('/api/v1/admin/merchant-account', { merchantId }, {
    timeout: 5000, transformRequest
  })
  try {
    const { data: account } = await provision().catch(error => {
      if (error.response?.status !== 500) throw error
      return provision()
    })
    if (account?.code !== 200) throw new Error(account?.message)
    return { merchant }
  } catch {
    return { merchant, warning: '审核已通过，暂时无法确认商家账号权限，请稍后核实' }
  }
}
