<script setup lang="ts">
import { cva, type VariantProps } from 'class-variance-authority'

const buttonStyle = cva('ui-button', {
  variants: {
    variant: { default: 'default', primary: 'primary', ghost: 'ghost', danger: 'danger', icon: 'icon' },
    size: { small: 'small', normal: '' },
  },
  defaultVariants: { variant: 'default', size: 'normal' },
})

type ButtonStyle = VariantProps<typeof buttonStyle>
defineProps<{ variant?: NonNullable<ButtonStyle['variant']>; size?: NonNullable<ButtonStyle['size']>; type?: 'button' | 'submit' | 'reset' }>()
</script>

<template><button :type="type ?? 'button'" :class="buttonStyle({ variant, size })"><slot /></button></template>
