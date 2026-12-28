import { useTabReturn } from '../../app/useForeground'

export function useFavoriteRefresh(reload:()=>void) {
  useTabReturn(reload,['online','pageshow','study-favorites-changed'])
}
