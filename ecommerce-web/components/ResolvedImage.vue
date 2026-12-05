<template>
  <img :src="image" @error="onImageError" />
</template>

<script setup lang="ts">
const props = defineProps<{ source?: string | null }>()
const { useResolvedImage } = useImageUrl()
const { image, onImageError } = useResolvedImage(() => props.source)
</script>
