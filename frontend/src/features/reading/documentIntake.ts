import { inject, type InjectionKey } from 'vue'

export type ImportOptions = {
  folderId?: string
  agent?: boolean
  modelId?: string
  onCreated?: (file: File) => void
}
export type OpenDocumentImport = (files: File[], options?: ImportOptions) => void
export const documentIntake: InjectionKey<OpenDocumentImport> = Symbol('document intake')
export function useDocumentIntake() {
  return inject(documentIntake)!
}
