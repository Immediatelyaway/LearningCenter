<script setup lang="ts">
import { useRoute } from 'vue-router'
import ReadingWorkspace from './ReadingWorkspace.vue'
const route=useRoute()
</script>
<template><ReadingWorkspace :key="String(route.params.documentId)" :document-id="String(route.params.documentId)" /></template>
