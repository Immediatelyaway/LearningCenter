export function nextTableSort(current: string, key: string, first: 'asc' | 'desc' = 'asc') {
  const [column,direction]=current.split(',')
  return key+','+(column===key ? (direction==='asc' ? 'desc' : 'asc') : first)
}

export const tableWidth = (widths: readonly number[]) => ({
  minWidth: widths.reduce((total,width)=>total+width,0)+'px',
})

const collator = new Intl.Collator('zh-CN',{numeric:true,sensitivity:'base'})
export function sortTableRows<T>(items: readonly T[], order: string, value: (row:T,key:string)=>string|number|undefined) {
  const [key,direction]=order.split(',')
  if (!key) return items
  return [...items].sort((a,b) => {
    const left=value(a,key), right=value(b,key)
    if (left===undefined || right===undefined) return Number(left===undefined)-Number(right===undefined)
    const comparison=typeof left==='number' && typeof right==='number' ? left-right : collator.compare(String(left),String(right))
    return direction==='desc' ? -comparison : comparison
  })
}
