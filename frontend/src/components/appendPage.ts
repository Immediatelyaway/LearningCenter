// Keep the latest totals, replace on a fresh search and tolerate rows shifting
// between pages (e.g. after a favorite is removed or an import finishes).
export function appendPage<T,P extends {items:T[]}>(previous:{items:T[]}|undefined, next:P, page:number, key:(item:T)=>string):P {
  if(page===1 || !previous)return next
  const seen=new Set(previous.items.map(key))
  return {...next,items:[...previous.items,...next.items.filter(item=>!seen.has(key(item)))]}
}
