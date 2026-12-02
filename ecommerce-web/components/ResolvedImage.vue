<template>
  <img :src="image" @error="image = '/placeholder.svg'" />
</template>

<script setup lang="ts">
const props = defineProps<{ source?: string | null }>()
const { useResolvedImage } = useImageUrl()
const image = useResolvedImage(() => props.source)
</script>
