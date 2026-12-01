type Category = { id: string | number; name: string; children?: Category[] }

export function flattenCategories(categories: Category[], prefix = ''): { id: string; label: string }[] {
  return categories.flatMap(category => {
    const label = prefix + category.name
    return [{ id: String(category.id), label }, ...flattenCategories(category.children || [], label + ' / ')]
  })
}
