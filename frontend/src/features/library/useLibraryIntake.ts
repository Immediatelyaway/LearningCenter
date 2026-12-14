import { lite } from '../../app/edition'
import { onMounted, onUnmounted, ref, shallowRef, type ComputedRef } from 'vue'
import { errorText } from '../../api/http'
import { desktopLocalFiles, desktopLocalMedia, onDesktopFilePaste, pickLocalMedia, readDesktopFiles } from '../../app/localMedia'
import { useLibrary } from '../../stores/library'
import { useSession } from '../../stores/session'
import { useUploads } from '../../stores/uploads'
import { useNotices } from '../../stores/notices'
import { useDocumentIntake } from '../reading/documentIntake'
import { isReadingFile } from '../reading/model'
import { splitResources, type UploadBatch } from './resourceFiles'

interface IntakeContext {
  folderId: ComputedRef<string>
  destination: ComputedRef<string | undefined>
  folderLabel: ComputedRef<string>
  trash: ComputedRef<boolean>
  subtitleSearch: ComputedRef<boolean>
}

export function useLibraryIntake({ folderId, destination, folderLabel, trash, subtitleSearch }: IntakeContext) {
  const library = useLibrary()
  const session = useSession()
  const uploads = useUploads()
  const notices = useNotices()
  const openDocumentImport = useDocumentIntake()
  const hovered = ref(false)
  const saving = ref(false)
  const linking = ref(0)
  const batch = shallowRef<UploadBatch>()

  async function linkFiles(token?: string) {
    const owner = session.user
    if (!owner || saving.value || trash.value) return
    const targetFolder = folderId.value
    linking.value++
    try {
      const selected = desktopLocalFiles ? await readDesktopFiles(owner.id,token) : {media:await pickLocalMedia(owner.id),documents:[],skipped:0}
      if (session.user !== owner) return
      if (selected.skipped) notices.show('已跳过 '+selected.skipped+' 个不支持或超出大小限制的文件。',true)
      if(!lite && selected.documents.length) openDocumentImport(selected.documents,{folderId:targetFolder})
      if (!selected.media?.length) return
      const result = await library.linkLocalFiles(selected.media,targetFolder)
      if (result.linked.length) notices.show('已链接 '+result.linked.length+' 个本地文件')
      if (result.failed) notices.show(result.failed+' 个文件链接失败。'+errorText(result.error),true)
    } catch (error) { if (session.user === owner) notices.failed(error) }
    finally { linking.value-- }
  }
  function acceptsPaste(target: EventTarget | null) {
    const editor = 'input,textarea,select,[contenteditable],[role="textbox"]'
    return !trash.value && !subtitleSearch.value && !!session.user && !saving.value &&
      !(target instanceof Element && target.closest(editor)) && !document.activeElement?.closest(editor) &&
      !document.querySelector('[role="dialog"],[role="alertdialog"],dialog[open]')
  }
  async function uploadPasted(files: File[]) {
    const owner = session.user
    const targetFolder = folderId.value
    const label = folderLabel.value
    if (!targetFolder) { notices.show('正在读取目标文件夹，请稍后再粘贴。',true); return }
    try {
      const keys = await uploads.enqueueBatch(files,targetFolder,label)
      if (session.user !== owner) return
      if (keys.length) notices.show(keys.length+' 个文件已加入上传队列 · '+label)
      if (keys.length < files.length) notices.show('已跳过 '+(files.length-keys.length)+' 个重复、为空、过大或格式不支持的文件。',true)
    } catch (error) { if (session.user === owner) notices.failed(error) }
  }
  function pasteFiles(event: ClipboardEvent) {
    if (event.defaultPrevented || !event.clipboardData?.files.length || !acceptsPaste(event.target)) return
    event.preventDefault()
    // A browser File has no durable local reference. Desktop copies must always be explicitly requested.
    if (desktopLocalMedia) {
      notices.show(desktopLocalFiles ? '请从访达复制文件，或使用「添加资源」。' : '请升级桌面版以粘贴本地链接，或使用「添加资源」。',true)
      return
    }
    const pasted=Array.from(event.clipboardData.files)
    const media=separateDocuments(pasted)
    if(media.length) void uploadPasted(media)
  }
  let stopDesktopPaste: (() => void) | undefined
  onMounted(() => {
    window.addEventListener('paste',pasteFiles)
    stopDesktopPaste = onDesktopFilePaste(token => {
      if (!acceptsPaste(document.activeElement)) return false
      void linkFiles(token)
      return true
    })
  })
  onUnmounted(() => {
    window.removeEventListener('paste',pasteFiles)
    stopDesktopPaste?.()
  })

  function separateDocuments(files: File[]) {
    const { documents, media } = splitResources(files)
    if (documents.length) openDocumentImport(documents, {folderId: destination.value})
    return media
  }

  // Capture the destination now, even when the upload finishes after navigation.
  function stageUpload(files: File[]) {
    if (!lite && files.length && files.every(file => isReadingFile(file.name))) {
      return openDocumentImport(files, {folderId: destination.value})
    }
    batch.value = {folderId: folderId.value, title: folderLabel.value, files}
  }
  function dropped(event: DragEvent) {
    hovered.value = false
    if (trash.value || !event.dataTransfer?.files.length) return
    const droppedFiles=Array.from(event.dataTransfer.files)
    if (desktopLocalMedia) {
      if(!separateDocuments(droppedFiles).length)return
      void linkFiles()
      return
    }
    stageUpload(droppedFiles)
  }

  return { hovered, saving, linking, batch, stageUpload, linkFiles, dropped }
}
