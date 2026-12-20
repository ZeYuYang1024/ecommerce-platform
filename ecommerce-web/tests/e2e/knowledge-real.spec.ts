import { test, expect } from '@playwright/test'
import { registerBuyer } from '../liveGateway'

test.describe('Knowledge Page [REAL API]', () => {
  test.describe.configure({ timeout: 60000 })

  test('guest sees a login prompt before asking a question', async ({ page }) => {
    await page.goto('/knowledge')
    await expect(page.getByText('请先登录后再使用智能客服。')).toBeVisible()
    await expect(page.getByRole('link', { name: '去登录' })).toHaveAttribute('href', '/login?returnTo=/knowledge')
    await expect(page.getByPlaceholder('输入您的问题...')).toHaveCount(0)
    await expect(page.getByRole('button', { name: '发送' })).toHaveCount(0)
  })

  test('logged-in user can query all six knowledge scenarios', async ({ page, baseURL }) => {
    await registerBuyer(page, baseURL!)
    await page.goto('/knowledge')

    const input = page.getByPlaceholder('输入您的问题...')
    const sendButton = page.getByRole('button', { name: '发送' })
    await expect(input).toBeVisible()
    const assistantMessages = page.locator('.ai-msg')
    // 六类实时知识问答都应该可查询 / all six realtime knowledge scenarios should be queryable
    const cases = [
      { question: '我的购物车里有没有东西', expected: '购物车还是空的' },
      { question: '帮我查一下最近的订单', expected: '最近订单' },
      { question: '我的优惠券有哪些', expected: '优惠券' },
      { question: '我的默认收货地址是什么', expected: '地址' },
      { question: '我的最近通知有哪些', expected: '通知' },
      { question: '订单号 202605101214420513 的支付状态是什么', expected: '暂未查询到订单 202605101214420513 的支付信息' },
    ]

    for (const [index, item] of cases.entries()) {
      await input.fill(item.question)
      await expect(sendButton).toBeEnabled()
      await sendButton.click()
      await expect(assistantMessages).toHaveCount(index + 1)
      await expect(input).toBeEnabled({ timeout: 20000 })
      await expect(assistantMessages.nth(index)).toContainText(item.expected)
      await expect(page.getByRole('alert')).toHaveCount(0)
      // 用户端不展示知识库参考来源 / user-facing page should not display knowledge reference sources
      await expect(page.getByText('参考来源')).toHaveCount(0)
    }
  })
})
