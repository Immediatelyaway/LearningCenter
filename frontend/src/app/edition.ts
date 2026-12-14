// Only the packaged desktop UI selects an edition. The web build remains complete.
const edition = import.meta.env.VITE_DESKTOP_EDITION
export const embedded = edition === 'full' || edition === 'lite'
export const lite = edition === 'lite'
