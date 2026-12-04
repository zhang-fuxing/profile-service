<script setup lang="ts">
import { toastText } from '../store';
</script>

<template>
  <div id="toast" :class="{ show: !!toastText }">{{ toastText }}</div>
</template>
