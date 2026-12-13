const videoExtensions = ['mp4','mov','mkv','webm','m4v']
const audioExtensions = ['mp3','m4a','wav','ogg','flac','aac','opus']
const extensions = [...videoExtensions, ...audioExtensions]

function extension(name: string) {
  const dot = name.lastIndexOf('.')
  return dot > 0 ? name.slice(dot + 1).toLowerCase() : ''
}

export const mediaFileAccept = extensions.map(value => '.' + value).join(',')
export const isSupportedMediaFile = (name: string) => extensions.includes(extension(name))
export const isAudioFile = (name: string) => audioExtensions.includes(extension(name))
